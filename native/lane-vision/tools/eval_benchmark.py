#!/usr/bin/env python3
"""对照父工作区基准集（run-02 合成集 + capture-20261129 真帧集 + r3 + seeds，或自定义 manifest.jsonl）评测 lane-vision。

用法:
  mise exec -- cargo build --locked --release --manifest-path native/Cargo.toml -p lane-vision --features image-io --bin lane-vision
  uv run native/lane-vision/tools/eval_benchmark.py --analysis-dir <analysis-dir>
"""
import argparse
import json
import os
import subprocess
import sys
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

CRATE_DIR = Path(__file__).resolve().parent.parent
DEFAULT_BIN = CRATE_DIR.parent / "target/release/lane-vision"

SKIPPED_GLYPHS = {("back", "16"), ("back", "64"), ("front", "6464")}
STATE_DEFAULT_RECTS = {
    "A": [148, 181, 490, 70],
    "B": [152, 285, 488, 69],
    "C": [1367, 461, 509, 71],
    "E": [149, 493, 484, 71],
}

# capture-20261129/index.json 中已人工核实的 3 处旧采集器标签勘误（不改只读原文件，仅在评测侧修正真值）：
# 1. f_20261129-210555.png：REPORT.md §4 #5 明确记录画面实为 4 条白直行（旧采集器左边界裁掉第 1 条记成 3）
# 2. f_20261129-210928.png / 210958.png：画面左上实有清晰 5 车道 [灰直×3, 白直, 直+右推荐直]，旧采集器漏定位误归入 no-strip
REAL_INDEX_OVERRIDES = {
    "f_20261129-210555.png": (True, [(["straight"], True)] * 4),
    "f_20261129-210928.png": (
        True,
        [(["straight"], False)] * 3 + [(["straight"], True), (["right", "straight"], True)],
    ),
    "f_20261129-210958.png": (
        True,
        [(["straight"], False)] * 3 + [(["straight"], True), (["right", "straight"], True)],
    ),
}


def norm_roi(roi):
    if roi is None or len(roi) != 4:
        return None
    return [max(0, int(round(float(v)))) for v in roi]


def run_bin(bin_path: Path, img_path: Path, roi=None) -> dict:
    cmd = [str(bin_path), str(img_path), "--json"]
    if roi is not None:
        r = norm_roi(roi)
        cmd.extend(["--roi", f"{r[0]},{r[1]},{r[2]},{r[3]}"])
    p = subprocess.run(cmd, capture_output=True, text=True)
    if p.returncode != 0 or not p.stdout.strip():
        details = p.stderr.strip() or "无 JSON 输出"
        raise RuntimeError(f"{img_path} (ROI={roi}, exit={p.returncode}): {details}")
    return json.loads(p.stdout)


def _judge_row(bin_path: Path, root: Path, row: dict) -> dict:
    img = root / row["image"]
    want = row["expected"]
    kept = [x for x in want if (x["family"], x["code"]) not in SKIPPED_GLYPHS]
    want_codes = [(x["family"], x["code"]) for x in kept]
    want_dirs = [sorted(x["dirs"]) for x in kept]
    want_hi = [sorted(x.get("highlight", [])) for x in kept if "highlight" in x]
    has_degrade = any((x["family"], x["code"]) == ("front", "1818") for x in want) or (
        bool(want) and not want_codes
    )
    raw_rect = row.get("rect")
    if raw_rect is not None:
        roi = norm_roi(raw_rect)
    elif row.get("canvas", "1920x1080") == "1920x1080":
        roi = STATE_DEFAULT_RECTS.get(row.get("state"))
    else:
        roi = None

    def classify(out: dict):
        lanes = out.get("lanes", [])
        obs_codes = [(l["family"], l["code"]) for l in lanes]
        dirs_bad = False
        hi_bad = False
        if not want:
            verdict = "neg-fp" if obs_codes else "neg-clear"
        elif has_degrade:
            verdict = "degrade-ok" if not obs_codes else "degrade-leaked"
        elif not obs_codes:
            verdict = "rejected"
        elif len(obs_codes) != len(want_codes):
            verdict = "wrong-count"
        elif obs_codes == want_codes:
            verdict = "exact"
            if [sorted(l["dirs"]) for l in lanes] != want_dirs:
                dirs_bad = True
            if want_hi and [sorted(l.get("highlight", [])) for l in lanes] != want_hi:
                hi_bad = True
        else:
            verdict = "wrong-glyph"
        return verdict, obs_codes, out.get("rect"), dirs_bad, hi_bad

    auto_res = classify(run_bin(bin_path, img, roi=None))
    roi_res = classify(run_bin(bin_path, img, roi=roi)) if roi is not None else None
    return {
        "row": row,
        "want_codes": want_codes,
        "roi": roi,
        "auto": auto_res,
        "roi_mode": roi_res,
    }


def eval_manifest(bin_path: Path, manifest_path: Path) -> dict:
    root = manifest_path.parent
    manifest = [json.loads(line) for line in manifest_path.read_text().splitlines() if line.strip()]
    roi_totals, auto_totals = Counter(), Counter()
    roi_by_state, auto_by_state = defaultdict(Counter), defaultdict(Counter)
    auto_by_canvas, auto_by_theme = defaultdict(Counter), defaultdict(Counter)
    auto_by_degr, roi_by_degr = defaultdict(Counter), defaultdict(Counter)
    dirs_mismatch_count = 0
    hi_mismatch_count = 0
    auto_failures = []
    roi_failures = []

    with ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(lambda r: _judge_row(bin_path, root, r), manifest))

    for item in results:
        row = item["row"]
        want_codes = item["want_codes"]
        st = row.get("state", "?")
        canvas = row.get("canvas", "1920x1080")
        theme = row.get("theme", "night")
        degr = row.get("degradation", "none")

        verdict, obs_codes, obs_rect, dirs_bad, hi_bad = item["auto"]
        auto_totals[verdict] += 1
        auto_by_state[st][verdict] += 1
        auto_by_canvas[canvas][verdict] += 1
        auto_by_theme[theme][verdict] += 1
        auto_by_degr[degr][verdict] += 1
        if dirs_bad:
            dirs_mismatch_count += 1
        if hi_bad:
            hi_mismatch_count += 1
        if verdict not in ("exact", "neg-clear", "degrade-ok"):
            auto_failures.append({
                "id": row["id"],
                "case": row.get("case"),
                "state": st,
                "canvas": canvas,
                "theme": theme,
                "degradation": degr,
                "rect": item["roi"],
                "obs_rect": obs_rect,
                "verdict": verdict,
                "want": want_codes,
                "obs": obs_codes,
            })

        if item["roi_mode"] is not None:
            r_verdict, r_obs, _, r_dirs_bad, r_hi_bad = item["roi_mode"]
            roi_totals[r_verdict] += 1
            roi_by_state[st][r_verdict] += 1
            roi_by_degr[degr][r_verdict] += 1
            if r_dirs_bad:
                dirs_mismatch_count += 1
            if r_hi_bad:
                hi_mismatch_count += 1
            if r_verdict not in ("exact", "neg-clear", "degrade-ok"):
                roi_failures.append({
                    "id": row["id"],
                    "case": row.get("case"),
                    "state": st,
                    "canvas": canvas,
                    "theme": theme,
                    "degradation": degr,
                    "rect": item["roi"],
                    "verdict": r_verdict,
                    "want": want_codes,
                    "obs": r_obs,
                })

    return {
        "roi_totals": dict(roi_totals),
        "dirs_wrong": dirs_mismatch_count,
        "highlight_wrong": hi_mismatch_count,
        "roi_by_state": {k: dict(v) for k, v in roi_by_state.items()},
        "roi_by_degradation": {k: dict(v) for k, v in roi_by_degr.items()},
        "auto_totals": dict(auto_totals),
        "auto_by_state": {k: dict(v) for k, v in auto_by_state.items()},
        "auto_by_canvas": {k: dict(v) for k, v in auto_by_canvas.items()},
        "auto_by_theme": {k: dict(v) for k, v in auto_by_theme.items()},
        "auto_by_degradation": {k: dict(v) for k, v in auto_by_degr.items()},
        "auto_failure_count": len(auto_failures),
        "roi_failure_count": len(roi_failures),
        "auto_failures": auto_failures,
        "roi_failures": roi_failures,
    }


def eval_real(bin_path: Path, base: Path) -> dict:
    cap = base / "capture-20261129"
    items = json.loads((cap / "index.json").read_text())
    roi_totals, auto_totals = Counter(), Counter()
    misses = []

    for it in items:
        fname = os.path.basename(it.get("src") or "")
        fpath = cap / "frames" / fname
        if not fpath.is_file():
            continue
        if fname in REAL_INDEX_OVERRIDES:
            valid, want_dr = REAL_INDEX_OVERRIDES[fname]
        else:
            valid = bool(it.get("valid"))
            want_dr = [(sorted(x["dirs"]), bool(x.get("highlight"))) for x in (it.get("lanes") or [])]
        rect = it.get("rect")

        obs_auto = run_bin(bin_path, fpath, None).get("lanes", [])
        if valid:
            obs_dr = [(sorted(x["dirs"]), bool(x["recommended"])) for x in obs_auto]
            verdict = "miss" if not obs_auto else ("exact" if obs_dr == want_dr else "mismatch")
            auto_totals[verdict] += 1
            if verdict != "exact":
                misses.append({"file": fname, "mode": "auto", "verdict": verdict, "obs": obs_dr, "want": want_dr})
        else:
            verdict = "fp" if obs_auto else "tn"
            auto_totals[verdict] += 1
            if verdict == "fp":
                misses.append({"file": fname, "mode": "auto", "verdict": "fp", "obs": obs_auto})

        if rect and len(rect) == 4:
            obs_roi = run_bin(bin_path, fpath, rect).get("lanes", [])
            if valid:
                raw_want = [(sorted(x["dirs"]), bool(x.get("highlight"))) for x in (it.get("lanes") or [])]
                obs_dr = [(sorted(x["dirs"]), bool(x["recommended"])) for x in obs_roi]
                verdict = "miss" if not obs_roi else ("exact" if obs_dr in (want_dr, raw_want) else "mismatch")
                roi_totals[verdict] += 1
            else:
                roi_totals["fp" if obs_roi else "tn"] += 1

    extra = []
    for f in sorted((cap / "r3-shenzhen/frames").glob("*.png")):
        extra.append({
            "file": f.name,
            "expected": [("front", "33"), ("front", "33")],
            "auto": [(l["family"], l["code"]) for l in run_bin(bin_path, f, None).get("lanes", [])],
            "roi": [(l["family"], l["code"]) for l in run_bin(bin_path, f, [149, 493, 484, 71]).get("lanes", [])],
        })
    for name, roi in (("full.png", [146, 182, 494, 68]), ("split.png", [1367, 405, 510, 71])):
        f = base / "evidence" / name
        if f.is_file():
            extra.append({
                "file": name,
                "expected": [("front", "61")],
                "auto": [(l["family"], l["code"]) for l in run_bin(bin_path, f, None).get("lanes", [])],
                "roi": [(l["family"], l["code"]) for l in run_bin(bin_path, f, roi).get("lanes", [])],
            })

    return {
        "real_150_auto": dict(auto_totals),
        "real_150_roi": dict(roi_totals),
        "real_anomalies": misses,
        "extra_real_frames": extra,
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--bin", type=Path, default=DEFAULT_BIN)
    ap.add_argument("--analysis-dir", type=Path, help="实采与 run-02 数据所在目录")
    ap.add_argument("--manifest", type=Path, default=None, help="评测指定的 manifest.jsonl（如 synth-v2/manifest.jsonl）")
    ap.add_argument("--out", type=Path, default=None)
    args = ap.parse_args()

    if not args.bin.is_file():
        print(
            f"未找到可执行文件 {args.bin}，请先从仓库根目录运行：\n"
            "mise exec -- cargo build --locked --release --manifest-path native/Cargo.toml "
            "-p lane-vision --features image-io --bin lane-vision",
            file=sys.stderr,
        )
        return 1

    if args.manifest is not None:
        res = eval_manifest(args.bin, args.manifest.resolve())
        print(f"=== 自定义数据集 {args.manifest} ===")
        print(
            "  全帧自动 :",
            res["auto_totals"],
            f"(dirs 错误: {res['dirs_wrong']}, highlight 错误: {res['highlight_wrong']}, 失败数: {res['auto_failure_count']})",
        )
        print("  全帧分态 :", res["auto_by_state"])
        print("  全帧画布 :", res["auto_by_canvas"])
        print("  全帧主题 :", res["auto_by_theme"])
        print("  ROI 模式 :", res["roi_totals"], f"(失败数: {res['roi_failure_count']})")
        if args.out:
            args.out.parent.mkdir(parents=True, exist_ok=True)
            args.out.write_text(json.dumps(res, ensure_ascii=False, indent=2) + "\n")
            print(f"完整报告已写入 {args.out}")
        return 0

    if args.analysis_dir is None:
        ap.error("需要 --analysis-dir 或 --manifest")

    run02_manifest = args.analysis_dir / "dot-validation/run-02/manifest.jsonl"
    if not run02_manifest.is_file():
        print(f"无法读取基准目录 {args.analysis_dir}（检查路径或沙箱权限）", file=sys.stderr)
        return 1

    report = {
        "run02": eval_manifest(args.bin, run02_manifest),
        "real": eval_real(args.bin, args.analysis_dir),
    }
    print("=== dot-validation/run-02 (180 正样本含 8 张 1818 降级 + 8 负样本) ===")
    print("  全帧自动 :", report["run02"]["auto_totals"], f"(dirs 错误: {report['run02']['dirs_wrong']})")
    print("  ROI 模式 :", report["run02"]["roi_totals"])
    print("=== capture-20261129 实采 150 真帧 (144 实有条 + 6 纯负样本) ===")
    print("  全帧自动 :", report["real"]["real_150_auto"])
    print("  ROI 模式（兼容旧 ROI 标注）:", report["real"]["real_150_roi"])
    print("=== 补充真帧 (r3 车道级 E 态 + 17:31 种子帧) ===")
    for item in report["real"]["extra_real_frames"]:
        print(f"  {item['file']}: auto={item['auto']} roi={item['roi']} want={item['expected']}")

    if args.out:
        args.out.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        print(f"完整报告已写入 {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

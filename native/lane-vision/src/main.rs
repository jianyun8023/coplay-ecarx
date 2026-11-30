use std::process::ExitCode;

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().collect();
    if args.len() < 2 {
        eprintln!("用法: lane-vision <截图.png|jpg> [--roi x,y,w,h] [--json] [--debug]");
        return ExitCode::from(2);
    }
    let json = args.iter().any(|a| a == "--json");
    let roi = args
        .iter()
        .position(|a| a == "--roi")
        .and_then(|i| args.get(i + 1))
        .and_then(|s| {
            let v: Vec<usize> = s
                .split(',')
                .filter_map(|t| {
                    t.trim()
                        .parse::<f32>()
                        .ok()
                        .map(|v| v.round().max(0.0) as usize)
                })
                .collect();
            (v.len() == 4).then(|| lane_vision::strip::Rect {
                x: v[0],
                y: v[1],
                w: v[2],
                h: v[3],
            })
        });
    let gray = match lane_vision::gray::load(&args[1]) {
        Ok(g) => g,
        Err(e) => {
            eprintln!("读取失败: {e}");
            return ExitCode::from(1);
        }
    };
    if args.iter().any(|a| a == "--debug") {
        let cands = lane_vision::strip::find_strips(&gray);
        eprintln!(
            "image {}x{} candidates={}",
            gray.width,
            gray.height,
            cands.len()
        );
        for r in cands.iter().take(6) {
            let m = lane_vision::strip::masks(&gray, *r);
            let ink: usize = m.ink.iter().filter(|v| **v).count();
            eprintln!(
                "  rect {:?} dark={} bg={} ink={} ({:.2}%)",
                r,
                m.dark,
                m.bg,
                ink,
                100.0 * ink as f32 / (r.w * r.h).max(1) as f32
            );
        }
    }
    let result = match roi {
        Some(r) => lane_vision::recognize_roi(&gray, r),
        None => lane_vision::recognize(&gray),
    };
    let Some(bar) = result else {
        if json {
            println!("{{\"lanes\":[],\"reason\":\"no-strip-or-rejected\"}}");
        } else {
            println!("未识别到车道条");
        }
        return ExitCode::SUCCESS;
    };
    if json {
        let items: Vec<String> = bar
            .lanes
            .iter()
            .map(|l| {
                format!(
                    "{{\"number\":{},\"icon_id\":{},\"family\":\"{}\",\"code\":\"{}\",\"dirs\":[{}],\"highlight\":[{}],\"recommended\":{}}}",
                    l.number,
                    l.icon_id,
                    l.family,
                    l.code,
                    l.dirs.iter().map(|d| format!("\"{d}\"")).collect::<Vec<_>>().join(","),
                    l.highlight.iter().map(|d| format!("\"{d}\"")).collect::<Vec<_>>().join(","),
                    l.recommended
                )
            })
            .collect();
        println!(
            "{{\"rect\":[{},{},{},{}],\"slots\":{},\"lanes\":[{}]}}",
            bar.rect.x,
            bar.rect.y,
            bar.rect.w,
            bar.rect.h,
            bar.slots,
            items.join(",")
        );
    } else {
        println!(
            "条带 [{},{},{}x{}] 槽位 {} 车道 {}",
            bar.rect.x,
            bar.rect.y,
            bar.rect.w,
            bar.rect.h,
            bar.slots,
            bar.lanes.len()
        );
        for l in &bar.lanes {
            println!(
                "  #{} icon={} {} {} dirs=[{}] highlight=[{}] {}",
                l.number,
                l.icon_id,
                l.family,
                l.code,
                l.dirs.join(","),
                l.highlight.join(","),
                if l.recommended { "推荐" } else { "不推荐" }
            );
        }
    }
    ExitCode::SUCCESS
}

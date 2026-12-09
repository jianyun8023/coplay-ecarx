use std::process::ExitCode;

const USAGE: &str = "用法: nav-vision lane <截图.png|jpg> [--roi x,y,w,h] [--json] [--debug]\n      nav-vision junction <截图.png|jpg> [--json]";

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.split_first() {
        Some((command, args)) if command == "lane" && !args.is_empty() => lane(args),
        Some((command, args)) if command == "junction" && !args.is_empty() => junction(args),
        _ => {
            eprintln!("{USAGE}");
            ExitCode::from(2)
        }
    }
}

fn junction(args: &[String]) -> ExitCode {
    let json = args.iter().any(|a| a == "--json");
    let image = match nav_vision::frame::load_rgba(&args[0]) {
        Ok(image) => image,
        Err(e) => {
            eprintln!("读取失败: {e}");
            return ExitCode::from(1);
        }
    };
    let Some(found) = nav_vision::junction::find(&image.frame()) else {
        if json {
            println!("{{\"junction\":null}}");
        } else {
            println!("未识别到路口放大图");
        }
        return ExitCode::SUCCESS;
    };
    let kind = match found.kind {
        nav_vision::junction::JunctionKind::Diagram => "diagram",
        nav_vision::junction::JunctionKind::StreetPhoto => "street-photo",
        nav_vision::junction::JunctionKind::Dashboard => "dashboard",
    };
    let b = found.bounds;
    if json {
        println!(
            "{{\"junction\":{{\"kind\":\"{kind}\",\"rect\":[{},{},{},{}]}}}}",
            b.x, b.y, b.width, b.height
        );
    } else {
        println!("{kind} [{},{},{}x{}]", b.x, b.y, b.width, b.height);
    }
    ExitCode::SUCCESS
}

fn lane(args: &[String]) -> ExitCode {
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
            (v.len() == 4).then(|| nav_vision::lane::strip::Rect {
                x: v[0],
                y: v[1],
                w: v[2],
                h: v[3],
            })
        });
    let gray = match nav_vision::frame::load_gray(&args[0]) {
        Ok(g) => g,
        Err(e) => {
            eprintln!("读取失败: {e}");
            return ExitCode::from(1);
        }
    };
    if args.iter().any(|a| a == "--debug") {
        let cands = nav_vision::lane::strip::find_strips(&gray);
        eprintln!(
            "image {}x{} candidates={}",
            gray.width,
            gray.height,
            cands.len()
        );
        for r in cands.iter().take(6) {
            let m = nav_vision::lane::strip::masks(&gray, *r);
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
        Some(r) => nav_vision::lane::recognize_roi(&gray, r).ok_or("no-strip-or-rejected"),
        None => nav_vision::lane::recognize_detailed(&gray).map_err(|failure| match failure {
            nav_vision::lane::RecognitionFailure::NoStrip => "no-strip",
            nav_vision::lane::RecognitionFailure::Rejected => "rejected",
            nav_vision::lane::RecognitionFailure::UnsupportedLane => "unsupported-lane",
        }),
    };
    let bar = match result {
        Ok(bar) => bar,
        Err(reason) => {
            if json {
                println!("{{\"lanes\":[],\"reason\":\"{reason}\"}}");
            } else {
                println!("未识别到车道条: {reason}");
            }
            return ExitCode::SUCCESS;
        }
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

use r2c_core::replay::{
    legacy_display_allows, replay_bbv1_fits_path, replay_bbv1_path, replay_framelog_path, run_display_gate_vectors,
    run_alerts_vectors, run_caltopo_vectors, run_clue_vectors, run_config_vectors, run_mediamtx_vectors,
    run_notam_vectors, run_protocol_vectors, run_rid_vectors, run_stage3b_vectors, run_stage45_vectors,
    run_stage6_vectors,
};
use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

fn usage() -> ! {
    eprintln!(
        "usage:
  r2c-replay bbv1 <file.bbv1|Log_*.txt> [--json out.json]
  r2c-replay fits <file.bbv1|Log_*.txt> [--json out.json]
  r2c-replay framelog <Log_*.txt|frames.log> [--json out.json]
  r2c-replay vectors <display-gate.tsv>
  r2c-replay protocol <btrx-protocol/vectors.tsv>
  r2c-replay stage3b <btrx-stage3b/vectors.tsv>
  r2c-replay stage45 <stage45/vectors.tsv>
  r2c-replay stage6 <stage6/vectors.tsv>
  r2c-replay clues <clues/vectors.tsv>
  r2c-replay caltopo <caltopo/vectors.tsv>
  r2c-replay notam <notam/vectors.tsv>
  r2c-replay config <config/vectors.tsv>
  r2c-replay alerts <alerts/vectors.tsv>
  r2c-replay rid <rid/vectors.tsv>
  r2c-replay mediamtx <mediamtx/vectors.tsv>
  r2c-replay diff-gate <display-gate.tsv>
  r2c-replay ping <nonce>"
    );
    std::process::exit(2);
}

fn write_json(path: Option<&Path>, value: &impl serde::Serialize) {
    let text = serde_json::to_string_pretty(value).unwrap();
    if let Some(path) = path {
        fs::write(path, text + "\n").unwrap();
    } else {
        println!("{text}");
    }
}

fn replay_vectors(
    args: &[String],
    run: fn(&Path) -> Result<r2c_core::replay::VectorResult, String>,
) -> ExitCode {
    if args.len() != 2 {
        usage();
    }
    match run(Path::new(&args[1])) {
        Ok(result) => {
            write_json(None, &result);
            if result.failed == 0 {
                ExitCode::SUCCESS
            } else {
                ExitCode::from(1)
            }
        }
        Err(err) => {
            eprintln!("{err}");
            ExitCode::from(1)
        }
    }
}

fn take_json(args: &[String]) -> (Vec<String>, Option<PathBuf>) {
    let mut rest = Vec::new();
    let mut json = None;
    let mut i = 0;
    while i < args.len() {
        if args[i] == "--json" && i + 1 < args.len() {
            json = Some(PathBuf::from(&args[i + 1]));
            i += 2;
        } else {
            rest.push(args[i].clone());
            i += 1;
        }
    }
    (rest, json)
}

fn main() -> ExitCode {
    let args: Vec<String> = env::args().skip(1).collect();
    if args.is_empty() {
        usage();
    }
    match args[0].as_str() {
        "bbv1" => {
            let (rest, json) = take_json(&args[1..]);
            if rest.len() != 1 {
                usage();
            }
            match replay_bbv1_path(Path::new(&rest[0])) {
                Ok(result) => {
                    write_json(json.as_deref(), &result);
                    if result.bad == 0 {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::from(1)
                    }
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "fits" => {
            let (rest, json) = take_json(&args[1..]);
            if rest.len() != 1 {
                usage();
            }
            match replay_bbv1_fits_path(Path::new(&rest[0])) {
                Ok(result) => {
                    write_json(json.as_deref(), &result);
                    if result.unexpected_diffs == 0 {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::from(1)
                    }
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "framelog" => {
            let (rest, json) = take_json(&args[1..]);
            if rest.len() != 1 {
                usage();
            }
            match replay_framelog_path(Path::new(&rest[0])) {
                Ok(result) => {
                    write_json(json.as_deref(), &result);
                    ExitCode::SUCCESS
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "notam" => replay_vectors(&args, run_notam_vectors),
        "config" => replay_vectors(&args, run_config_vectors),
        "alerts" => replay_vectors(&args, run_alerts_vectors),
        "rid" => replay_vectors(&args, run_rid_vectors),
        "mediamtx" => replay_vectors(&args, run_mediamtx_vectors),
        "caltopo" => {
            if args.len() != 2 {
                usage();
            }
            match run_caltopo_vectors(Path::new(&args[1])) {
                Ok(result) => {
                    write_json(None, &result);
                    if result.failed == 0 {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::from(1)
                    }
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "clues" => {
            if args.len() != 2 {
                usage();
            }
            match run_clue_vectors(Path::new(&args[1])) {
                Ok(result) => {
                    write_json(None, &result);
                    if result.failed == 0 {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::from(1)
                    }
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "stage6" => {
            if args.len() != 2 {
                usage();
            }
            match run_stage6_vectors(Path::new(&args[1])) {
                Ok(result) => {
                    write_json(None, &result);
                    if result.failed == 0 {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::from(1)
                    }
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "stage45" => {
            if args.len() != 2 {
                usage();
            }
            match run_stage45_vectors(Path::new(&args[1])) {
                Ok(result) => {
                    write_json(None, &result);
                    if result.failed == 0 {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::from(1)
                    }
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "stage3b" => {
            if args.len() != 2 {
                usage();
            }
            match run_stage3b_vectors(Path::new(&args[1])) {
                Ok(result) => {
                    write_json(None, &result);
                    if result.failed == 0 {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::from(1)
                    }
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "protocol" => {
            if args.len() != 2 {
                usage();
            }
            match run_protocol_vectors(Path::new(&args[1])) {
                Ok(result) => {
                    write_json(None, &result);
                    if result.failed == 0 {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::from(1)
                    }
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "vectors" => {
            if args.len() != 2 {
                usage();
            }
            match run_display_gate_vectors(Path::new(&args[1])) {
                Ok(result) => {
                    write_json(None, &result);
                    if result.failed == 0 {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::from(1)
                    }
                }
                Err(err) => {
                    eprintln!("{err}");
                    ExitCode::from(1)
                }
            }
        }
        "diff-gate" => {
            if args.len() != 2 {
                usage();
            }
            let text = fs::read_to_string(&args[1]).unwrap_or_else(|e| {
                eprintln!("{e}");
                std::process::exit(1);
            });
            let mut failed = 0;
            for raw in text.lines() {
                let line = raw.trim();
                if line.is_empty() || line.starts_with('#') {
                    continue;
                }
                let parts: Vec<&str> = line.split('\t').collect();
                if parts.len() < 3 {
                    failed += 1;
                    continue;
                }
                let value = if parts[0] == "nan" {
                    f64::NAN
                } else {
                    parts[0].parse::<f64>().unwrap_or(f64::NAN)
                };
                let previously = parts[1] == "1";
                let rust = r2c_core::estimate_display_allows(value, previously);
                let legacy = legacy_display_allows(value, previously);
                if rust != legacy {
                    eprintln!("diff {line}: rust={rust} legacy={legacy}");
                    failed += 1;
                }
            }
            if failed == 0 {
                println!("display-gate rust==legacy");
                ExitCode::SUCCESS
            } else {
                ExitCode::from(1)
            }
        }
        "ping" => {
            let nonce = args.get(1).map(String::as_str).unwrap_or("stage0");
            println!("{}", r2c_core::ping(nonce));
            ExitCode::SUCCESS
        }
        _ => usage(),
    }
}

use super::{stop_signals, wait};
use crate::Result;
use chrono::{SecondsFormat, Utc};
use serde::Serialize;
use std::{
    fs::{self, File, OpenOptions},
    io::{BufWriter, Read, Seek, SeekFrom, Write},
    os::unix::process::ExitStatusExt,
    path::Path,
    process::{Child, Command, Stdio},
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc::{self, RecvTimeoutError},
    },
    thread,
    time::{Duration, Instant},
};

#[derive(Default)]
struct Limits {
    deadline: Option<Instant>,
    max_bytes: Option<u64>,
}

impl Limits {
    fn reason(&self, bytes: u64) -> Option<&'static str> {
        if self.deadline.is_some_and(|at| Instant::now() >= at) {
            Some("duration-limit")
        } else if self.max_bytes.is_some_and(|limit| bytes >= limit) {
            Some("byte-limit")
        } else {
            None
        }
    }
}

fn utc() -> String {
    Utc::now().to_rfc3339_opts(SecondsFormat::Millis, true)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Status<'a> {
    serial: &'a str,
    status: &'static str,
    attempt: usize,
    bytes: u64,
    total_bytes: u64,
    stop_reason: Option<&'static str>,
    last_device_line: Option<String>,
    last_data_host_utc: Option<String>,
    last_received_device_line: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    connect_result: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    file: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    buffer_replay: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    exit_code: Option<i32>,
    possible_gap: bool,
    #[serde(rename = "hostUtc")]
    host_utc: String,
}

fn record(directory: &Path, state: &mut Status<'_>, status: &'static str) -> Result<()> {
    state.status = status;
    state.host_utc = utc();
    let mut line = serde_json::to_vec(state)?;
    line.push(b'\n');
    OpenOptions::new()
        .create(true)
        .append(true)
        .open(directory.join("capture-events.jsonl"))?
        .write_all(&line)?;
    let temporary = directory.join("capture-status.tmp");
    fs::write(&temporary, line)?;
    fs::rename(temporary, directory.join("capture-status.json"))?;
    Ok(())
}

fn adb_call(
    adb: &str,
    args: &[&str],
    stopped: &AtomicBool,
    limits: &Limits,
) -> Result<Option<(bool, String, String)>> {
    let mut stdout = tempfile::tempfile()?;
    let mut stderr = tempfile::tempfile()?;
    let mut child = Command::new(adb)
        .args(args)
        .stdin(Stdio::null())
        .stdout(stdout.try_clone()?)
        .stderr(stderr.try_clone()?)
        .spawn()?;
    let Some(status) = wait(
        &mut child,
        limits
            .deadline
            .map(|at| {
                at.saturating_duration_since(Instant::now())
                    .min(Duration::from_secs(12))
            })
            .unwrap_or(Duration::from_secs(12)),
        stopped,
    )?
    else {
        let _ = child.kill();
        child.wait()?;
        return Ok(None);
    };
    let read = |file: &mut File| -> Result<String> {
        let mut bytes = Vec::new();
        file.seek(SeekFrom::Start(0))?;
        file.read_to_end(&mut bytes)?;
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    };
    Ok(Some((
        status.success(),
        read(&mut stdout)?,
        read(&mut stderr)?,
    )))
}

fn terminate(child: &mut Child) -> Result<i32> {
    let status = if let Some(status) = child.try_wait()? {
        status
    } else {
        // The PID belongs to the child created by this attempt.
        unsafe { libc::kill(child.id() as libc::pid_t, libc::SIGTERM) };
        if let Some(status) = wait(child, Duration::from_secs(5), &AtomicBool::new(false))? {
            status
        } else {
            let _ = child.kill();
            child.wait()?
        }
    };
    Ok(status
        .code()
        .unwrap_or_else(|| -status.signal().unwrap_or_default()))
}

fn capture(
    adb: &str,
    directory: &Path,
    state: &mut Status<'_>,
    run: &str,
    stopped: &AtomicBool,
    limits: &Limits,
) -> Result<()> {
    let name = format!("logcat-{run}-{:04}.txt", state.attempt);
    let mut log = BufWriter::new(File::create_new(directory.join(&name))?);
    let errors = File::create_new(directory.join(format!("{name}.stderr")))?;
    let mut child = Command::new(adb)
        .args([
            "-s",
            state.serial,
            "logcat",
            "-b",
            "all",
            "-v",
            "threadtime",
        ])
        .stdout(Stdio::piped())
        .stderr(errors)
        .spawn()?;
    let mut stream = child.stdout.take().unwrap();
    let (send, receive) = mpsc::sync_channel(8);
    let reader = thread::spawn(move || {
        let mut buffer = [0; 65536];
        loop {
            match stream.read(&mut buffer) {
                Ok(0) => break,
                Ok(bytes) if send.send(Ok(buffer[..bytes].to_vec())).is_ok() => {}
                Ok(_) => break,
                Err(error) => {
                    let _ = send.send(Err(error));
                    break;
                }
            }
        }
    });
    state.file = Some(name);
    state.bytes = 0;
    state.last_device_line = None;
    state.buffer_replay = Some(true);

    let result = (|| -> Result<()> {
        record(directory, state, "awaiting-data")?;
        let mut pending = Vec::new();
        let mut last_data = None;
        let mut heartbeat = Instant::now();
        while !stopped.load(Ordering::Relaxed) && limits.reason(state.total_bytes).is_none() {
            match receive.recv_timeout(Duration::from_millis(100)) {
                Ok(data) => {
                    let mut data = data?;
                    if let Some(limit) = limits.max_bytes {
                        data.truncate((limit - state.total_bytes).min(data.len() as u64) as usize);
                    }
                    log.write_all(&data)?;
                    log.flush()?;
                    state.bytes += data.len() as u64;
                    state.total_bytes += data.len() as u64;
                    state.last_data_host_utc = Some(utc());
                    last_data = Some(Instant::now());
                    pending.extend_from_slice(&data);
                    let mut lines = pending.split_inclusive(|byte| *byte == b'\n');
                    let mut consumed = 0;
                    for line in &mut lines {
                        if line.last() != Some(&b'\n') {
                            break;
                        }
                        consumed += line.len();
                        if line.len() > 18 && line[2] == b'-' && line[5] == b' ' {
                            let time = String::from_utf8_lossy(&line[..18]).into_owned();
                            state.last_device_line = Some(time.clone());
                            state.last_received_device_line = Some(time);
                        }
                    }
                    pending.drain(..consumed.max(pending.len().saturating_sub(4096)));
                    if state.status != "receiving" {
                        record(directory, state, "receiving")?;
                    }
                }
                Err(RecvTimeoutError::Disconnected) => break,
                Err(RecvTimeoutError::Timeout) => {}
            }
            if heartbeat.elapsed() >= Duration::from_secs(30) {
                let status = if let Some(at) = last_data {
                    if at.elapsed() >= Duration::from_secs(30) {
                        "idle"
                    } else {
                        "receiving"
                    }
                } else {
                    "awaiting-data"
                };
                record(directory, state, status)?;
                heartbeat = Instant::now();
            }
        }
        Ok(())
    })();
    drop(receive);
    let exit = terminate(&mut child);
    if reader.is_finished() {
        let _ = reader.join();
    }
    result?;
    state.exit_code = Some(exit?);
    record(directory, state, "disconnected")
}

fn collect(
    adb: &str,
    serial: &str,
    directory: &Path,
    stopped: &AtomicBool,
    mut retry: impl FnMut(),
    limits: &Limits,
) -> Result<()> {
    fs::create_dir_all(directory)?;
    let run = Utc::now().format("%Y%m%dT%H%M%S%6fZ").to_string();
    let mut state = Status {
        serial,
        status: "starting",
        attempt: 0,
        bytes: 0,
        total_bytes: 0,
        stop_reason: None,
        last_device_line: None,
        last_data_host_utc: None,
        last_received_device_line: None,
        connect_result: None,
        file: None,
        buffer_replay: None,
        exit_code: None,
        possible_gap: true,
        host_utc: utc(),
    };
    let result = (|| -> Result<()> {
        while !stopped.load(Ordering::Relaxed) && limits.reason(state.total_bytes).is_none() {
            state.attempt += 1;
            state.connect_result = None;
            record(directory, &mut state, "connecting")?;
            let connected = if serial.contains(':') {
                match adb_call(adb, &["connect", serial], stopped, limits)? {
                    Some((success, stdout, stderr)) => {
                        state.connect_result = Some(
                            format!("{stdout}{stderr}")
                                .trim()
                                .chars()
                                .take(300)
                                .collect(),
                        );
                        success
                    }
                    None => {
                        state.connect_result = Some("timeout".into());
                        false
                    }
                }
            } else {
                true
            };
            let online = if connected {
                match adb_call(adb, &["-s", serial, "get-state"], stopped, limits)? {
                    Some((success, output, error)) => {
                        if !success {
                            state.connect_result = Some(error.trim().chars().take(300).collect());
                        }
                        success && output.trim() == "device"
                    }
                    None => {
                        state.connect_result = Some("timeout".into());
                        false
                    }
                }
            } else {
                false
            };
            if stopped.load(Ordering::Relaxed) {
                break;
            }
            if online {
                capture(adb, directory, &mut state, &run, stopped, limits)?;
            } else {
                record(directory, &mut state, "disconnected")?;
            }
            if limits.reason(state.total_bytes).is_none() {
                retry();
            }
        }
        Ok(())
    })();
    state.stop_reason = limits
        .reason(state.total_bytes)
        .or(Some(if result.is_err() { "error" } else { "signal" }));
    let stopped_record = record(directory, &mut state, "stopped");
    result.and(stopped_record)
}

pub(crate) fn run(args: &[String]) -> Result<()> {
    if args == ["--help"] || args == ["-h"] {
        println!("Usage: mise run collect:logcat --output PATH [--adb ADB] [--serial SERIAL] [--duration SECONDS] [--max-bytes BYTES]");
        return Ok(());
    }
    let mut adb = "adb";
    let mut serial = "127.0.0.1:5555";
    let mut output = None;
    let mut limits = Limits::default();
    let mut pairs = args.chunks_exact(2);
    for pair in &mut pairs {
        match pair[0].as_str() {
            "--adb" => adb = &pair[1],
            "--serial" => serial = &pair[1],
            "--output" => output = Some(Path::new(&pair[1])),
            "--duration" | "--max-bytes" => {
                let value: u64 = pair[1].parse()?;
                if value == 0 {
                    return Err(format!("{} must be positive", pair[0]).into());
                }
                if pair[0] == "--duration" {
                    limits.deadline = Some(
                        Instant::now()
                            .checked_add(Duration::from_secs(value))
                            .ok_or("duration too large")?,
                    );
                } else {
                    limits.max_bytes = Some(value);
                }
            }
            value => return Err(format!("unknown collect-logcat option: {value}").into()),
        }
    }
    if !pairs.remainder().is_empty() {
        return Err("missing option value".into());
    }
    let directory = output.ok_or("required option: --output")?;
    let stopped = stop_signals()?;
    collect(
        adb,
        serial,
        directory,
        &stopped,
        || {
            let started = Instant::now();
            while !stopped.load(Ordering::Relaxed)
                && limits.reason(0).is_none()
                && started.elapsed() < Duration::from_secs(15)
            {
                thread::sleep(Duration::from_millis(100));
            }
        },
        &limits,
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;
    use std::os::unix::fs::PermissionsExt;

    #[test]
    fn usb_serial_skips_network_connect_and_requires_successful_device_state() {
        for exit_code in [0, 1] {
            let root = tempfile::tempdir().unwrap();
            let adb = root.path().join("adb");
            let state = adb.with_extension("state");
            fs::write(&state, exit_code.to_string()).unwrap();
            fs::write(&adb, "#!/bin/sh\nif [ \"$1\" = connect ]; then touch \"$0.connect\"; exit 9; fi\nif [ \"$3\" = get-state ]; then echo device; code=$(cat \"$0.state\"); if [ \"$code\" != 0 ]; then echo unavailable >&2; fi; exit \"$code\"; fi\necho '11-15 14:00:00.123  123  123 I App: sample'\n").unwrap();
            fs::set_permissions(&adb, fs::Permissions::from_mode(0o700)).unwrap();
            let output = root.path().join("logs");
            let stop = AtomicBool::new(false);
            let mut retries = 0;
            collect(
                adb.to_str().unwrap(),
                "USB123",
                &output,
                &stop,
                || {
                    retries += 1;
                    fs::write(&state, "0").unwrap();
                    if retries == 2 {
                        stop.store(true, Ordering::Relaxed);
                    }
                },
                &Limits::default(),
            )
            .unwrap();
            let captured = fs::read_dir(&output)
                .unwrap()
                .map(|entry| entry.unwrap().path())
                .filter(|path| path.extension().is_some_and(|ext| ext == "txt"))
                .count();
            assert_eq!(captured, if exit_code == 0 { 2 } else { 1 });
            assert!(!adb.with_extension("connect").exists());
            let status: Value =
                serde_json::from_slice(&fs::read(output.join("capture-status.json")).unwrap())
                    .unwrap();
            assert_eq!(status["status"], "stopped");
            assert!(status["connectResult"].is_null());
        }
    }

    #[test]
    fn reconnects_and_preserves_capture_coverage_without_copying_device_messages_into_state() {
        for success in [false, true] {
            let root = tempfile::tempdir().unwrap();
            let adb = root.path().join("adb");
            let script = if success {
                "if [ \"$1\" = connect ]; then echo connected; elif [ \"$3\" = get-state ]; then echo device; else echo '11-15 14:00:00.123  123  123 I App: sample'; fi"
            } else {
                "test \"$1\" = connect || exit 9; echo refused; exit 1"
            };
            fs::write(&adb, format!("#!/bin/sh\n{script}\n")).unwrap();
            fs::set_permissions(&adb, fs::Permissions::from_mode(0o700)).unwrap();
            let output = root.path().join("logs");
            let stop = AtomicBool::new(false);
            let mut retries = 0;
            collect(
                adb.to_str().unwrap(),
                "127.0.0.1:5555",
                &output,
                &stop,
                || {
                    retries += 1;
                    if retries == 2 {
                        stop.store(true, Ordering::Relaxed);
                    }
                },
                &Limits::default(),
            )
            .unwrap();
            let events = fs::read_to_string(output.join("capture-events.jsonl")).unwrap();
            let rows: Vec<Value> = events
                .lines()
                .map(|line| serde_json::from_str(line).unwrap())
                .collect();
            assert_eq!(
                rows.iter()
                    .filter(|row| row["status"] == "disconnected")
                    .count(),
                2
            );
            let logfiles: Vec<_> = fs::read_dir(&output)
                .unwrap()
                .map(|entry| entry.unwrap().path())
                .filter(|path| path.extension().is_some_and(|ext| ext == "txt"))
                .collect();
            assert_eq!(logfiles.len(), if success { 2 } else { 0 });
            if success {
                assert_eq!(
                    fs::read(&logfiles[0]).unwrap(),
                    fs::read(&logfiles[1]).unwrap()
                );
                let row = rows
                    .iter()
                    .find(|row| row["status"] == "awaiting-data" && row["attempt"] == 2)
                    .unwrap();
                assert!(row["lastDeviceLine"].is_null());
                assert_eq!(row["lastReceivedDeviceLine"], "11-15 14:00:00.123");
                assert!(row["lastDataHostUtc"].is_string());
                assert_eq!(row["bufferReplay"], true);
            }
            assert!(!events.contains("App: sample"));
            assert_eq!(rows.last().unwrap()["status"], "stopped");
        }
    }
}

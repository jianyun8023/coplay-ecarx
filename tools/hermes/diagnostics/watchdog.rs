use super::{stop_signals, wait};
use crate::Result;
use chrono::Utc;
use regex::Regex;
use std::{
    collections::{BTreeMap, VecDeque},
    env,
    fs::{self, File},
    io::{self, BufRead, BufReader, Read, Seek, SeekFrom, Write},
    os::unix::process::{CommandExt, ExitStatusExt},
    path::{Path, PathBuf},
    process::{Child, Command, Stdio},
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc::{self, RecvTimeoutError},
    },
    thread,
    time::{Duration, Instant},
};

const SECOND: Duration = Duration::from_secs(1);

fn announce(message: impl std::fmt::Display) {
    println!("[watchdog] {message}");
}

fn same_session(pid: libc::pid_t, session: libc::pid_t) -> bool {
    pid > 0
        && session > 0
        && unsafe { libc::getsid(pid) == session && libc::getpgid(pid) == session }
}

struct Owner {
    pid: libc::pid_t,
    session: libc::pid_t,
    gradle_home: PathBuf,
}

fn daemon_owner(record: &Path, launcher: libc::pid_t) -> Option<Owner> {
    let record = fs::read_to_string(record).ok()?;
    let mut lines = record.lines();
    let pid: libc::pid_t = lines.next()?.parse().ok()?;
    let home = lines.next()?;
    let session = unsafe { libc::getsid(pid) };
    ((session == launcher || session == pid) && same_session(pid, session)).then(|| Owner {
        pid,
        session,
        gradle_home: PathBuf::from(home),
    })
}

fn processes(groups: &[libc::pid_t]) -> Vec<(libc::pid_t, libc::pid_t, String)> {
    let output = (|| -> io::Result<String> {
        let mut file = tempfile::tempfile()?;
        let mut child = Command::new("ps")
            .args(["-axww", "-o", "pid=,ppid=,pgid=,etime=,%cpu=,rss=,command="])
            .stdout(file.try_clone()?)
            .stderr(Stdio::null())
            .spawn()?;
        if wait(&mut child, 2 * SECOND, &AtomicBool::new(false))?.is_none() {
            let _ = child.kill();
            child.wait()?;
            return Ok(String::new());
        }
        file.seek(SeekFrom::Start(0))?;
        let mut text = String::new();
        file.read_to_string(&mut text)?;
        Ok(text)
    })()
    .unwrap_or_default();
    output
        .lines()
        .filter_map(|line| {
            let mut fields = line.split_whitespace();
            let pid = fields.next()?.parse().ok()?;
            let group = fields.nth(1)?.parse().ok()?;
            (groups.contains(&group) && same_session(pid, group))
                .then(|| (pid, group, line.to_owned()))
        })
        .collect()
}

fn stack_trace(
    pid: libc::pid_t,
    session: libc::pid_t,
    directory: &Path,
    stack: &Regex,
) -> Result<()> {
    if !same_session(pid, session) {
        return Ok(());
    }
    let jcmd = env::var_os("JAVA_BIN_DIR")
        .map(PathBuf::from)
        .or_else(|| env::var_os("JAVA_HOME").map(|home| PathBuf::from(home).join("bin")))
        .map(|bin| bin.join("jcmd"))
        .unwrap_or_else(|| "jcmd".into());
    let trace = directory.join(format!("worker-{pid}.threads.txt"));
    let mut errors = File::create(directory.join(format!("worker-{pid}.threads.err")))?;
    match Command::new(jcmd)
        .args([pid.to_string().as_str(), "Thread.print", "-l"])
        .stdout(File::create(&trace)?)
        .stderr(errors.try_clone()?)
        .spawn()
    {
        Ok(mut child) => {
            if wait(&mut child, 5 * SECOND, &AtomicBool::new(false))?.is_none() {
                let _ = child.kill();
                child.wait()?;
                writeln!(errors, "\njcmd timed out")?;
            }
        }
        Err(error) => writeln!(errors, "\n{error}")?,
    }
    if !stack.is_match(&String::from_utf8_lossy(&fs::read(trace)?)) && same_session(pid, session) {
        unsafe { libc::kill(pid, libc::SIGQUIT) };
    }
    Ok(())
}

fn daemon_logs(owner: &Owner) -> Vec<(PathBuf, u64)> {
    let name = format!("daemon-{}.out.log", owner.pid);
    fs::read_dir(owner.gradle_home.join("daemon"))
        .into_iter()
        .flatten()
        .filter_map(|version| {
            let log = version.ok()?.path().join(&name);
            let size = log.metadata().ok()?.len();
            Some((log, size))
        })
        .collect()
}

fn capture_daemon_output(logs: Vec<(PathBuf, u64)>, evidence: &Path) {
    for (path, offset) in logs {
        let result = (|| -> io::Result<()> {
            let mut input = File::open(&path)?;
            input.seek(SeekFrom::Start(offset))?;
            let mut out = Vec::new();
            input.take(4 * 1024 * 1024).read_to_end(&mut out)?;
            if !out.is_empty() {
                fs::write(evidence.join(path.file_name().unwrap()), out)?;
            }
            Ok(())
        })();
        if let Err(error) = result {
            announce(format!("cannot read {}: {error}", path.display()));
        }
    }
}

fn terminate(groups: &[libc::pid_t], child: &mut Child) -> io::Result<()> {
    let signalled: Vec<_> = groups
        .iter()
        .rev()
        .copied()
        .filter(|group| *group > 0 && unsafe { libc::kill(-*group, libc::SIGTERM) == 0 })
        .collect();
    if !signalled.is_empty() {
        thread::sleep(2 * SECOND);
        for group in signalled {
            unsafe { libc::kill(-group, libc::SIGKILL) };
        }
    }
    if wait(child, 5 * SECOND, &AtomicBool::new(false))?.is_none() {
        announce("Gradle launcher did not exit after scoped termination");
    }
    Ok(())
}

struct Progress {
    started: Instant,
    last_test: Option<Instant>,
    task: String,
    active: BTreeMap<(String, String), VecDeque<Instant>>,
    recent: VecDeque<String>,
    events: File,
    console: File,
}

fn consume(
    receive: &mpsc::Receiver<(Instant, Vec<u8>)>,
    progress: &mut Progress,
    timeout: Duration,
) -> io::Result<bool> {
    let (clock, raw) = match receive.recv_timeout(timeout) {
        Ok(item) => item,
        Err(RecvTimeoutError::Timeout) => return Ok(false),
        Err(RecvTimeoutError::Disconnected) => return Ok(true),
    };
    let line = String::from_utf8_lossy(&raw);
    let logged = format!("[{}] {line}", Utc::now().format("%Y-%m-%dT%H:%M:%S%.3fZ"));
    progress.console.write_all(logged.as_bytes())?;
    if progress.recent.len() == 30 {
        progress.recent.pop_front();
    }
    progress.recent.push_back(logged);

    let line = line.trim_end();
    if let Some(task) = line.strip_prefix("> Task :") {
        let task = task.strip_suffix(" FAILED").unwrap_or(task);
        if !task.is_empty() && !task.contains(char::is_whitespace) {
            progress.task = format!(":{task}");
        }
    }
    if let Some((name, status)) = line.rsplit_once(' ') {
        if !name.starts_with(char::is_whitespace)
            && name.contains(" > ")
            && matches!(status, "STARTED" | "PASSED" | "FAILED" | "SKIPPED")
        {
            let key = (progress.task.clone(), name.to_owned());
            let duration = if status == "STARTED" {
                progress
                    .active
                    .entry(key.clone())
                    .or_default()
                    .push_back(clock);
                String::new()
            } else if let Some(times) = progress.active.get_mut(&key) {
                let duration = times
                    .pop_front()
                    .map(|start| format!(" ({:.2}s)", clock.duration_since(start).as_secs_f64()))
                    .unwrap_or_default();
                if times.is_empty() {
                    progress.active.remove(&key);
                }
                duration
            } else {
                String::new()
            };
            writeln!(
                progress.events,
                "{:.3}\t{}\t{}\t{status}{duration}",
                clock.duration_since(progress.started).as_secs_f64(),
                key.0,
                key.1
            )?;
            progress.last_test = Some(clock);
        }
    }
    if line.starts_with("BUILD FAILED") || line.starts_with("BUILD SUCCESSFUL") {
        announce(line);
    }
    Ok(false)
}

fn run_gradle(
    args: &[String],
    program: &Path,
    root: &Path,
    limits: [u64; 4],
    stopped: &AtomicBool,
) -> Result<u8> {
    let [startup, progress_limit, total, evidence_wait] = limits;
    fs::create_dir_all(root)?;
    let directory = tempfile::Builder::new()
        .prefix(&format!("run-{}-", Utc::now().format("%Y%m%d-%H%M%SZ")))
        .tempdir_in(root)?
        .keep();
    let record = directory.join("build-owner.txt");
    let init = directory.join("test-logging.init.gradle");
    let groovy_path = serde_json::to_string(&record)?.replace('$', r"\$");
    fs::write(&init, format!(
        "new File({groovy_path}).text = ProcessHandle.current().pid().toString() + '\\n' + gradle.gradleUserHomeDir.absolutePath + '\\n'\n\
        allprojects {{ tasks.withType(Test).configureEach {{ testLogging {{\n\
        events \"started\", \"passed\", \"failed\", \"skipped\"\nminGranularity = 2\nexceptionFormat = \"full\"\n\
        }} }} }}\n"
    ))?;
    announce(format!(
        "run_dir={}; startup={startup}s, no progress={progress_limit}s, total={total}s",
        directory.display()
    ));
    let mut progress = Progress {
        started: Instant::now(),
        last_test: None,
        task: "?".into(),
        active: BTreeMap::new(),
        recent: VecDeque::new(),
        events: File::create(directory.join("events.log"))?,
        console: File::create(directory.join("gradle-console.log"))?,
    };
    let mut command = Command::new("/bin/sh");
    command
        .args(["-c", "exec \"$@\" 2>&1", "gradle-watchdog"])
        .arg(program)
        .args(args)
        .args(["--no-daemon", "--console=plain", "--init-script"])
        .arg(init)
        .stdin(Stdio::null())
        .stdout(Stdio::piped());
    // The launcher gets a private session before the executable is invoked.
    unsafe {
        command.pre_exec(|| {
            if libc::setsid() == -1 {
                Err(io::Error::last_os_error())
            } else {
                Ok(())
            }
        });
    }
    let mut child = command.spawn()?;
    let launcher = child.id() as libc::pid_t;
    let stdout = child.stdout.take().unwrap();
    let (send, receive) = mpsc::channel();
    thread::spawn(move || {
        let mut reader = BufReader::new(stdout);
        loop {
            let mut line = Vec::new();
            match reader.read_until(b'\n', &mut line) {
                Ok(size) if size > 0 => {
                    if send.send((Instant::now(), line)).is_err() {
                        break;
                    }
                }
                _ => break,
            }
        }
    });
    let mut groups = vec![launcher];
    let mut daemon = None;
    let finished = (|| -> Result<Option<u8>> {
        let mut eof = false;
        let mut reason = None;
        while !stopped.load(Ordering::Relaxed) {
            if eof {
                if let Some(status) = child.try_wait()? {
                    let code = status
                        .code()
                        .unwrap_or_else(|| 128 + status.signal().unwrap_or_default())
                        as u8;
                    announce(format!(
                        "Gradle rc={code}; per-test results and console: {}",
                        directory.display()
                    ));
                    if code != 0 {
                        print!("{}", progress.recent.iter().cloned().collect::<String>());
                    }
                    return Ok(Some(code));
                }
                thread::sleep(Duration::from_millis(100));
            } else {
                eof = consume(&receive, &mut progress, Duration::from_millis(200))?;
            }
            if daemon.is_none() {
                daemon = daemon_owner(&record, launcher);
                if let Some(owner) = &daemon {
                    if owner.session != launcher {
                        groups.insert(0, owner.session);
                    }
                }
            }
            let elapsed = progress.started.elapsed();
            let expired =
                |limit: u64, elapsed: Duration| limit != 0 && elapsed >= Duration::from_secs(limit);
            if expired(total, elapsed) {
                reason = Some(format!("total-time({total}s)"));
            } else if progress.last_test.is_none() && expired(startup, elapsed) {
                reason = Some(format!("before-first-test({startup}s)"));
            } else if progress
                .last_test
                .is_some_and(|time| expired(progress_limit, time.elapsed()))
                || progress
                    .active
                    .values()
                    .any(|times| expired(progress_limit, times[0].elapsed()))
            {
                reason = Some(format!("no-progress({progress_limit}s)"));
            }
            if reason.is_some() {
                break;
            }
        }
        if let Some(reason) = reason {
            let evidence = directory.join("hang");
            fs::create_dir(&evidence)?;
            let rows = processes(&groups);
            let workers: Vec<_> = rows
                .iter()
                .filter(|(_, _, line)| {
                    line.contains("worker.org.gradle.process.internal.worker.GradleWorkerMain")
                })
                .map(|(pid, group, _)| (*pid, *group))
                .collect();
            fs::write(
                evidence.join("processes.txt"),
                rows.iter()
                    .map(|row| row.2.as_str())
                    .collect::<Vec<_>>()
                    .join("\n")
                    + "\n",
            )?;
            let active: Vec<_> = progress.active.keys().collect();
            fs::write(evidence.join("summary.txt"), format!(
                "why: {reason}\nelapsed_s: {:.2}\nprocess_groups: {groups:?}\nworker_pids: {workers:?}\nactive_tests: {active:?}\n",
                progress.started.elapsed().as_secs_f64()))?;
            announce(format!(
                "{reason}; active tests: {active:?}; workers: {workers:?}"
            ));
            let logs = daemon.as_ref().map(daemon_logs).unwrap_or_default();
            let targets: Vec<_> = if workers.is_empty() {
                daemon
                    .iter()
                    .map(|owner| (owner.pid, owner.session))
                    .collect()
            } else {
                workers.into_iter().take(8).collect()
            };
            let stack = Regex::new(r#"(?m)^"[^"\r\n]+"[^\r\n]*\b(?:tid|nid)="#).unwrap();
            thread::scope(|scope| {
                for (pid, session) in targets {
                    let evidence = &evidence;
                    let stack = &stack;
                    scope.spawn(move || {
                        if let Err(error) = stack_trace(pid, session, evidence, stack) {
                            announce(format!("cannot collect thread dump for {pid}: {error}"));
                        }
                    });
                }
            });
            let until = Instant::now();
            while !eof && until.elapsed() < Duration::from_secs(evidence_wait) {
                eof = consume(&receive, &mut progress, Duration::from_millis(100))?;
            }
            capture_daemon_output(logs, &evidence);
            terminate(&groups, &mut child)?;
            let until = Instant::now();
            while !eof && until.elapsed() < SECOND {
                eof = consume(&receive, &mut progress, Duration::from_millis(50))?;
            }
            let captured = fs::read_dir(&evidence)?
                .filter_map(|entry| fs::read(entry.ok()?.path()).ok())
                .any(|content| stack.is_match(&String::from_utf8_lossy(&content)));
            let outcome = if captured {
                "thread dump captured"
            } else {
                "no usable thread dump"
            };
            announce(format!(
                "timed out; {outcome}; evidence: {}",
                evidence.display()
            ));
            return Ok(Some(124));
        }
        Ok(None)
    })();
    if let Ok(Some(code)) = &finished {
        return Ok(*code);
    }
    if daemon.is_none() {
        if let Some(owner) = daemon_owner(&record, launcher) {
            if owner.session != launcher {
                groups.insert(0, owner.session);
            }
        }
    }
    terminate(&groups, &mut child)?;
    finished.map(|_| 130)
}

pub(crate) fn run(args: &[String]) -> Result<u8> {
    if args.is_empty() || args == ["-h"] || args == ["--help"] {
        println!("Usage: scripts/test-watchdog.sh [Gradle test task and options]");
        return Ok(if args.is_empty() { 2 } else { 0 });
    }
    if args.iter().any(|arg| {
        matches!(
            arg.as_str(),
            "--daemon" | "--foreground" | "--stop" | "--status"
        )
    }) {
        eprintln!("watchdog requires a private, single-use Gradle run");
        return Ok(2);
    }
    let mut limits = [900, 60, 2400, 3];
    for (name, limit) in [
        "STARTUP_SECS",
        "NO_PROGRESS_SECS",
        "TOTAL_SECS",
        "EVIDENCE_SECS",
    ]
    .into_iter()
    .zip(&mut limits)
    {
        if let Ok(value) = env::var(name) {
            let Ok(parsed) = value.parse() else {
                eprintln!("watchdog: {name} must be a nonnegative integer");
                return Ok(2);
            };
            *limit = parsed;
        }
    }
    let root = env::var_os("ARTIFACT_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|| "build/test-watchdog".into());
    let root = std::path::absolute(root)?;
    let stopped = stop_signals()?;
    run_gradle(args, Path::new("./gradlew"), &root, limits, &stopped)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;

    #[test]
    fn records_results_and_limits_the_detached_gradle_launcher() {
        let scratch = tempfile::tempdir().unwrap();
        let program = scratch.path().join("gradlew");
        fs::write(&program, "#!/bin/sh\nprintf '%s\\n' '> Task :app:test' 'Case > example STARTED' 'Case > example FAILED'; exit 7\n").unwrap();
        fs::set_permissions(&program, fs::Permissions::from_mode(0o700)).unwrap();
        let execute = |limits| {
            run_gradle(
                &[":app:test".into()],
                &program,
                scratch.path(),
                limits,
                &AtomicBool::new(false),
            )
            .unwrap()
        };
        assert_eq!(execute([0, 0, 5, 0]), 7);
        let events = fs::read_dir(scratch.path())
            .unwrap()
            .filter_map(|item| fs::read_to_string(item.ok()?.path().join("events.log")).ok())
            .collect::<String>();
        assert!(events.contains(":app:test\tCase > example\tFAILED ("));

        fs::write(&program, "#!/bin/sh\nwhile :; do sleep 1; done\n").unwrap();
        let mut other = Command::new("sleep").arg("10").spawn().unwrap();
        let code = execute([1, 0, 5, 0]);
        let unaffected = other.try_wait().unwrap().is_none();
        let _ = other.kill();
        other.wait().unwrap();
        assert!(unaffected);
        assert_eq!(code, 124);
        assert!(fs::read_dir(scratch.path())
            .unwrap()
            .filter_map(
                |entry| fs::read_to_string(entry.ok()?.path().join("hang/summary.txt")).ok()
            )
            .any(|text| text.contains("before-first-test(1s)")));
    }
}

#!/usr/bin/env python3
"""Bound one Gradle run and collect evidence without signalling other builds."""

from collections import deque
import datetime
import json
import os
from pathlib import Path
import queue
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time


# Include the class name in events even for nested tests.
TEST_EVENT = re.compile(r"^(\S.* > .+) (STARTED|PASSED|FAILED|SKIPPED)$")
TEST_TASK = re.compile(r"^> Task (:\S+)$")
STACK_BODY = re.compile(rb'(?m)^"(?:[^"\r\n]+)"[^\r\n]*\b(?:tid|nid)=')


def seconds(name, default):
    value = int(os.environ.get(name, default))
    if value < 0:
        raise ValueError(f"{name} must be nonnegative")
    return value


def announce(text):
    print(f"[watchdog] {text}", flush=True)


def read_output(stream, output):
    try:
        for line in iter(stream.readline, b""):
            output.put((time.monotonic(), line.decode("utf-8", errors="replace")))
    finally:
        output.put((None, None))


def same_session(pid, session):
    try:
        return os.getsid(pid) == session and os.getpgid(pid) == session
    except OSError:
        return False


def process_tree(sessions):
    """Return only members of the new session/process group we created for Gradle."""
    try:
        result = subprocess.run(
            ["ps", "-axww", "-o", "pid=,ppid=,pgid=,etime=,%cpu=,rss=,command="],
            capture_output=True,
            text=True,
            timeout=2,
        )
    except (OSError, subprocess.TimeoutExpired):
        return []
    rows = []
    for line in result.stdout.splitlines():
        parts = line.split(None, 6)
        if len(parts) != 7 or not parts[0].isdecimal() or not parts[2].isdecimal():
            continue
        pid, session = int(parts[0]), int(parts[2])
        if session in sessions and same_session(pid, session):
            rows.append((pid, session, line))
    return rows


def has_stack(content):
    # A timed-out attach may write only "<pid>:"; that is not a stack.
    return bool(STACK_BODY.search(content))


def stack_trace(pid, session, directory):
    if not same_session(pid, session):
        return False
    jdk_bin = os.environ.get("JAVA_BIN_DIR")
    java_home = os.environ.get("JAVA_HOME")
    if jdk_bin:
        jcmd = Path(jdk_bin) / "jcmd"
    elif java_home:
        jcmd = Path(java_home) / "bin/jcmd"
    else:
        jcmd = shutil.which("jcmd")
    if jcmd is not None:
        trace = directory / f"worker-{pid}.threads.txt"
        with trace.open("wb") as out, (directory / f"worker-{pid}.threads.err").open("wb") as err:
            try:
                subprocess.run([jcmd, str(pid), "Thread.print", "-l"], stdout=out, stderr=err, timeout=5)
            except (OSError, subprocess.TimeoutExpired) as exc:
                err.write(f"\n{exc}\n".encode())
        if has_stack(trace.read_bytes()):
            return True
    # HotSpot prints its dump to the Gradle worker's stdout. Use the daemon log as
    # well as the wrapper console: Gradle does not always forward worker output.
    if same_session(pid, session):
        try:
            os.kill(pid, signal.SIGQUIT)
        except OSError as exc:
            announce(f"cannot request SIGQUIT from worker {pid}: {exc}")
    return False


def daemon_logs(daemon, gradle_home):
    logs = {}
    for path in gradle_home.glob(f"daemon/*/daemon-{daemon}.out.log"):
        try:
            logs[path] = path.stat().st_size
        except OSError:
            continue
    return logs


def get_daemon(record, launcher):
    """The private init script records the build JVM before Gradle executes tasks."""
    try:
        pid, gradle_home = record.read_text().splitlines()
        pid = int(pid)
        session = os.getsid(pid)
    except (OSError, ValueError):
        return None
    # Linux/Mac Gradle may create a new session for its single-use daemon, or
    # execute in-place. Reject any PID not in either of our two allowed layouts.
    if session not in (launcher, pid) or not same_session(pid, session):
        return None
    return pid, session, Path(gradle_home)

def read_new_daemon_output(paths, directory):
    for path, position in paths.items():
        try:
            with path.open("rb") as source:
                source.seek(position)
                output = source.read(4 * 1024 * 1024)
            if output:
                (directory / path.name).write_bytes(output)
        except OSError:
            continue


def signal_group(session, sig):
    try:
        os.killpg(session, sig)
    except ProcessLookupError:
        return False
    except OSError as exc:
        announce(f"cannot signal process group {session}: {exc}")
        return False
    return True


def terminate_groups(sessions):
    # Keep the wrapper leader unreaped; the other group belongs to the fresh
    # Gradle daemon and exists only as long as a member of that session exists.
    signalled = [group for group in reversed(sessions) if signal_group(group, signal.SIGTERM)]
    if signalled:
        time.sleep(2)
        for group in signalled:
            signal_group(group, signal.SIGKILL)


def main(argv):
    if not argv or argv in (["-h"], ["--help"]):
        print("Usage: scripts/test-watchdog.sh [Gradle test task and options]")
        return 0 if argv else 2
    if any(arg in {"--daemon", "--foreground", "--stop", "--status"} for arg in argv):
        print("watchdog requires a private, single-use Gradle run", file=sys.stderr)
        return 2
    try:
        startup_limit = seconds("STARTUP_SECS", "900")
        progress_limit = seconds("NO_PROGRESS_SECS", "60")
        total_limit = seconds("TOTAL_SECS", "2400")
        evidence_limit = seconds("EVIDENCE_SECS", "3")
    except ValueError as exc:
        print(f"watchdog: {exc}", file=sys.stderr)
        return 2

    artifact_root = Path(os.environ.get("ARTIFACT_DIR", "build/test-watchdog")).resolve()
    artifact_root.mkdir(parents=True, exist_ok=True)
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    run_dir = Path(tempfile.mkdtemp(prefix=f"run-{stamp}-", dir=artifact_root))
    init_file = run_dir / "test-logging.init.gradle"
    daemon_record = run_dir / "build-owner.txt"
    quoted_record = json.dumps(str(daemon_record)).replace("$", r"\$")
    init_file.write_text(
        # Use an absolute path in our private run directory. This is evaluated
        # inside the Gradle build JVM, even if Gradle detached from the launcher.
        f"new File({quoted_record}).text = "
        "(ProcessHandle.current().pid().toString() + '\\n' + "
        "gradle.gradleUserHomeDir.absolutePath + '\\n')\n"
        'allprojects { tasks.withType(Test).configureEach {\n'
        '    testLogging {\n'
        '        events "started", "passed", "failed", "skipped"\n'
        '        minGranularity = 2\n'
        '        exceptionFormat = "full"\n'
        '    }\n'
        '} }\n'
    )

    announce(f"run_dir={run_dir}; startup={startup_limit}s, no progress={progress_limit}s, total={total_limit}s")
    command = [
        "./gradlew", *argv, "--no-daemon", "--console=plain", "--init-script", str(init_file),
    ]
    started = time.monotonic()
    child = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                             stderr=subprocess.STDOUT, start_new_session=True)
    session = child.pid
    output = queue.Queue()
    threading.Thread(target=read_output, args=(child.stdout, output), daemon=True).start()
    stopped = False
    daemon = None
    groups = [session]
    last_progress = None
    module = None
    active = {}
    eof = False
    reason = None

    with (run_dir / "gradle-console.log").open("w", buffering=1) as log, (
        run_dir / "events.log"
    ).open("w", buffering=1) as events:
        def process_line(ts, line):
            nonlocal module, last_progress, eof
            if ts is None:
                eof = True
                return
            log.write(f"[{datetime.datetime.now().isoformat(timespec='milliseconds')}] {line}")
            line = line.rstrip()
            task = TEST_TASK.fullmatch(line.removesuffix(" FAILED"))
            if task:
                module = task[1]
            event = TEST_EVENT.fullmatch(line)
            if event:
                key, status = (module or "?", event[1]), event[2]
                last_progress = ts
                suffix = ""
                if status == "STARTED":
                    active.setdefault(key, []).append(ts)
                elif active.get(key):
                    suffix = f" ({ts - active[key].pop(0):.2f}s)"
                    if not active[key]:
                        del active[key]
                events.write(f"{ts - started:.3f}\t{key[0]}\t{key[1]}\t{status}{suffix}\n")
            elif line.startswith(("BUILD FAILED", "BUILD SUCCESSFUL")):
                announce(line)

        def consume(wait):
            try:
                ts, line = output.get(timeout=wait)
            except queue.Empty:
                return
            process_line(ts, line)

        try:
            while not eof or child.returncode is None:
                if eof:
                    if child.poll() is not None:
                        break
                    time.sleep(0.1)
                else:
                    consume(0.2)
                if daemon is None:
                    daemon = get_daemon(daemon_record, session)
                    if daemon is not None and daemon[1] != session:
                        groups.insert(0, daemon[1])
                now = time.monotonic()
                if total_limit and now - started >= total_limit:
                    reason = f"total-time({total_limit}s)"
                elif last_progress is None and startup_limit and now - started >= startup_limit:
                    reason = f"before-first-test({startup_limit}s)"
                elif last_progress is not None and progress_limit:
                    long_running_test = any(now - timestamps[0] >= progress_limit for timestamps in active.values())
                    if long_running_test or now - last_progress >= progress_limit:
                        reason = f"no-progress({progress_limit}s)"
                if reason:
                    break

            if reason:
                evidence = run_dir / "hang"
                evidence.mkdir()
                rows = process_tree(groups)
                workers = [
                    (pid, pgid) for pid, pgid, line in rows
                    if "worker.org.gradle.process.internal.worker.GradleWorkerMain" in line
                ]
                (evidence / "processes.txt").write_text("\n".join(line for _, _, line in rows) + "\n")
                (evidence / "summary.txt").write_text(
                    f"why: {reason}\n"
                    f"elapsed_s: {time.monotonic()-started:.2f}\n"
                    f"process_groups: {groups}\n"
                    f"worker_pids: {workers}\n"
                    f"active_tests: {list(active)}\n"
                )
                announce(f"{reason}; active tests: {list(active)}; workers: {workers}")
                daemon_offsets = daemon_logs(daemon[0], daemon[2]) if daemon else {}
                targets = workers[:8] or ([(daemon[0], daemon[1])] if daemon else [])
                # Inspect workers independently: even eight stuck attach attempts
                # must not multiply the five-second diagnostic budget.
                diagnosis = [
                    threading.Thread(target=stack_trace, args=(pid, pgid, evidence), daemon=True)
                    for pid, pgid in targets
                ]
                for task in diagnosis:
                    task.start()
                deadline = time.monotonic() + (5.5 if diagnosis else 0)
                for task in diagnosis:
                    task.join(max(0, deadline - time.monotonic()))
                deadline = time.monotonic() + evidence_limit
                while not eof and time.monotonic() < deadline:
                    consume(min(0.2, max(0, deadline - time.monotonic())))
                read_new_daemon_output(daemon_offsets, evidence)
                terminate_groups(groups)
                stopped = True
                try:
                    child.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    announce("Gradle launcher did not exit after scoped termination")
                deadline = time.monotonic() + 1
                while not eof and time.monotonic() < deadline:
                    consume(0.05)
                found = any(has_stack(p.read_bytes()) for p in evidence.glob("*") if p.is_file())
                announce(f"timed out; {'thread dump captured' if found else 'no usable thread dump'}; evidence: {evidence}")
                return 124

            rc = child.wait()
            # Mirror direct shell execution if Gradle ended on a signal.
            rc = 128 - rc if rc < 0 else rc
            announce(f"Gradle rc={rc}; per-test results and console: {run_dir}")
            if rc:
                with Path(log.name).open(errors="replace") as captured_log:
                    print("".join(deque(captured_log, maxlen=30)), end="")
            return rc
        except KeyboardInterrupt:
            return 130
        finally:
            if not stopped and child.returncode is None:
                if daemon is None:
                    daemon = get_daemon(daemon_record, session)
                    if daemon is not None and daemon[1] != session:
                        groups.insert(0, daemon[1])
                terminate_groups(groups)
                try:
                    child.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    announce("Gradle launcher did not exit after scoped termination")


if __name__ == "__main__":
    # Treat a CI cancellation just like Ctrl+C so the detached build is not left
    # running. The Gradle process group has its own independent signal handling.
    def terminate(_signum, _frame):
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, terminate)
    sys.exit(main(sys.argv[1:]))

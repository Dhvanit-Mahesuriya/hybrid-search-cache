"""Runs the M6 savings runs (D19) from the fixed copy of the program, 2 or 3 at a time.

Usage, from the fixed copy (never from the repository):
  python <copy>/run_m6.py --expect-commit C --data D:/Projects/Project-1/data --out D:/Projects/Project-1/m6-runs/savings
         [--parallel 2] [--heap 1500m] [--only "--alpha 0.9 --rate 10 --mix BALANCED --seed 500"]

The rules of D19, section 8:
- Each run writes its own result folder when it is complete (M6Main, atomically). A restart skips complete runs and
  repeats only the others.
- 2 runs at a time; a third only with --parallel 3 and while free memory is above 1 GB. Below 700 MB free, no new
  run starts until it rises again. Each run has a fixed heap (--heap).
- The log (<out>-log.txt) has the start, end and result of each run, with the free memory, and the free memory
  every 5 minutes.
- If the helper differs from a full search in any run (exit code 3), every run is stopped: then every number would be
  wrong. Any other failure: no new run starts, the running ones finish.
- Pause: a file named PAUSE in <out> starts no new run; the running ones finish. Ctrl-C stops the running ones; their
  folders are not written, so a restart repeats them.
"""
import argparse
import ctypes
import hashlib
import os
import subprocess
import sys
import time

JAVA = "C:/Program Files/Eclipse Adoptium/jdk-25.0.5.10002-hotspot/bin/java.exe"
HELPER_FAILED = 3
HOME = os.path.dirname(os.path.abspath(__file__))


class MemoryStatus(ctypes.Structure):
    _fields_ = [("dwLength", ctypes.c_ulong), ("dwMemoryLoad", ctypes.c_ulong), ("ullTotalPhys", ctypes.c_ulonglong),
                ("ullAvailPhys", ctypes.c_ulonglong), ("ullTotalPageFile", ctypes.c_ulonglong),
                ("ullAvailPageFile", ctypes.c_ulonglong), ("ullTotalVirtual", ctypes.c_ulonglong),
                ("ullAvailVirtual", ctypes.c_ulonglong), ("ullAvailExtendedVirtual", ctypes.c_ulonglong)]


def free_mb():
    status = MemoryStatus()
    status.dwLength = ctypes.sizeof(MemoryStatus)
    ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status))
    return status.ullAvailPhys // (1 << 20)


def sha256(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


def check_self(expected):
    """The driver runs only from the fixed copy of the expected commit, unchanged."""
    path = os.path.join(HOME, "M6-DRIVER.txt")
    if not os.path.isfile(path):
        sys.exit("no M6-DRIVER.txt: run the driver from the fixed copy, not from the repository")
    lines = open(path, encoding="utf-8").read().split("\n")
    if lines[0] != f"commit {expected}":
        sys.exit(f"the copy is of {lines[0]}, not of commit {expected}")
    if lines[1].split()[1] != sha256(os.path.abspath(__file__)):
        sys.exit("run_m6.py differs from the one of the fixed copy")


def run_name(spec):
    """The folder name M6Main gives a run (M6Cell.Config.runName), from its arguments."""
    o = dict(zip(spec.split()[0::2], spec.split()[1::2]))
    return f"p100000-a{o['--alpha']}-r{o['--rate']}-{o['--mix']}-s{o['--seed']}"


def complete(out, name):
    return all(os.path.isfile(os.path.join(out, name, f)) for f in ("results.jsonl", "run.json"))


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--expect-commit", required=True)
    p.add_argument("--data", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--work", default="D:/Projects/Project-1/.tmp/m6-index")
    p.add_argument("--parallel", type=int, default=2, choices=[1, 2, 3])
    p.add_argument("--heap", default="1500m")
    p.add_argument("--only", action="append", help="run only these, e.g. the checks on seed 500")
    a = p.parse_args()
    check_self(a.expect_commit)
    for path in (a.out, a.work):
        if not os.path.abspath(path).upper().startswith("D:"):
            sys.exit("results and work files go to D: only")
    os.makedirs(a.out, exist_ok=True)
    log_path = a.out.rstrip("/\\") + "-log.txt"
    lib = os.path.join(HOME, "lib", "*")

    def log(text):
        line = f"{time.strftime('%Y-%m-%d %H:%M:%S')} free {free_mb()} MB: {text}"
        print(line, flush=True)
        with open(log_path, "a", encoding="utf-8") as f:
            f.write(line + "\n")

    if a.only:
        plan = a.only
    else:
        listed = subprocess.run([JAVA, "-cp", lib, "hybridcache.sim.M6Main", "plan"], capture_output=True, text=True, check=True)
        plan = [line.strip() for line in listed.stdout.splitlines() if line.strip()]
        if len(plan) != 40:
            sys.exit(f"the plan has {len(plan)} runs, not 40")
    todo = [s for s in plan if not complete(a.out, run_name(s))]
    log(f"driver of commit {a.expect_commit}: {len(plan)} runs, {len(plan) - len(todo)} complete, {len(todo)} to do, "
        f"up to {a.parallel} at a time, heap {a.heap}")
    running = {}  # name -> (process, spec, start time)
    stop_new = False
    last_note = time.time()
    try:
        while todo or running:
            for name, (proc, spec, started) in list(running.items()):
                code = proc.poll()
                if code is None:
                    continue
                del running[name]
                minutes = (time.time() - started) / 60
                if code == 0 and complete(a.out, name):
                    log(f"END {name}: complete, {minutes:.1f} min")
                elif code == HELPER_FAILED:
                    log(f"END {name}: HELPER FAILURE, {minutes:.1f} min. Stopping every run: every number would be wrong.")
                    for other, (op, _, _) in running.items():
                        op.terminate()
                        log(f"STOPPED {other}")
                    sys.exit(HELPER_FAILED)
                else:
                    log(f"END {name}: FAILED with exit code {code}, {minutes:.1f} min. No new run starts; see {name}.log")
                    stop_new = True
            paused = os.path.exists(os.path.join(a.out, "PAUSE"))
            free = free_mb()
            slots = a.parallel if free > 1024 else min(a.parallel, 2)
            if todo and not stop_new and not paused and len(running) < slots and free >= 700:
                spec = todo.pop(0)
                name = run_name(spec)
                cmd = [JAVA, f"-Xmx{a.heap}", "-XX:+ExitOnOutOfMemoryError",
                       "-Djava.io.tmpdir=D:/Projects/Project-1/.tmp", "-cp", lib, "hybridcache.sim.M6Main", "run",
                       "--data", a.data, "--out", a.out, "--work", a.work, "--expect-commit", a.expect_commit, *spec.split()]
                output = open(os.path.join(a.out, name + ".log"), "w", encoding="utf-8")
                running[name] = (subprocess.Popen(cmd, stdout=output, stderr=subprocess.STDOUT), spec, time.time())
                log(f"START {name}")
                continue
            if (stop_new or paused) and not running:
                log(("paused" if paused else "stopped after a failure") + f": {len(todo)} runs not started")
                break
            if time.time() - last_note > 300:
                log(f"running: {', '.join(running) or 'none'}; {len(todo)} waiting" + ("; below 700 MB free" if free < 700 else ""))
                last_note = time.time()
            time.sleep(5)
    except KeyboardInterrupt:
        for name, (proc, _, _) in running.items():
            proc.terminate()
            log(f"STOPPED {name} (Ctrl-C); it is repeated at the next start")
        sys.exit(1)
    done = sum(complete(a.out, run_name(s)) for s in plan)
    log(f"driver ends: {done} of {len(plan)} runs complete")
    sys.exit(0 if done == len(plan) else 1)


if __name__ == "__main__":
    main()

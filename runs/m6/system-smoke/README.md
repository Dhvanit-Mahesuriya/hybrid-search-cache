# Smoke runs of the M6 harness (never results)

The last smoke run of each mode of `M6System`, made on 2026-12-26 before the timed runs, with fewer reads, changes, seconds or repeats (D19 section 11). The program was not yet committed, so the files name no commit. They test the program only and are never reported as results.

- `refresh.txt`: 200 changes. `speed.txt`: 500 warm-up and 2,000 measured reads. Both are from the first build.
- `lock.txt`: 1 repeat of 2 s after 3 s of warm-up. This is the run after the fix that gave each reader its own draws and restarted the pipeline before each run.
- `memory.txt`: 1 repeat. This is the run after the fix that copies each query after the first measurement.

The runs that showed the three faults were overwritten by these runs. The faults are described in D19 section 11.

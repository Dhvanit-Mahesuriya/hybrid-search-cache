# CLAUDE.md

The student chose the name hybrid-search-cache: https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache (public). The local folder and the packages keep the working name `hybrid-cache`. Full brief: `../PROJECT_PROMPT.md` (not in this repository).

## Current milestone
M2 (module `simulator`), second design. The first one (D9) is finished: **NO_GO**, accepted by the student. The second one, "shrink" (D14), is approved, built and reviewed. **Its 80 runs with seeds 6 to 10 are approved.** The student starts them with `../run-d14.cmd`; they go to runs/m2/d14.
- Until all 80 runs are finished: do not edit, commit or switch branches in this repository. Each run records the commit, and mixed commits give no verdict.
- When the student says they are finished: `decide --plan d14 --runs runs/m2/d14 --out runs/m2/d14-report`. Show the report exactly as printed, then stop.
- Do not change D9 or D14, their rules or their numbers. D15 holds the implementation details of D14.
- Seeds 1 to 5 have been seen. Use seed 1 for checks and timing, never seeds 6 to 10.
- Runs: `batch --plan decision|d14 --out <dir>` (resumable; `--seeds 1` for checks), then `decide --plan decision|d14 --runs <dir>`. `decision` is D9.
- `python simulator/check_seed1.py` checks the saved seed-1 runs: D9 counts, the formula for small entries, stale results.
- Planted-bug check: `python simulator/mutations.py` (run from the repository root; restores every file; MUTATIONS_GRADLE names another Gradle script). Only D14: `python simulator/mutations.py "D14" "*D14*"`.
- `RefSimulation` (test code) is independent: the D14 part was written from D14 and D15 before the simulator had that code. Never make it call the simulator's strategies.
- Run the simulator with `java` directly (installDist), not `gradlew run`: Gradle timing is noisier. Free memory on this machine is low; a 100k cell needs about 450 MB of live heap.

## Build
- JDK 25 (Temurin). Gradle 9.9.4 through the wrapper.
- `./gradlew test` runs every test. `./gradlew :core:test --tests '*Golden*'` runs one class.
- Random tests print `seed=` on failure. Add a test that reruns that seed to `RegressionCasesTest` (create the class on the first failure).

## Invariants (see docs/CORRECTNESS.md)
- A list contains every live product that passes the filters, matches, and ranks at or above `floor`.
- Order inside a list: score descending, then product ID ascending.
- RRF order: exact fraction descending (cross-multiplied in `long`), then product ID ascending. Never compare RRF as `double`.
- An update is one atomic delete + insert. Refill need is checked only after both steps.
- A change with `seq <= lastAppliedSeq` has no effect.
- The checker in `testFixtures` has its own RRF (BigInteger). Never make it call `Rrf`.

## Conventions
- Plain Java, no framework in `core`. Small classes, comments explain why.
- Write the failing test before the rule it covers.
- Never write "first", "novel" or "state of the art". The spare-entry and refill idea comes from Yi et al., ICDE 2003. Credit it.
- M2 rules in docs/DECISIONS.md are frozen. Do not change them after seeing results.
- Do not push, publish or delete data without approval. Do not create git tags before the 80 runs are finished: `git describe` names the version of each run.

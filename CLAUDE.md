# CLAUDE.md

Temporary folder name: `hybrid-cache`. The student chooses the final name. Full brief: `../PROJECT_PROMPT.md`.

## Current milestone
M2: go or no-go simulator (module `simulator`). M1 is approved.
- Stage A: simulator, five strategies, tests, tie rate and overlap, runtime estimate, small trial run. Stop after Stage A.
- Stage A: accepted after review. Review fixes: runs/m2/REVIEW_FIXES.md. Do not start Stage B until approved.
- Stage B (only after approval): `batch --plan decision` (80 runs, resumable), then `decide --runs <dir>`. Decision rules: D9 third clarification.
- Planted-bug check: `python simulator/mutations.py` (run from the repository root; restores every file).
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
- Do not push, publish or delete data without approval.

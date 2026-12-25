# CLAUDE.md

## PAUSED (2026-12-25), M4 part 9
- **Where the work stopped:** in part 9 of M4 (documents and final reruns). Parts 1 to 8 are committed (last: 448b038). The student wrote "pause".
- **Done in part 9:** D17 and "Changes after the attack" in docs/DECISIONS.md; the M4 section and attack table in docs/CORRECTNESS.md; README section "Changes from a database"; 3 rows in runs/README.md. All 19 planted bugs on the fixed code: 19 of 19 caught, saved in runs/m4/mutations-after-attack.txt.
- **Half done:** the full test suite and CrashTest with 6 seeds on the fixed code were started and stopped cleanly at the pause (no result, nothing saved). The numbers in README and CORRECTNESS are still the ones from before the attack fixes (168 crashes, 27,216 answers, 144 of 144 planted bugs, 268 tests); they are true for those saved runs but not yet the final ones.
- **Next step:**
  1. Run `./gradlew test --rerun-tasks --parallel --max-workers=2 --continue` and save the counts as a new file runs/m4/all-tests-after-attack.txt (do not overwrite runs/m4/all-tests.txt). Save the kill and reader lines as runs/m4/kills-and-readers-after-attack.txt.
  2. Run `./gradlew :pipeline:test --tests '*CrashTest*' -Dcrash.seeds=6 --rerun` and save it as runs/m4/crash-6-seeds-after-attack.txt.
  3. Update the numbers in README (crash row, planted bugs 149 of 149, test count, attack row), CORRECTNESS (M4 evidence table) and runs/README.
  4. Commit part 9, then the end-of-M4 report, then ask before any push.

The student chose the name hybrid-search-cache: https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache (public). The local folder and the packages keep the working name `hybrid-cache`. Full brief: `../PROJECT_PROMPT.md` (not in this repository).

## How the student wants the work done (2026-12-25)
- Stop and wait only: after the M4 plan; at the end of M4; before any download, install, run of more than 1 hour, or push; if a check fails, or a rule or an earlier result would have to change. Otherwise continue without asking.
- Never fabricate results. Never change the results of D9, D14 or D16.
- Commit after every finished part (locally; pushes need approval).
- **Pause rule:** when the student writes "pause", stop within 10 minutes. Start nothing new, finish or cleanly stop the current small step, commit what works, write at the top of this file where the work stopped, what is half done and the next step, then say "safe to close".

## Current milestone
M2 (module `simulator`) is finished. The first design, "repair" (D9): **NO_GO**. The second, "shrink" (D14): **GO_WITH_SMALL_ENTRIES_ONLY**, accepted by the student on 2026-12-24. Runs: runs/m2/d14, report: runs/m2/d14-report. Limits: docs/DECISIONS.md, "Result of D14".
- **M3** (module `search`, Lucene, rules in D16), with small entries only. Order: 1 index and golden test, 2 frozen statistics and score test, 3 exact search with filters and ties, 4 move small entries only to `core`, 5 epochs, 6 real data, 7 planted bugs and attack. Steps 1 to 6 are done: the replay on real data had 0 differences. Decision B on ESCI: **DANGER** (D16). With 10,000 products a statistics epoch may last only 200 to 500 changes, but D14 needs about 1,000. With 100,000 products there is no danger. The student narrowed the claim: savings only for 100,000 products, default epoch 10,000 changes there. Step 7 is done: a separate agent broke the claim twice, both are fixed (CORRECTNESS, "M3, step 7"). **M3 approved on 2026-12-25.**
- **M4** (module `pipeline`, rules in D17): PostgreSQL 18.7 embedded by zonky (no Docker), outbox with a counter row, one relay, seq in the Lucene commit data, one read-write lock, restart with an empty cache. Plan: `../M4_PLAN.md`. Parts 1 to 8 are committed locally; part 9 (documents and final reruns) is half done, see the pause note at the top. Nothing of M4 is pushed. Never present the hit rates of the replay as savings.
- Pipeline tests: `./gradlew :pipeline:test` (about 4 minutes). More crashes: `--tests '*CrashTest*' -Dcrash.seeds=6` (about 8 minutes). PostgreSQL is unpacked into `pipeline/build/postgres` (110 MB). Planted bugs: `MUTATIONS_MODULE=pipeline python pipeline/mutations.py "M4"`.
- Every product change must go through `ProductStore`; direct SQL skips the outbox (D17).
- Real data: `python search/prepare_esci.py verify|select|pairs|embed`, files in `../data`, never in Git. Replay: class `EsciReplay`, run with `java` directly.
- Push the commits of a step only after the student approves it.
- On 2026-12-23 every commit got a new number. Runs and documents use the old ones; runs/README.md has the table. Never merge or push the old history (local tag `old-b52aa59`), and never force-push.
- Do not change D9 or D14, their rules or their numbers. D15 holds the implementation details of D14.
- Seeds 1 to 10 have been seen. A new design needs new seeds for its decision.
- Runs: `batch --plan decision|d14 --out <dir>` (resumable; `--seeds 1` for checks), then `decide --plan decision|d14 --runs <dir>`. `decision` is D9.
- `python simulator/check_seed1.py` checks the saved seed-1 runs: D9 counts, the formula for small entries, stale results.
- Compare two folders of runs row by row, without the measured times: `python simulator/compare_runs.py <saved> <new>`.
- Planted-bug check: `python simulator/mutations.py` (run from the repository root; restores every file; MUTATIONS_GRADLE names another Gradle script). Only D14: `python simulator/mutations.py "D14" "*D14*"`. Module `search` and the cache in `core`: `python search/mutations.py`. The bugs of steps 4, 5 and 7 need different test filters, see runs/m3/step7-mutations.txt.
- `RefSimulation` (test code) is independent: the D14 part was written from D14 and D15 before the simulator had that code. Never make it call the simulator's strategies.
- Run the simulator with `java` directly (installDist), not `gradlew run`: Gradle timing is noisier. Free memory on this machine is low; a 100k cell needs about 450 MB of live heap.

## Build
- JDK 25 (Temurin). Gradle 9.9.4 through the wrapper.
- `./gradlew test` runs every test. `./gradlew :core:test --tests '*Golden*'` runs one class.
- Random tests print `seed=` on failure. Add a test that reruns that seed to `RegressionCasesTest` (create the class on the first failure).

## Invariants (see docs/CORRECTNESS.md)
- Scores of different statistics epochs are never compared. Every small entry stores its epoch.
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
- Do not push, publish or delete data without approval. `git describe` names the version of each run, so a tag changes that name.

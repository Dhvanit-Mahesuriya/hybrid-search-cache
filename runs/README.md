# Saved runs

All data is simulated. Each run folder holds `results.jsonl` (one line per cache) and `run.json` (command, version of the program, Java version, time).

| Path | Content |
|---|---|
| [`m2/decision`](m2/decision) | The 80 runs that decided about repair (rules: D9), seeds 1 to 5 |
| [`m2/decision-report`](m2/decision-report) | The report made from them: no-go |
| [`m2/d14`](m2/d14) | The 80 runs that decided about shrink and small entries only (rules: D14), seeds 6 to 10, made with `b52aa59` |
| [`m2/d14-report`](m2/d14-report) | The report made from them: go, with small entries only |
| [`m2/check-seed1.txt`](m2/check-seed1.txt) | Checks before the test of shrink (rules: D14), made from the four `*seed1*` folders |
| [`m2/mutations.txt`](m2/mutations.txt), `m2/mutations-*.txt` | Planted bugs, and which test catches each |
| [`m2/STAGE_A.md`](m2/STAGE_A.md), [`m2/REVIEW_FIXES.md`](m2/REVIEW_FIXES.md) | Reports written before the first test, with `stats`, `timing*` and `trial-v2` |
| [`m3/step2-tests.txt`](m3/step2-tests.txt), [`m3/step2-mutations.txt`](m3/step2-mutations.txt) | M3, step 2: scores of the cache against Lucene, and the planted bugs |
| [`m3/step3-tests.txt`](m3/step3-tests.txt), [`m3/step3-mutations.txt`](m3/step3-mutations.txt) | M3, step 3: exact search with filters and ties against a full sort, and the planted bugs |
| [`m3/step4-seed1`](m3/step4-seed1), [`m3/step4-compare.txt`](m3/step4-compare.txt) | M3, step 4: the 16 runs of `m2/d14-seed1` again after small entries only moved to `core`, and the comparison row by row |
| [`m3/step4-tests.txt`](m3/step4-tests.txt), [`m3/step4-mutations.txt`](m3/step4-mutations.txt) | M3, step 4: the cache against fresh Lucene searches, and the planted bugs |
| [`m3/step5-tests.txt`](m3/step5-tests.txt), [`m3/step5-mutations.txt`](m3/step5-mutations.txt) | M3, step 5: statistics epochs, and the planted bugs |
| [`m3/step5-seed1`](m3/step5-seed1), [`m3/step5-compare.txt`](m3/step5-compare.txt) | Two of the runs in `m2/d14-seed1` again after step 5, compared row by row |
| [`m3/drift-small`](m3/drift-small) | M3, decision B on the small catalogue (simulated changes). Decides nothing |
| [`m3/replay`](m3/replay) | M3, step 6: replay with real ESCI products and queries. Prices, filters, popularity and changes are simulated |
| [`m3/step6-data.txt`](m3/step6-data.txt), [`m3/step6-tests.txt`](m3/step6-tests.txt), [`m3/step6-mutations.txt`](m3/step6-mutations.txt) | M3, step 6: files and hashes, vectors, tests, planted bugs |
| [`m3/drift-esci`](m3/drift-esci), [`m3/drift-esci-mutations.txt`](m3/drift-esci-mutations.txt) | M3, decision B on real ESCI products (simulated changes): 40 runs and the summary. This decides: DANGER |
| [`m3/step7`](m3/step7), [`m3/step7-tests.txt`](m3/step7-tests.txt), [`m3/step7-mutations.txt`](m3/step7-mutations.txt) | M3, step 7: after the attack and the fixes. Both replays again, a comparison with decision B, all tests, all 84 planted bugs |
| [`m4/crash-6-seeds.txt`](m4/crash-6-seeds.txt) | M4: crashes forced at 14 fixed points, 6 seeds, each followed by a restart and the checks |
| [`m4/kills-and-readers.txt`](m4/kills-and-readers.txt) | M4: three real process kills, and readers that compare the cache with a fresh search while changes come in |
| [`m4/mutations-first-run.txt`](m4/mutations-first-run.txt), [`m4/mutations-second-run.txt`](m4/mutations-second-run.txt), [`m4/all-tests.txt`](m4/all-tests.txt) | M4: the 14 planted bugs (11 caught in the first run, the other 3 after two added tests and one replaced bug), and all tests |
| [`m4/mutations-after-attack.txt`](m4/mutations-after-attack.txt), [`m4/all-tests-after-attack.txt`](m4/all-tests-after-attack.txt), [`m4/crash-6-seeds-after-attack.txt`](m4/crash-6-seeds-after-attack.txt), [`m4/kills-and-readers-after-attack.txt`](m4/kills-and-readers-after-attack.txt) | M4, after the attack and its fixes: all 19 planted bugs, all tests, the crashes with 6 seeds, the kills and readers again |
| [`m4/ci-linux.txt`](m4/ci-linux.txt) | M4: all tests on GitHub's Linux runner, including the pipeline tests with PostgreSQL for Linux |
| [`m5/first-start.txt`](m5/first-start.txt), [`m5/later-start.txt`](m5/later-start.txt) | M5: the Rank Lab's first start with 100,000 products (first load, index build, sizes on disk) and a later start |
| [`m5/real-data-check.txt`](m5/real-data-check.txt) | M5: 200 searches and 50 changes through the API on real data, each search compared with a fresh one |
| [`m5/mutations.txt`](m5/mutations.txt), [`m5/m4-mutations-on-m5-code.txt`](m5/m4-mutations-on-m5-code.txt) | M5: planted bugs in the server, and the M4 planted bugs again on the changed pipeline code |
| [`m5/all-tests.txt`](m5/all-tests.txt) | M5: every test of every module, offline |
| [`m5/mutations-after-attack.txt`](m5/mutations-after-attack.txt), [`m5/all-tests-after-attack.txt`](m5/all-tests-after-attack.txt) | M5: the planted bugs for the fix of the attack, and every test again after it |
| [`m5/real-data-check-after-attack.txt`](m5/real-data-check-after-attack.txt), [`m5/slow-clients-after-attack.txt`](m5/slow-clients-after-attack.txt) | M5: the real-data check again after the fix, and the attacker's slow-client script against the real server |
| [`m5/ci-linux.txt`](m5/ci-linux.txt) | M5: all tests on GitHub's Linux runner after the push, including the server tests |
| [`m6/mutations.txt`](m6/mutations.txt) | M6: planted bugs in the exact helper, the loop, the traffic, the run settings, the decision program and the fixed copy (D19, check a) |
| [`m6/all-tests.txt`](m6/all-tests.txt) | M6: every test of every module, and the test on 10,000 ESCI products, before the fixed copy |
| [`m6/checks-before-runs.txt`](m6/checks-before-runs.txt) | M6: the fixed copy, the timing run and the parallel check on seed 500, free disk and memory, before the 40 runs |
| [`m6/savings/`](m6/savings/), [`m6/savings-decision.txt`](m6/savings-decision.txt), [`m6/savings-log.txt`](m6/savings-log.txt) | M6: the 40 savings runs on 100,000 ESCI products (D19), the outcome of the decision program (HOLDS) and the run log |
| [`m6/checks/`](m6/checks/) | M6: the seed-500 runs of checks c and d (timing only, never results) |
| [`m6/system/`](m6/system/), [`m6/system-summary.txt`](m6/system-summary.txt) | M6: speed, the cache lock, memory per entry and the reader refresh on the real pipeline (D19 sections 3 to 6, commit ae7ed31), and their summary made by `measure/summarize_system.py` |
| [`m6/attack-brief.md`](m6/attack-brief.md), [`m6/attack-findings.md`](m6/attack-findings.md) | M6: the brief of the attack, as the review got it, and its findings with how each was checked |
| [`m6/attack/`](m6/attack/) | M6: the review's test file as it was written (in the repository one test was changed after checking, see the findings, row 5) and its last test run (55 tests, 8 failed) |
| [`m6/system-smoke/`](m6/system-smoke/) | M6: the last smoke run of each mode of the harness, tests of the program only, never results |
| [`m6/ci-linux.txt`](m6/ci-linux.txt) | M6: the Linux CI of the push of M6 (commit 9ec437b): 384 tests passed |
| [`m7/mutations.txt`](m7/mutations.txt) | M7: the planted bugs of the database password and the TTL panel (D20), and the test fixed after one was missed |
| [`m7/all-tests.txt`](m7/all-tests.txt) | M7: every test at the end of M7, 409, 0 failures |
| [`m7/clean-clone.txt`](m7/clean-clone.txt) | M7: the README commands in a fresh clone, and the gap they found |
| [`m7/check-numbers.txt`](m7/check-numbers.txt) | M7: every number of README.md and docs/RESULTS.md checked against its run, code or rule by `docs/check_numbers.py`, 310 numbers, 0 problems |
| [`m7/ci-linux.txt`](m7/ci-linux.txt) | M7: the Linux CI result of c0318ef (v1.0), 401 tests passed |
| [`m6/savings-decision-after-attack.txt`](m6/savings-decision-after-attack.txt), [`m6/mutations-after-attack.txt`](m6/mutations-after-attack.txt), [`m6/all-tests-after-attack.txt`](m6/all-tests-after-attack.txt) | M6: the fixed decision program on the 40 runs (equal to the first), the planted bugs of the fixes, and every test after the fixes |
| `m1-tests.txt`, `m2/*-tests.txt` | Output of the test suite at earlier steps |

## Which version made which run

`run.json` and the documents name the version by its commit number. On 2026-12-23 one line was removed from every commit message, and that gave every commit a new number. The files in each commit stayed the same. This table translates the numbers.

| Number in runs and documents | Commit now | Message |
|---|---|---|
| `b52aa59` | [`c38ec1d`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/c38ec1d5c88391bf2024d920ca8030d9f097d83e) | README for GitHub, MIT license, and notes for the 80 D14 runs. **All 80 runs in `m2/d14` were made with this version. Both commits have the same files** |
| `381d7d6` | [`6c12310`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/6c12310cdbed58ed25976d81ebee058417bcc2c8) | Checks on seed 1 before the D14 runs, and one corrected count in D14 |
| `3cd548f` | [`4ada3d1`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/4ada3d18c2114ba85dd8b4033001c3ba0a748593) | Test C1 and C2 alone in the D14 decision program |
| `b5b67fc` | [`d9eefa9`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/d9eefa92ac39f891ccc28a68263dfcbe37d77a97) | D14 plan for batch and decide, and planted bugs for D14 |
| `1c6e90c` | [`91ea34e`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/91ea34e0cd7ffbb2648a25f751dbd99f733177db) | Add shrink, full entries only and small entries only to the simulator (D14) |
| `ed5b80e` | [`2d69775`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/2d6977529955bf57cca35170e59b7bd2104d0051) | Independent reference for D14, before any simulator code for it |
| `8ac4c23` | [`d6d0af9`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/d6d0af9fbe086091c858bab1490655f4bd9cbd8f) | D14: strategy "shrink", approved rules, before any code |
| `2eecada` | [`0259adb`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/0259adbae77d7811530d1cb445e70e74f6cb8bb9) | Test three D9 workload settings: 0.6, 0.8 and random product IDs |
| `fee3356` | [`a63b13d`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/a63b13de03f7a3bfa953cd22880cd3adbcc22b2c) | D9 result: NO_GO (1 of 8 and 0 of 8 cells) |
| `3c73c8c` | [`ba522f0`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/ba522f079503c227df2c10c62032df8a5dfcaf0d) | D9: student approved the two extra no-verdict conditions |
| `0f5a3ee` | [`1459458`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/1459458edd582766ced90a58759f7c5d32769405) | M2 review: full-length alpha 0.6 timing, review report, Stage B plan |
| `cbf6f06` | [`efab4a1`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/efab4a18ef24841a53d3d1f8e50e99bf990bcc47) | M2 review fixes: faster memo, periodic full check, TTL once, search causes, decision program |
| `1699ac2` | [`bb47541`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/bb475411c055d806a7138a963aa2ee3acf8e5816) | Untrack JVM crash logs (out of native memory); ignore them |
| `46bda73` | [`3d0f11c`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/3d0f11cea0592448caeec1d201b35f69e66da137) | M2 stage A: stats, timing runs, report, D13 measurement notes |
| `288a3cc` | [`69e0938`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/69e0938d831a20a1b5743e00ca4be8da5f2dcf08) | M2: faster simulator backend with identical results; deterministic BM25 sum order |
| `145322a` | [`7f39a1d`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/7f39a1d9b433bc7f23d3bf452aecfaba8968ceea) | M2 stage A: simulator, five strategies, memory model, LRU, tests |
| `85bd391` | [`930755c`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/930755c768e4713cade0963c9df46dbc3150cb90) | D9: vector noise 0.2, remaining workload details; M2 starts |
| `43ea2d9` | [`0fb75a0`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/0fb75a0f445c9e1ea26ebe47e4bd0c6b33d056bb) | M1 review fixes: input bounds, large random test, no jqwik |
| `8330b30` | [`ee4c0f3`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/ee4c0f3838f8eeed36cf67b23bc4065e56ad0b27) | Ignore jqwik local database |
| `70dc831` | [`d4e0629`](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/commit/d4e06297b9854c586035d15b77a92cd7945f81a5) | M1: repair core with exact RRF and brute-force checker |

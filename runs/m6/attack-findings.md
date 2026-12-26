# The attack at the end of M6: findings, and how each was checked

An independent review got only three things: an export of commit 436e8a7 (`git archive`, without the runs folder) in `D:/Projects/Project-1/.tmp/attack-m6`, the brief ([attack-brief.md](attack-brief.md), unchanged) and D19. It was told not to read the README, the local notes file, `docs/` or the planted bugs. It wrote its tests in `measure/src/test/java/hybridcache/sim/AttackM6Test.java` of the export: 19 tests, 8 of them failing as breaks. It ran `:measure:test` in the export: 55 tests, 8 failures, all in its own file. It notes that the local notes file of the export was shown to it automatically, and that it did not use it.

Every finding was checked against the real repository before anything was changed:
- The measure code of the export equals the repository's (only line endings differ).
- Its test file, copied unchanged into the repository, failed there with the same 8 tests.
- The 40 saved runs were checked with an independent script for each finding. The details are below.

## Breaks

| # | Finding | Checked in the repository | Do the 40 saved runs have it? | Now |
|---|---|---|---|---|
| 1 | `DecisionM6.check` never compared alpha, rate and mix with D19. With every rate, alpha or mix of the 40 runs changed to a wrong value, the outcome was HOLDS instead of no verdict. A wrong rate also changes the epoch addition. | Confirmed: `runsWithAWrongRateGiveNoVerdict`, `...AlphaGive...` and `...MixGive...` failed. | No. All 40 runs are exactly the 8 cells of D19 × seeds 501 to 505, each once. The folder names and the command lines of `run.json` match their cells. | The cell and seed of each run must be values of D19 (`DecisionM6.d19Key`). |
| 2 | A run made without the checks at every read of the first 2,000 measured reads still has 2,200 checked reads, so the limit "fewer than 2,000" could not see it. The real schedule gives 4,180. | Confirmed: `aRunWithoutTheFirst2000ChecksGivesNoVerdict` failed. | No. Every one of the 760 result lines has `checkedReads` 4,180. The 2,000 is a constant of `M6Cell`; the run command has no option for it. | The checked reads must equal the count of D19's schedule, computed read by read (`expectedCheckedReads`, 4,180). The test fakes used 3,980; now 4,180. |
| 3 | A seed written "0501" doubled seed 501 without being seen as a duplicate (the duplicate test used the text, the seed test the number). | Confirmed: `aDoubledRunWithAnotherSpellingOfTheSeedGivesNoVerdict` failed. | No. Every seed is a plain integer; no cell has a seed twice. | Duplicates are found by the values. |
| 4 | A run without a "rate" field stopped the decision with `NumberFormatException` instead of giving no verdict. | Confirmed: `aRunWithoutARateFieldGivesNoVerdictAndDoesNotThrow` failed. | No. Every line has every field. | A missing or unreadable alpha, rate, mix or seed gives no verdict. |
| 5 | The change that comes before the first measured read is counted as warm-up in `StrategyResult.changes` (0 or 1 per run). | Confirmed: the review's test failed. | Yes, as in every run of D9 and D14: `Simulation` counts the same way, and `M6SimulationTest` requires the two to agree. | **Kept.** The change reaches the strategies; only the reported number of changes is affected, by at most 1. The decision of D19 does not use it. The test now states the behaviour (`...CountedAsWarmUpAsInTheSimulator`). |
| 6 | `FixedCopy.verify` accepted a manifest that lists a jar twice, first with a wrong hash, then with the true one. | Confirmed: `aManifestThatListsAJarTwiceIsRefused` failed. | No. The manifest of `m6-program/3090c8a` has 5 lines for its 5 jars, each named once. | A file listed twice is refused. |

The review also wrote that `load` ignores the `HELPER-FAILURE-*.txt` files. That is not a break, because a failed run is incomplete and is missing from the 40. But the decision now gives no verdict if such a file is in the folder (`folderProblems`). The 40 runs have none.

## What held

The review found no break in the helper (`LuceneExact`). It tested these with a full Lucene check of 4 queries after every change: ties at the last place, price bounds, changes of only the vector, only the text or only the brand, deletes, a reused ID, a new epoch inside the sequence, and a search deeper than the memo. It also found these correct:
- the counters;
- the check schedule (exactly 4,180, with the boundaries);
- the 0.70 limit with a tiny epoch addition, the median, the TTL tie rule;
- integer overflow at the size of D19;
- the refusals of the fixed copy (case, missing file, folder, commit).

## After the fixes

- The fixed decision program, run on the saved 40 runs, gives an output equal byte for byte to [savings-decision.txt](savings-decision.txt) ([rerun](savings-decision-after-attack.txt)): **HOLDS, 8 of 8 cells, unchanged.**
- Measure tests: 57, 0 failures (36 before the attack, the review's 19, and 2 new).
- 7 new planted bugs, one for each fix: see [mutations-after-attack.txt](mutations-after-attack.txt).

# Go or no-go decision (simulated data, D14)

Result: **GO_WITH_SMALL_ENTRIES_ONLY**

- Verdict for shrink: GO
- Verdict for small entries only, by the same rules: GO
- Version: b52aa59

## Main budget, 384 dimensions

Median list-searches over seeds 6 to 10. C1: at least 30% fewer than the best TTL. C2: at least 30% fewer than delete-affected.

| Cell | Best qualifying TTL | Its searches | Delete-affected | Full only | Shrink | C1 | C2 | Wins | Small only | C1 | C2 | Wins | Shrink 30% below small only |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| n=10000 a=0.9 rate=1 BALANCED | ttl-10000 | 88890 | 89629 | 93158 | 18484 | yes | yes | yes | 18954 | yes | yes | yes | no |
| n=10000 a=0.9 rate=1 PRICE_HEAVY | ttl-20000 | 60010 | 89272 | 93170 | 12600 | yes | yes | yes | 12702 | yes | yes | yes | no |
| n=10000 a=0.9 rate=10 BALANCED | ttl-2000 | 169164 | 97451 | 93070 | 62676 | yes | yes | yes | 88806 | yes | no | no | no |
| n=10000 a=0.9 rate=10 PRICE_HEAVY | ttl-2000 | 169164 | 93014 | 93096 | 46962 | yes | yes | yes | 57748 | yes | yes | yes | no |
| n=10000 a=1.2 rate=1 BALANCED | ttl-10000 | 47750 | 26215 | 26494 | 12604 | yes | yes | yes | 15090 | yes | yes | yes | no |
| n=10000 a=1.2 rate=1 PRICE_HEAVY | ttl-20000 | 35066 | 25546 | 26496 | 9090 | yes | yes | yes | 9878 | yes | yes | yes | no |
| n=10000 a=1.2 rate=10 BALANCED | ttl-1000 | 105210 | 36757 | 26425 | 22840 | yes | yes | yes | 47550 | yes | no | no | yes |
| n=10000 a=1.2 rate=10 PRICE_HEAVY | ttl-2000 | 85396 | 30503 | 26444 | 20315 | yes | yes | yes | 34010 | yes | no | no | yes |
| n=100000 a=0.9 rate=1 BALANCED | ttl-100000 | 15240 | 97771 | 102374 | 10602 | yes | yes | yes | 10610 | yes | yes | yes | no |
| n=100000 a=0.9 rate=1 PRICE_HEAVY | ttl-100000 | 15240 | 97714 | 102376 | 10128 | yes | yes | yes | 10134 | yes | yes | yes | no |
| n=100000 a=0.9 rate=10 BALANCED | ttl-10000 | 88890 | 98730 | 102362 | 21568 | yes | yes | yes | 22556 | yes | yes | yes | no |
| n=100000 a=0.9 rate=10 PRICE_HEAVY | ttl-20000 | 60010 | 98226 | 102372 | 13948 | yes | yes | yes | 14072 | yes | yes | yes | no |
| n=100000 a=1.2 rate=1 BALANCED | ttl-100000 | 13020 | 28213 | 29726 | 6678 | yes | yes | yes | 6822 | yes | yes | yes | no |
| n=100000 a=1.2 rate=1 PRICE_HEAVY | ttl-100000 | 13020 | 28128 | 29728 | 6052 | yes | yes | yes | 6108 | yes | yes | yes | no |
| n=100000 a=1.2 rate=10 BALANCED | ttl-10000 | 47750 | 29191 | 29714 | 14204 | yes | yes | yes | 17188 | yes | yes | yes | no |
| n=100000 a=1.2 rate=10 PRICE_HEAVY | ttl-50000 | 20864 | 28617 | 29718 | 10530 | yes | yes | yes | 11812 | yes | yes | yes | no |

## Winning cells of 8, and the checks that decide nothing

| Setting | Products | Shrink wins | Small only wins | Shrink 30% below small only |
|---|---|---|---|---|
| Main budget, 384 dimensions (decides) | 10000 | 8 | 5 | 2 |
| Main budget, 384 dimensions (decides) | 100000 | 8 | 8 | 0 |
| 2,640,000 bytes (500 entries) | 10000 | 4 | 4 | 0 |
| 2,640,000 bytes (500 entries) | 100000 | 1 | 1 | 0 |
| 792,000 bytes (150 entries) | 10000 | 1 | 1 | 0 |
| 792,000 bytes (150 entries) | 100000 | 0 | 0 | 0 |
| 8 bytes per list entry | 10000 | 8 | 3 | 4 |
| 8 bytes per list entry | 100000 | 8 | 7 | 0 |
| 64 dimensions | 10000 | 8 | 3 | 7 |
| 64 dimensions | 100000 | 8 | 7 | 4 |

## Beside the verdict (main budget, 384 dimensions)

Searches by cause and entries at the end come from the run with the median number of searches. CPU times are medians of the mean times, without the searches themselves.

| Cell | Strategy | Searches | First | Evicted | Invalidated | Refill | Full at the end | Small at the end | us per change | us per read |
|---|---|---|---|---|---|---|---|---|---|---|
| n=10000 a=0.9 rate=1 BALANCED | delete-affected | 89629 | 2590 | 85470 | 1569 | 0 | 1873 | 0 | 5418.2 | 10.97 |
| n=10000 a=0.9 rate=1 BALANCED | shrink | 18484 | 2612 | 178 | 15694 | 0 | 53 | 4359 | 3920.3 | 7.16 |
| n=10000 a=0.9 rate=1 BALANCED | full-only | 93158 | 2590 | 90568 | 0 | 0 | 1758 | 0 | 4530.9 | 12.26 |
| n=10000 a=0.9 rate=1 BALANCED | small-only | 18954 | 2612 | 160 | 16182 | 0 | 0 | 4405 | 3278.9 | 5.58 |
| n=10000 a=0.9 rate=1 PRICE_HEAVY | delete-affected | 89272 | 2590 | 85806 | 876 | 0 | 1864 | 0 | 6873.6 | 15.69 |
| n=10000 a=0.9 rate=1 PRICE_HEAVY | shrink | 12600 | 2612 | 3294 | 6694 | 0 | 0 | 4505 | 4428.4 | 8.47 |
| n=10000 a=0.9 rate=1 PRICE_HEAVY | full-only | 93170 | 2590 | 90580 | 0 | 0 | 1758 | 0 | 6387.5 | 18.19 |
| n=10000 a=0.9 rate=1 PRICE_HEAVY | small-only | 12702 | 2612 | 3266 | 6824 | 0 | 0 | 4505 | 4677.7 | 6.68 |
| n=10000 a=0.9 rate=10 BALANCED | delete-affected | 97451 | 2560 | 79792 | 15099 | 0 | 1984 | 0 | 3581.9 | 8.51 |
| n=10000 a=0.9 rate=10 BALANCED | shrink | 62676 | 2670 | 0 | 60004 | 2 | 1069 | 1736 | 2906.9 | 11.61 |
| n=10000 a=0.9 rate=10 BALANCED | full-only | 93070 | 2590 | 90478 | 0 | 2 | 1761 | 0 | 3205.4 | 9.83 |
| n=10000 a=0.9 rate=10 BALANCED | small-only | 88806 | 2612 | 0 | 86194 | 0 | 0 | 2320 | 1152.1 | 7.82 |
| n=10000 a=0.9 rate=10 PRICE_HEAVY | delete-affected | 93014 | 2612 | 82918 | 7484 | 0 | 1930 | 0 | 3378.4 | 7.35 |
| n=10000 a=0.9 rate=10 PRICE_HEAVY | shrink | 46962 | 2612 | 0 | 44350 | 0 | 660 | 2771 | 2651.4 | 7.74 |
| n=10000 a=0.9 rate=10 PRICE_HEAVY | full-only | 93096 | 2590 | 90506 | 0 | 0 | 1760 | 0 | 3127.4 | 8.16 |
| n=10000 a=0.9 rate=10 PRICE_HEAVY | small-only | 57748 | 2612 | 0 | 55136 | 0 | 0 | 3218 | 1539.5 | 5.71 |
| n=10000 a=1.2 rate=1 BALANCED | delete-affected | 26215 | 5354 | 18776 | 2085 | 0 | 1917 | 0 | 3437.6 | 2.49 |
| n=10000 a=1.2 rate=1 BALANCED | shrink | 12604 | 5332 | 0 | 7272 | 0 | 636 | 2850 | 2326.1 | 3.39 |
| n=10000 a=1.2 rate=1 BALANCED | full-only | 26494 | 5438 | 21056 | 0 | 0 | 1765 | 0 | 2881.7 | 2.77 |
| n=10000 a=1.2 rate=1 BALANCED | small-only | 15090 | 5332 | 0 | 9758 | 0 | 0 | 3378 | 1391.4 | 2.32 |
| n=10000 a=1.2 rate=1 PRICE_HEAVY | delete-affected | 25546 | 5354 | 19220 | 972 | 0 | 1889 | 0 | 3548.9 | 2.61 |
| n=10000 a=1.2 rate=1 PRICE_HEAVY | shrink | 9090 | 5430 | 0 | 3660 | 0 | 267 | 3814 | 2591.7 | 2.86 |
| n=10000 a=1.2 rate=1 PRICE_HEAVY | full-only | 26496 | 5438 | 21058 | 0 | 0 | 1764 | 0 | 3084.0 | 2.84 |
| n=10000 a=1.2 rate=1 PRICE_HEAVY | small-only | 9878 | 5430 | 0 | 4448 | 0 | 0 | 4040 | 1911.7 | 2.04 |
| n=10000 a=1.2 rate=10 BALANCED | delete-affected | 36757 | 5430 | 11888 | 19439 | 0 | 2391 | 0 | 5938.0 | 10.96 |
| n=10000 a=1.2 rate=10 BALANCED | shrink | 22840 | 5354 | 0 | 17482 | 4 | 1490 | 691 | 6266.6 | 16.94 |
| n=10000 a=1.2 rate=10 BALANCED | full-only | 26425 | 5438 | 20986 | 0 | 1 | 1769 | 0 | 6408.1 | 10.84 |
| n=10000 a=1.2 rate=10 BALANCED | small-only | 47550 | 5430 | 0 | 42120 | 0 | 0 | 1324 | 1404.5 | 11.25 |
| n=10000 a=1.2 rate=10 PRICE_HEAVY | delete-affected | 30503 | 5354 | 16254 | 8895 | 0 | 2014 | 0 | 6636.1 | 7.56 |
| n=10000 a=1.2 rate=10 PRICE_HEAVY | shrink | 20315 | 5354 | 0 | 14960 | 1 | 1234 | 1350 | 6217.3 | 13.73 |
| n=10000 a=1.2 rate=10 PRICE_HEAVY | full-only | 26444 | 5438 | 21006 | 0 | 0 | 1768 | 0 | 6911.4 | 8.21 |
| n=10000 a=1.2 rate=10 PRICE_HEAVY | small-only | 34010 | 5332 | 0 | 28678 | 0 | 0 | 1955 | 2004.7 | 8.38 |
| n=100000 a=0.9 rate=1 BALANCED | delete-affected | 97771 | 2612 | 95014 | 145 | 0 | 1665 | 0 | 3938.7 | 11.09 |
| n=100000 a=0.9 rate=1 BALANCED | shrink | 10602 | 2612 | 5818 | 2172 | 0 | 0 | 4505 | 2530.2 | 4.76 |
| n=100000 a=0.9 rate=1 BALANCED | full-only | 102374 | 2612 | 99762 | 0 | 0 | 1573 | 0 | 3590.3 | 11.84 |
| n=100000 a=0.9 rate=1 BALANCED | small-only | 10610 | 2612 | 5814 | 2184 | 0 | 0 | 4505 | 2648.6 | 3.89 |
| n=100000 a=0.9 rate=1 PRICE_HEAVY | delete-affected | 97714 | 2612 | 95056 | 46 | 0 | 1665 | 0 | 5381.9 | 15.15 |
| n=100000 a=0.9 rate=1 PRICE_HEAVY | shrink | 10128 | 2612 | 6628 | 888 | 0 | 0 | 4505 | 3517.4 | 7.92 |
| n=100000 a=0.9 rate=1 PRICE_HEAVY | full-only | 102376 | 2612 | 99764 | 0 | 0 | 1572 | 0 | 5378.2 | 16.75 |
| n=100000 a=0.9 rate=1 PRICE_HEAVY | small-only | 10134 | 2612 | 6628 | 894 | 0 | 0 | 4505 | 3474.7 | 5.37 |
| n=100000 a=0.9 rate=10 BALANCED | delete-affected | 98730 | 2612 | 94520 | 1598 | 0 | 1678 | 0 | 10164.2 | 34.11 |
| n=100000 a=0.9 rate=10 BALANCED | shrink | 21568 | 2670 | 0 | 18898 | 0 | 131 | 4124 | 7127.9 | 19.68 |
| n=100000 a=0.9 rate=10 BALANCED | full-only | 102362 | 2612 | 99750 | 0 | 0 | 1573 | 0 | 8442.0 | 41.25 |
| n=100000 a=0.9 rate=10 BALANCED | small-only | 22556 | 2670 | 0 | 19886 | 0 | 0 | 4239 | 5906.6 | 17.41 |
| n=100000 a=0.9 rate=10 PRICE_HEAVY | delete-affected | 98226 | 2612 | 94826 | 788 | 0 | 1669 | 0 | 3365.4 | 9.01 |
| n=100000 a=0.9 rate=10 PRICE_HEAVY | shrink | 13948 | 2560 | 1336 | 10052 | 0 | 0 | 4502 | 2177.6 | 4.10 |
| n=100000 a=0.9 rate=10 PRICE_HEAVY | full-only | 102372 | 2612 | 99760 | 0 | 0 | 1573 | 0 | 3217.6 | 10.24 |
| n=100000 a=0.9 rate=10 PRICE_HEAVY | small-only | 14072 | 2560 | 1316 | 10196 | 0 | 0 | 4502 | 2173.6 | 3.52 |
| n=100000 a=1.2 rate=1 BALANCED | delete-affected | 28213 | 5438 | 22610 | 165 | 0 | 1669 | 0 | 3239.8 | 3.24 |
| n=100000 a=1.2 rate=1 BALANCED | shrink | 6678 | 5332 | 0 | 1346 | 0 | 7 | 4485 | 2150.3 | 2.80 |
| n=100000 a=1.2 rate=1 BALANCED | full-only | 29726 | 5438 | 24288 | 0 | 0 | 1574 | 0 | 2943.2 | 3.56 |
| n=100000 a=1.2 rate=1 BALANCED | small-only | 6822 | 5332 | 0 | 1490 | 0 | 0 | 4486 | 1696.7 | 2.20 |
| n=100000 a=1.2 rate=1 PRICE_HEAVY | delete-affected | 28128 | 5438 | 22628 | 62 | 0 | 1669 | 0 | 3267.3 | 3.10 |
| n=100000 a=1.2 rate=1 PRICE_HEAVY | shrink | 6052 | 5430 | 98 | 524 | 0 | 0 | 4506 | 2217.4 | 2.70 |
| n=100000 a=1.2 rate=1 PRICE_HEAVY | full-only | 29728 | 5438 | 24290 | 0 | 0 | 1574 | 0 | 2999.7 | 3.49 |
| n=100000 a=1.2 rate=1 PRICE_HEAVY | small-only | 6108 | 5430 | 96 | 582 | 0 | 0 | 4506 | 1905.2 | 1.88 |
| n=100000 a=1.2 rate=10 BALANCED | delete-affected | 29191 | 5438 | 21998 | 1755 | 0 | 1691 | 0 | 3299.3 | 3.45 |
| n=100000 a=1.2 rate=10 BALANCED | shrink | 14204 | 5430 | 0 | 8774 | 0 | 649 | 2636 | 2464.8 | 4.24 |
| n=100000 a=1.2 rate=10 BALANCED | full-only | 29714 | 5438 | 24276 | 0 | 0 | 1575 | 0 | 2837.0 | 3.79 |
| n=100000 a=1.2 rate=10 BALANCED | small-only | 17188 | 5430 | 0 | 11758 | 0 | 0 | 3146 | 1359.5 | 2.97 |
| n=100000 a=1.2 rate=10 PRICE_HEAVY | delete-affected | 28617 | 5438 | 22310 | 869 | 0 | 1678 | 0 | 3346.8 | 3.31 |
| n=100000 a=1.2 rate=10 PRICE_HEAVY | shrink | 10530 | 5332 | 0 | 5198 | 0 | 338 | 3540 | 2466.9 | 3.52 |
| n=100000 a=1.2 rate=10 PRICE_HEAVY | full-only | 29718 | 5438 | 24280 | 0 | 0 | 1575 | 0 | 3020.5 | 3.55 |
| n=100000 a=1.2 rate=10 PRICE_HEAVY | small-only | 11812 | 5332 | 0 | 6480 | 0 | 0 | 3821 | 1643.9 | 2.48 |

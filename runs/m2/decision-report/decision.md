# Go or no-go decision (simulated data, D9)

Verdict: **NO_GO**

Version: 3c73c8c

| Cell | Best qualifying TTL | Its median searches | Delete-affected | Repair | C1 | C2 | Wins |
|---|---|---|---|---|---|---|---|
| n=10000 a=0.9 rate=1 BALANCED | ttl-10000 | 88766 | 58914 | 84398 | no | no | no |
| n=10000 a=0.9 rate=1 PRICE_HEAVY | ttl-20000 | 59996 | 58483 | 84426 | no | no | no |
| n=10000 a=0.9 rate=10 BALANCED | ttl-1000 | 203528 | 68665 | 84254 | yes | no | no |
| n=10000 a=0.9 rate=10 PRICE_HEAVY | ttl-2000 | 168854 | 62569 | 84332 | yes | no | no |
| n=10000 a=1.2 rate=1 BALANCED | ttl-10000 | 47678 | 17304 | 23786 | yes | no | no |
| n=10000 a=1.2 rate=1 PRICE_HEAVY | ttl-20000 | 35088 | 16516 | 23800 | yes | no | no |
| n=10000 a=1.2 rate=10 BALANCED | ttl-1000 | 104984 | 34468 | 23714 | yes | yes | yes |
| n=10000 a=1.2 rate=10 PRICE_HEAVY | ttl-2000 | 85228 | 24518 | 23750 | yes | no | no |
| n=100000 a=0.9 rate=1 BALANCED | ttl-100000 | 15216 | 70932 | 98984 | no | no | no |
| n=100000 a=0.9 rate=1 PRICE_HEAVY | ttl-100000 | 15216 | 70859 | 98984 | no | no | no |
| n=100000 a=0.9 rate=10 BALANCED | ttl-10000 | 88766 | 71851 | 98970 | no | no | no |
| n=100000 a=0.9 rate=10 PRICE_HEAVY | ttl-20000 | 59996 | 71363 | 98974 | no | no | no |
| n=100000 a=1.2 rate=1 BALANCED | ttl-100000 | 12922 | 19631 | 28642 | no | no | no |
| n=100000 a=1.2 rate=1 PRICE_HEAVY | ttl-100000 | 12922 | 19590 | 28644 | no | no | no |
| n=100000 a=1.2 rate=10 BALANCED | ttl-10000 | 47678 | 21069 | 28630 | yes | no | no |
| n=100000 a=1.2 rate=10 PRICE_HEAVY | ttl-20000 | 35088 | 20248 | 28634 | no | no | no |

Winning cells at 10000 products: 1 of 8
Winning cells at 100000 products: 0 of 8

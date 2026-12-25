"""Checks the running Rank Lab server on the real data (M5, D18).

    python server/check_real_data.py [--port 8080] [--data ../data] [--seed 5]

Makes 200 searches and 50 product changes through the HTTP API, in one seeded order. Every search is compared with the
fresh search of /api/explain, made right after it with no change in between (each change is applied before the next
search). Prints a summary; it changes products in the server's database.

Uses only the Python standard library. The queries and their brands come from the queries.tsv of search/prepare_esci.py.
"""
import argparse
import json
import random
import sys
import time
import urllib.error
import urllib.parse
import urllib.request


def call(port, method, path, form=None):
    data = None if form is None else urllib.parse.urlencode(form).encode()
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=data, method=method)
    if method != "GET":
        req.add_header("Origin", f"http://127.0.0.1:{port}")
        req.add_header("Content-Type", "application/x-www-form-urlencoded")
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


def wait_applied(port, seq):
    end = time.time() + 60
    while time.time() < end:
        _, m = call(port, "GET", "/api/metrics")
        if m["appliedSeq"] >= seq and m["lag"] == 0:
            return m
        time.sleep(0.02)
    raise SystemExit(f"change {seq} was not applied within 60 s")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8080)
    ap.add_argument("--data", default="../data")
    ap.add_argument("--seed", type=int, default=5)
    a = ap.parse_args()
    rnd = random.Random(a.seed)
    with open(f"{a.data}/queries.tsv", encoding="utf-8") as f:
        rows = [line.rstrip("\n").split("\t") for line in f]
    # A small pool, so that some searches repeat and come from the cache.
    pool = rnd.sample(rows, 60)
    _, start = call(a.port, "GET", "/api/metrics")

    searches = from_cache = differences = refused = 0
    changes = {"update": 0, "delete": 0, "add": 0}
    deleted_from_cache = 0
    last_ids = []
    millis = []
    for step in range(250):
        if step % 5 == 4:  # 50 changes
            kind = rnd.choice(["update", "delete", "add"])
            if kind != "add" and not last_ids:
                kind = "add"
            if kind == "update":
                pid = rnd.choice(last_ids)
                status, r = call(a.port, "POST", f"/api/products/{pid}/price", {"price": f"{rnd.randint(1, 500)}.{rnd.randint(0, 99):02d}"})
            elif kind == "delete":
                pid = last_ids.pop(rnd.randrange(len(last_ids)))
                status, r = call(a.port, "DELETE", f"/api/products/{pid}")
            else:
                _, offered = call(a.port, "GET", "/api/products/set-aside")
                pid = rnd.choice(offered["products"])["id"]
                status, r = call(a.port, "POST", "/api/products/add", {"id": str(pid)})
            if status != 200:
                raise SystemExit(f"change {kind} of {pid} refused: {status} {r}")
            wait_applied(a.port, r["seq"])
            _, recent = call(a.port, "GET", "/api/changes/recent")
            applied = [c for c in recent["changes"] if c["seq"] == r["seq"]]
            if not applied or applied[0]["kind"] != kind:
                raise SystemExit(f"change {r['seq']} not in /api/changes/recent as {kind}: {recent}")
            deleted_from_cache += applied[0]["deletedFromCache"]
            changes[kind] += 1
            continue
        text, brand = rnd.choice(pool)[:2]
        params = {"q": text}
        if brand and rnd.random() < 0.3:
            params["brand"] = brand
        if rnd.random() < 0.3:
            lo = rnd.randint(0, 40)
            params["minPrice"], params["maxPrice"] = str(lo), str(lo + rnd.randint(5, 200))
        qs = urllib.parse.urlencode(params)
        t = time.perf_counter()
        status, s = call(a.port, "GET", "/api/search?" + qs)
        millis.append((time.perf_counter() - t) * 1000)
        if status == 400:  # for example a brand that the catalogue does not have
            refused += 1
            continue
        if status != 200:
            raise SystemExit(f"search failed: {status} {s}")
        _, e = call(a.port, "GET", "/api/explain?" + qs)
        ids = [p["id"] for p in s["results"]]
        if ids != e["fresh"] or not e["same"]:
            differences += 1
            print("DIFFERENT", qs, ids, e["fresh"], file=sys.stderr)
        searches += 1
        from_cache += s["fromCache"]
        if ids:
            last_ids = ids[:]

    _, end = call(a.port, "GET", "/api/metrics")
    millis.sort()
    print("Real ESCI products and queries; prices, filters and changes are simulated. Through the HTTP API of the Rank Lab.")
    print(f"seed {a.seed}: {searches} searches compared with a fresh search, differences: {differences}; "
          f"{refused} searches refused with 400")
    print(f"answered from the cache: {from_cache} of {searches}")
    print(f"changes through the API: {sum(changes.values())} ({changes}); cached answers they deleted: {deleted_from_cache}")
    print(f"metrics before: hits {start['hits']}, misses {start['misses']}, change {start['appliedSeq']}; "
          f"after: hits {end['hits']}, misses {end['misses']}, change {end['appliedSeq']}, lag {end['lag']}, "
          f"epoch {end['epoch']}, cache emptied because scoring failed {end['cacheEmptiedBecauseScoringFailed']}, "
          f"server errors {end['serverErrors']}")
    print(f"time of /api/search seen by this client (not a speed claim): median {millis[len(millis) // 2]:.1f} ms, "
          f"slowest {millis[-1]:.1f} ms")
    return 1 if differences else 0


if __name__ == "__main__":
    sys.exit(main())

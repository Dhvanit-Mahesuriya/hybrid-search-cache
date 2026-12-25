"""Prepares the ESCI data for the replay of M3 step 6 (rules: docs/DECISIONS.md, D16).

Usage (from the repository root), with DATA = the data folder outside Git, default ../data:
  python search/prepare_esci.py verify    checks size and SHA-256 of every downloaded file
  python search/prepare_esci.py select    chooses 5,000 queries and 105,000 products, writes text files
  python search/prepare_esci.py pairs     similarity of 3 similar and 3 unrelated pairs of texts
  python search/prepare_esci.py embed N   vectors of the next N texts (without N: of all that are left)
Needs numpy, pyarrow, onnxruntime, and tokenizers (looked up in DATA/pylib too).
"""
import hashlib
import json
import os
import sys
import time

import numpy as np

DATA = os.environ.get("DATA", os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", "data")))
SEED = 401
QUERIES, SMALL, LARGE, ASIDE = 5_000, 10_000, 100_000, 5_000
MAX_TOKENS, DIMENSIONS, BATCH = 256, 384, 32
ESCI = "amazon-science/esci-data, commit 7916cdf6ab75a462e77f20ab40428a10923998d5"
MODEL = "sentence-transformers/all-MiniLM-L6-v2, revision 1110a243fdf4706b3f48f1d95db1a4f5529b4d41"
# Published by the sources: SHA-256 for files in Git LFS. For small files there is only the Git hash (40 digits, SHA-1).
FILES = {
    "raw/products.parquet": (1_108_857_465, "25124442d064d64b26f74082d6fa09438d679efc0c183cf28d19064a2b65a265"),
    "raw/examples.parquet": (51_286_808, "4a735b693b4a424a6fc67f5be6e4c811495c488bbf66d02a602d308b2744263a"),
    "model/model.onnx": (90_405_214, "6fd5d72fe4589f189f8ebc006442dbb529bb7ce38f8082112682524616046452"),
    "model/tokenizer.json": (466_247, "cb202bfe2e3c98645018a6d12f182a434c9d3e02"),
}


def path(name):
    return os.path.join(DATA, name)


def verify():
    ok = True
    print(f"{ESCI}\n{MODEL}")
    for name, (size, expected) in FILES.items():
        digest, git = hashlib.sha256(), hashlib.sha1(b"blob %d\0" % size)
        with open(path(name), "rb") as f:
            while block := f.read(1 << 22):
                digest.update(block)
                git.update(block)
        same = os.path.getsize(path(name)) == size and expected in (digest.hexdigest(), git.hexdigest())
        ok &= same
        print(f"{'ok       ' if same else 'DIFFERENT'} {name} {os.path.getsize(path(name)):,} bytes, SHA-256 {digest.hexdigest()}")
    sys.exit(0 if ok else 1)


def clean(text):
    """One line, single spaces. None becomes an empty text."""
    return " ".join((text or "").split())


def english(file, columns):
    import pyarrow.parquet as pq
    for batch in pq.ParquetFile(path(file)).iter_batches(batch_size=50_000, columns=columns + ["product_locale"]):
        rows = batch.to_pydict()
        for i, locale in enumerate(rows["product_locale"]):
            if locale == "us":
                yield tuple(rows[c][i] for c in columns)


def select():
    """Half of each catalogue are products that ESCI judged for the queries, half are other products, chosen at random.

    The judged ones are taken in rounds, one product for each query in a round, so every query has about the same number.
    The 10,000 products are part of the 100,000. The 5,000 set aside for changes have the same two halves.
    """
    rng = np.random.default_rng(SEED)
    products = {}
    for pid, title, brand in english("raw/products.parquet", ["product_id", "product_title", "product_brand"]):
        if clean(title):
            products[pid] = (clean(title), clean(brand))
    judged = {}
    for query, pid in english("raw/examples.parquet", ["query", "product_id"]):
        if clean(query) and pid in products:
            judged.setdefault(clean(query), []).append(pid)
    print(f"English: {len(products):,} products with a title, {len(judged):,} different queries")
    texts = sorted(judged)
    queries = [texts[i] for i in rng.choice(len(texts), QUERIES, replace=False)]
    lists = [[pids[i] for i in rng.permutation(len(pids))] for pids in (sorted(set(judged[q])) for q in queries)]

    half = (LARGE + ASIDE) // 2
    chosen, taken, round_ = [], set(), 0
    while len(chosen) < half:
        added = False
        for pids in lists:
            if round_ < len(pids):
                added = True
                if pids[round_] not in taken and len(chosen) < half:
                    taken.add(pids[round_])
                    chosen.append(pids[round_])
        if not added:
            sys.exit(f"only {len(chosen):,} judged products")
        round_ += 1
    rest = sorted(set(products) - taken)
    others = [rest[i] for i in rng.choice(len(rest), half, replace=False)]
    small, large = SMALL // 2, LARGE // 2
    order = []
    for start, end in ((0, small), (small, large), (large, half)):  # 10,000, then up to 100,000, then set aside
        part = chosen[start:end] + others[start:end]
        order += [part[i] for i in rng.permutation(len(part))]
    with open(path("products.tsv"), "w", encoding="utf-8", newline="\n") as f:
        for pid in order:
            f.write(f"{pid}\t{products[pid][1]}\t{products[pid][0]}\n")
    with open(path("queries.tsv"), "w", encoding="utf-8", newline="\n") as f:
        for q, pids in zip(queries, lists):
            # The brand that a filter of this query may use: of its first judged product that has one.
            f.write(f"{q}\t{next((products[p][1] for p in pids if products[p][1]), '')}\n")
    print(f"{len(order):,} products in {round_} rounds, {len(queries):,} queries")
    for name in ("products.tsv", "queries.tsv"):
        print(name, hashlib.sha256(open(path(name), "rb").read()).hexdigest())


class Embedder:
    """all-MiniLM-L6-v2: mean over the tokens that the attention mask marks, then length 1. Texts are cut at 256 tokens."""

    def __init__(self):
        sys.path.append(path("pylib"))
        import onnxruntime
        from tokenizers import Tokenizer, Truncation
        settings = Tokenizer.from_file(path("model/tokenizer.json"))
        settings.padding = None  # the file pads and cuts every text to 128 tokens
        settings.truncation = Truncation(max_length=MAX_TOKENS)
        self.tokenizer = settings.compile()
        self.session = onnxruntime.InferenceSession(path("model/model.onnx"), providers=["CPUExecutionProvider"])

    def tokens(self, texts):
        return [e.ids for e in self.tokenizer.encode_batch(texts)]

    def vectors(self, ids):
        length = max(map(len, ids))
        tokens = np.zeros((len(ids), length), np.int64)
        mask = np.zeros_like(tokens)
        for i, t in enumerate(ids):
            tokens[i, :len(t)] = t
            mask[i, :len(t)] = 1
        states = self.session.run(["last_hidden_state"], {"input_ids": tokens, "attention_mask": mask,
                                                          "token_type_ids": np.zeros_like(tokens)})[0]
        mean = (states * mask[:, :, None]).sum(axis=1, dtype=np.float64) / mask.sum(axis=1)[:, None]
        return (mean / np.linalg.norm(mean, axis=1)[:, None]).astype("<f4")


def pairs():
    model = Embedder()
    similar = [("stainless steel water bottle 1 liter", "insulated metal drinking flask, 32 oz"),
               ("womens running shoes", "lightweight jogging sneakers for ladies"),
               ("usb c phone charger", "fast charging power adapter type-c for smartphones")]
    unrelated = [("stainless steel water bottle 1 liter", "wool winter socks for men"),
                 ("womens running shoes", "led desk lamp with dimmer"),
                 ("usb c phone charger", "organic green tea bags")]
    result = {}
    for name, texts in (("similar", similar), ("unrelated", unrelated)):
        for a, b in texts:
            one, two = (model.vectors(model.tokens([t]))[0] for t in (a, b))
            both = model.vectors(model.tokens([a, b]))  # padded: the mask must hide the padding
            assert max(np.abs(both[0] - one).max(), np.abs(both[1] - two).max()) < 1e-5
            result.setdefault(name, []).append(float(one @ two))
            print(f"{name:<9} {one @ two:6.3f}  {a}  |  {b}")
    sys.exit(0 if min(result["similar"]) > max(result["unrelated"]) + 0.2 else "similar pairs are not clearly higher")


def embed(limit):
    """Products in the order of the file, then queries. Each block of texts is saved, so a stopped run goes on later."""
    model = Embedder()
    texts = []
    with open(path("products.tsv"), encoding="utf-8") as f:
        for line in f:
            _, brand, title = line.rstrip("\n").split("\t")
            texts.append(f"{title} {brand}".strip())
    with open(path("queries.tsv"), encoding="utf-8") as f:
        texts += [line.split("\t")[0] for line in f]
    progress = path("vectors.json")
    done = json.load(open(progress))["done"] if os.path.exists(progress) else 0
    if done == 0:
        # No header, so Java can read it directly.
        np.memmap(path("vectors.f32"), "<f4", "w+", shape=(len(texts), DIMENSIONS)).flush()
    out = np.memmap(path("vectors.f32"), "<f4", "r+", shape=(len(texts), DIMENSIONS))
    end = len(texts) if limit is None else min(len(texts), done + limit)
    start_time, first, longest, cut, total = time.perf_counter(), done, 0, 0, 0
    while done < end:
        block = range(done, min(end, done + 5_000))
        ids = model.tokens([texts[i] for i in block])
        longest, cut, total = max(longest, *map(len, ids)), cut + sum(len(t) == MAX_TOKENS for t in ids), total + sum(map(len, ids))
        by_length = sorted(range(len(ids)), key=lambda i: len(ids[i]))  # little padding
        for i in range(0, len(ids), BATCH):
            part = by_length[i:i + BATCH]
            out[[block[p] for p in part]] = model.vectors([ids[p] for p in part])
        out.flush()
        done = block[-1] + 1
        with open(progress, "w") as f:
            json.dump({"done": done, "of": len(texts)}, f)
        seconds = time.perf_counter() - start_time
        print(f"{done:,} of {len(texts):,}, {seconds:.1f} s, {1000 * seconds / (done - first):.2f} s per 1,000", flush=True)
    print(f"mean {total / max(1, done - first):.1f} tokens, longest {longest}, cut at {MAX_TOKENS} tokens: {cut}")
    if done == len(texts):
        lengths = np.linalg.norm(np.array(out), axis=1)
        assert np.abs(lengths - 1).max() < 1e-5
        print(f"all {len(texts):,} vectors have length 1; SHA-256 "
              + hashlib.sha256(open(path("vectors.f32"), "rb").read()).hexdigest())


if __name__ == "__main__":
    command = sys.argv[1] if len(sys.argv) > 1 else ""
    if command == "embed":
        embed(int(sys.argv[2]) if len(sys.argv) > 2 else None)
    elif command in ("verify", "select", "pairs"):
        globals()[command]()
    else:
        sys.exit(__doc__)

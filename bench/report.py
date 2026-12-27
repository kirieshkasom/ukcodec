# summarize benchmark

import csv
import itertools
import math
import statistics
from collections import defaultdict
from pathlib import Path

OUT = Path("results")
SPLITS = ("dev", "test", "dialogue")


def read(name):
    with (OUT / (name + ".csv")).open(newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def key(r):
    return r["codec"], r["tier_kib"]


def store(name, rows):
    rows = list(rows)
    with (OUT / (name + ".csv")).open("w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=rows[0].keys(), lineterminator="\n")
        w.writeheader()
        w.writerows(rows)


def capacity():
    groups = defaultdict(list)
    for r in read("capacity-posts"):
        groups[(r["corpus"], *key(r))].append(r)
    result = []
    for (corpus, name, tier), rows in groups.items():
        counts = sorted(int(r["single_chars"]) for r in rows)
        n = len(rows)
        assert n == 256 and counts[-1] < 1200
        assert [int(r["sample_id"]) for r in rows] == list(range(n))
        assert all(0 <= int(r["packet_bytes"]) <= 200 for r in rows)
        assert all((int(r["packet_bytes"]) == 0) == (int(r["single_chars"]) == 0) for r in rows)
        truncated = sum(r["single_chars"] == r["available_chars"] for r in rows)
        result.append(dict(
            codec=name, tier_kib=tier, single_corpus=corpus, single_n=n,
            single_mean_chars=f"{statistics.mean(counts):.4f}",
            single_median_chars=f"{statistics.median(counts):.1f}",
            single_p05_chars=counts[math.ceil(n * .05)-1],
            single_p95_chars=counts[math.ceil(n * .95)-1],
            single_min_chars=counts[0], single_max_chars=counts[-1],
            single_zero_chars=counts.count(0), single_at_probe_limit=truncated,
            single_mean_bytes=f"{statistics.mean(int(r['packet_bytes']) for r in rows):.4f}"))
    assert len(groups) == 60
    store("capacity", result)
    return result


def median(block, name):
    return statistics.median(float(r[name]) for r in block)


def speed():
    # per-call allocation already includes the scratch buffer
    table = []
    for name, group in itertools.groupby(read("speed-rounds"), lambda r: r["variant"]):
        block = list(group)
        assert len(block) == 7 and all(r["dev_bytes"] == "890566" for r in block)
        first = block[0]
        common = ("variant", "cache_kib", "dev_messages", "dev_bytes", "retained_B",
                  "scratch_B", "max_encode_alloc_B", "max_decode_alloc_B")
        current = {k: first[k] for k in common}
        assert all(all(r[k] == first[k] for k in common) for r in block)
        retained = int(first["retained_B"])
        current["retained_plus_largest_call_B"] = retained + max(
            int(first["max_encode_alloc_B"]), int(first["max_decode_alloc_B"]))
        current["load_median_alloc_B"] = int(median(block, "load_alloc_B"))
        current["load_max_alloc_B"] = max(int(r["load_alloc_B"]) for r in block)
        current["load_ms"] = f"{median(block, 'load_ns') / 1e6:.3f}"
        for k in ("alloc_encode_B", "alloc_decode_B", "encode_ns", "decode_ns"):
            current[k] = f"{median(block, k):.2f}"
        ref = table[0] if table else current
        current["retained_reduction_pct"] = f"{100 * (1 - retained / int(ref['retained_B'])):.4f}"
        for op in ("encode", "decode"):
            ns = float(current[op + "_ns"])
            baseline = float(ref[op + "_ns"])
            current[op + "_factor"] = f"{ns / baseline:.4f}"
            current[op + "_extra_us"] = f"{(ns - baseline) / 1000:.4f}"
        table.append(current)
    assert [r["variant"] for r in table] == ["dense", "compact", "cache-240", "cache-400"]
    compact = table[1]
    assert compact["retained_plus_largest_call_B"] < 512 * 1024
    store("speed", table)


def resources(split):
    rows = {key(r): r for r in read(split + "-resources")}
    times = defaultdict(list)
    for row in read(split + "-times"):
        times[key(row)].append(row)

    assert len(rows) == 30 and rows.keys() == times.keys()
    for codec, cost in rows.items():
        rounds = times[codec]
        assert len(rounds) == int(cost["rounds"]) == (7 if split == "dev" else 1)
        assert int(cost["warmup_messages"]) >= 40000
        assert int(cost["total_retained_B"]) == int(cost["java_retained_B"]) + int(cost["native_retained_B"])
        for field in ("encode_ns", "decode_ns"):
            assert float(cost[field]) == median(rounds, field) > 0
    return rows


def collect(probes):
    probe = {(r["single_corpus"], *key(r)): r for r in probes}
    fields = [k for k in probes[0] if k.startswith("single_")]
    # compare all splits using the same seven-round dev timings
    dev = resources("dev")
    rows = []
    for split in SPLITS:
        batches = dev if split == "dev" else resources(split)
        groups = {key(r): r for r in read(split) if r["slice"] == "all"}
        assert dev.keys() == groups.keys() == batches.keys()
        for k, cost in dev.items():
            r = groups[k].copy()
            r["mean_chars_of_fitting_short_messages"] = f"{int(r['fit_chars']) / int(r['fit']):.4f}"
            r["packable_pct_all"] = f"{100 * int(r['packable']) / int(r['eligible']):.5f}"
            src = "social-long" if split == "test" else "dialogue-long"
            stats = probe[(src, *k)] if split != "dev" else {}
            for f in fields:
                r[f] = stats.get(f, "")
            saved = ""
            if k[0].startswith("zstd-min-"):
                std = groups[(k[0].replace("-min-", "-"), k[1])]
                saved = f"{(int(std['bytes']) - int(r['bytes'])) / int(r['encoded']):.5f}"
            r["mean_bytes_saved_vs_standard_frame"] = saved
            r["timing_split"] = "dev"
            r.update({col: v for col, v in cost.items() if col not in ("split", "codec", "tier_kib", "file_bytes")})
            batch = batches[k]
            assert batch["measured_messages"] == r["encoded"]
            for name in ("measured_messages", "rounds", "total_retained_B", "alloc_encode_B",
                         "alloc_decode_B", "encode_ns", "decode_ns"):
                r["split_" + name] = batch[name]
            # Unishox uses stack buffers
            # Zstd retains its buffers between calls
            r["jni_temp_encode_buffers_limit_B"] = 4128 if k[0] == "Unishox2" else 0
            r["jni_temp_decode_buffers_limit_B"] = 4864 + int(r["max_bytes"]) if k[0] == "Unishox2" else 0
            rows.append(r)
    store("all", rows)


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Disable Python optimization to run the benchmark checks")
    collect(capacity())
    speed()

"""fit models and choose the smallest dev output at each storage budget"""

import csv
import os
import shutil
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from typing import NamedTuple

TIERS = ("8", "16", "32", "64", "128")
DENSE = "build/dense.jar:build/bench"
COMPACT = "ukcodec.jar:build/bench"


class Trial(NamedTuple):
    name: str
    tiers: str
    parent: str
    options: str
    params: str
    rationale: str


def trials(name):
    with open(f"bench/config/{name}.tsv") as stream:
        return [Trial(**row) for row in csv.DictReader(stream, delimiter="\t")]


def count(key):
    source = key.removesuffix("Deep").removesuffix("End")
    threshold = {"train": 60, "short": 18}.get(source, 20)
    depth = 15 if key.endswith("Deep") else 9
    eos = str("End" in key).lower()
    subprocess.run([
        "java", "-Xmx4g", "-cp", COMPACT, f"-Ddepth={depth}", f"-Deos={eos}",
        "Count", source, str(threshold),
    ], check=True)


def measure(trial, model):
    paths = [f"work/{model}-{tier}.uk" for tier in trial.tiers.split(",")]
    output = subprocess.check_output([
        "java", "-cp", DENSE, *trial.options.split(), "Dev", *paths,
    ], text=True)
    rows = list(csv.reader(output.splitlines()))
    print(trial.name, *(row[5] for row in rows), flush=True)
    return rows


def fit(trial):
    with open(f"work/{trial.name}.log", "w") as log:
        subprocess.run([
            "java", "-Xmx3200m", "-cp", DENSE, *trial.options.split(),
            f"-Dsizes={trial.tiers}", "Train", f"work/{trial.name}", *trial.params.split(),
        ], stdout=log, check=True)
    return measure(trial, trial.name)


def variants(grid):
    # these trials change the coder while reusing the fitted model
    for trial in grid:
        if "-DbyteRange=true" in trial.options:
            yield trial._replace(
                name="hi_" + trial.name, parent=trial.name,
                options=trial.options + " -DfullPrecision=true",
                rationale="Use full 16-bit cumulative cuts with identical model bytes",
            ), trial.name

    base = next(t for t in grid if t.name == "balanced")
    options = base.options + " -DbyteRange=true"
    yield base._replace(
        name="byteRound", parent=base.name, options=options + " -DroundOnly=true",
        rationale="Normalize whole bytes to reduce loop and division overhead",
    ), base.name
    yield base._replace(
        name="byteCarry", parent="byteRound", options=options,
        rationale="Prefer a carry across the byte boundary and omit trailing zeros",
    ), base.name


def select(scores):
    sizes = {}
    winners = {}
    for trial, rows in scores.items():
        for tier, row in zip(trial.tiers.split(","), rows, strict=True):
            if int(row[1]) > int(tier) * 1024:
                raise ValueError(f"{trial.name} exceeds {tier} KiB")
            size = int(row[4])
            sizes[trial.name, tier] = size
            if "-DfullPrecision=true" in trial.options:
                candidate = (size, trial._replace(tiers=tier), row[0])
                if tier not in winners or candidate < winners[tier]:
                    winners[tier] = candidate

    selected = [winners[tier][1] for tier in TIERS]
    if selected != trials("selected"):
        raise ValueError(f"Unexpected dev winners: {[t.name for t in selected]}")
    for tier, (size, trial, path) in winners.items():
        print(f"{tier} KiB: {trial.name}, {size} bytes")
        shutil.copyfile(path, f"models/uk-{tier}.uk")

    write_scores(scores, sizes)


def write_scores(scores, sizes):
    with open("results/tuning.csv", "w", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["trial", "tier_kib", "reference", "model_bytes", "posts", "chars",
                         "bytes", "bpc", "fit", "delta_bytes", "delta_bpc", "options",
                         "parameters", "rationale"])
        for trial, rows in scores.items():
            for tier, row in zip(trial.tiers.split(","), rows, strict=True):
                previous = sizes.get((trial.parent, tier))
                delta = int(row[4]) - previous if previous else ""
                bpc = round(delta * 8 / int(row[3]), 7) if previous else ""
                writer.writerow([trial.name, tier, trial.parent if previous else "", *row[1:],
                                 delta, bpc, trial.options, trial.params, trial.rationale])


def train(tune):
    grid = trials("trials" if tune else "selected")
    sources = {item.split(":")[0] for trial in grid for item in trial.params.split()[5:]}
    jobs = int(os.getenv("JOBS", "3"))
    with ThreadPoolExecutor(min(2, jobs)) as pool:
        list(pool.map(count, sorted(sources)))
    with ThreadPoolExecutor(jobs) as pool:
        scores = dict(zip(grid, pool.map(fit, grid), strict=True))
    if tune:
        for trial, model in variants(grid):
            scores[trial] = measure(trial, model)
    select(scores)

    subprocess.run(["java", "-cp", COMPACT, "Huffman"], check=True)
    with open("results/zstd-dev.csv", "w") as output:
        subprocess.run([
            "java", "--enable-native-access=ALL-UNNAMED", "-Djava.library.path=build",
            "-cp", COMPACT, "Zstd", *TIERS,
        ], stdout=output, check=True)


if __name__ == "__main__":
    train(sys.argv[1] == "tune")

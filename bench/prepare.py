"""split UberText posts and sample dialogue from the unused fiction windows"""

import hashlib
import heapq
import json
import re
import unicodedata
from collections import Counter
from contextlib import ExitStack
from pathlib import Path

WORK = Path("work")
AUXILIARY = ("court", "fiction", "news", "wikipedia")
WINDOWS = 128
WINDOW = 768 * 1024
MARGIN = 64 * 1024
URL = re.compile(r"(?:https?://|www\.)\S+", re.I)
UKRAINIAN = re.compile("[а-щьюяєіїґА-ЩЬЮЯЄІЇҐ]")
RUSSIAN = re.compile("[ыэъёЫЭЪЁ].*[ыэъёЫЭЪЁ]")
NOISE = re.compile(r"(.)\1{14}|<[^>]{1,60}>")
INVISIBLE = str.maketrans("", "", "\u200b\ufeff\u00ad")
DASH = re.compile(r"^[—–-]\s+")
TERMINAL = re.compile(r"""[.!?…][»”"'’)]*$""")


def source(name):
    return Path(f"datasets/ubertext.{name}.filter_rus_gcld+short.text_only.txt")


def identity(body):
    folded = unicodedata.normalize("NFC", body.casefold())
    key = re.sub(r"[\W_]+", "", folded)
    return hashlib.blake2b(key.encode(), digest_size=16).digest()


def clean(raw):
    text = " ".join(raw.decode().translate(INVISIBLE).split())
    if not 20 <= len(text) <= 12000 or "\ufffd" in text:
        return None
    body = URL.sub("", text)
    count = len(UKRAINIAN.findall(body))
    if count < 12 or count < 0.42 * len(body) or RUSSIAN.search(body):
        return None
    if len(set(body)) < 9 or NOISE.search(body):
        return None
    return text, identity(body)


def posts(stream):
    # shorter runs of blank lines occur inside posts.
    lines = []
    blanks = 0
    for line in stream:
        if line == b"\n":
            blanks += 1
            continue
        if blanks >= 3 and lines:
            yield b"".join(lines)
            lines = []
        lines.append(line)
        blanks = 0
    if lines:
        yield b"".join(lines)


def split_for(key):
    bucket = int.from_bytes(key[:4], "big") % 10
    return ("test", "dev")[bucket] if bucket < 2 else "train"


def split_social():
    seen = set()
    counts = Counter()
    long_posts = []
    with source("social").open("rb") as stream, ExitStack() as stack:
        files = {
            name: stack.enter_context((WORK / f"{name}.txt").open("w"))
            for name in ("train", "short", "dev", "test")
        }
        for raw in posts(stream):
            counts["raw"] += 1
            record = clean(raw)
            if not record:
                counts["filtered"] += 1
                continue
            text, key = record
            if key in seen:
                counts["duplicate"] += 1
                continue
            seen.add(key)
            split = split_for(key)
            counts[split + "_posts"] += 1
            if split == "test" and len(text) >= 1200:
                long_posts.append((key, text))
            if len(text) <= 200:
                counts[split + "_short"] += 1
                if split == "train":
                    print(text, file=files["short"])
            elif split != "train":
                continue
            print(text, file=files[split])
            counts[split + "_chars"] += len(text)
    return counts, seen, long_posts


def paragraphs(name):
    path = source(name)
    stride = path.stat().st_size // WINDOWS
    with path.open("rb") as stream:
        for i in range(WINDOWS):
            stream.seek(i * stride)
            stream.readline()
            lines = stream.read(WINDOW).split(b"\n")[:-1]
            if name in ("court", "wikipedia"):
                yield from lines
                continue
            # skip the first paragraph, which may start outside the window
            first = True
            paragraph = []
            for line in lines:
                paragraph.append(line)
                if len(line.decode().rstrip()) < 60 or line.rstrip().endswith((b".", b"!", b"?")):
                    if not first:
                        yield b" ".join(paragraph)
                    first = False
                    paragraph = []


def sample_training(name, social):
    counts = Counter()
    local = set()
    with (WORK / f"{name}.txt").open("w") as output:
        for raw in paragraphs(name):
            counts["raw"] += 1
            record = clean(raw)
            if not record:
                continue
            text, key = record
            if key in social or key in local:
                continue
            local.add(key)
            print(text, file=output)
            counts["kept"] += 1
            counts["chars"] += len(text)
    return counts, local


def wraps(previous, text, starts_turn):
    if not previous or not text:
        return False
    if starts_turn and previous.endswith((".", "!", "?", "…", "»", ":", "”")):
        return False
    # fiction is wrapped at column 78, sometimes mid-word
    return previous.endswith("-") or len(previous) + 1 + len(text.split(None, 1)[0]) > 78


def turns():
    path = source("fiction")
    stride = path.stat().st_size // WINDOWS
    with path.open("rb") as stream:
        for i in range(WINDOWS):
            stream.seek(i * stride + WINDOW + MARGIN)
            gap = stream.read(stride - WINDOW - 2 * MARGIN)
            previous = turn = None
            for line in gap.split(b"\n")[1:-1]:
                text = line.decode().strip()
                marker = DASH.match(text)
                if wraps(previous, text, marker):
                    if turn:
                        turn += ("" if previous.endswith("-") else " ") + text
                else:
                    if turn and TERMINAL.search(turn):
                        yield turn
                    turn = text if marker and previous is not None else None
                previous = text


def dialogue(seen):
    short, long = [], []
    for text in turns():
        if 200 < len(text) < 1200:
            continue
        # lowercase text after a dash is often a narrator's aside
        initial = text[2:].lstrip(' «“„"….-')
        if not initial or not initial[0].isupper():
            continue
        record = clean(text.encode())
        if not record:
            continue
        text, key = record
        if key in seen:
            continue
        seen.add(key)
        if len(text) <= 200:
            short.append((key, text))
        elif len(text) >= 1200:
            prefix = clean(text[:1200].encode())
            if prefix and (prefix[1] == key or prefix[1] not in seen):
                seen.add(prefix[1])
                long.append((key, text))
    return short, long


def sample(name, candidates, count, limit=None):
    def priority(record):
        return hashlib.sha256(b"follow1" + record[0]).digest()

    if len(candidates) < count:
        raise ValueError(f"{name} needs {count} records, found {len(candidates)}")
    chosen = heapq.nsmallest(count, candidates, key=priority)
    lines = [text[:limit] for _, text in chosen]
    path = WORK / f"{name}.txt"
    path.write_text("".join(line + "\n" for line in lines))
    return dict(eligible=len(candidates), sample=count, chars=sum(map(len, lines)),
                sha256=hashlib.sha256(path.read_bytes()).hexdigest())


def prepare():
    WORK.mkdir(exist_ok=True)
    stats = {}
    stats["social"], social, long_posts = split_social()
    print("social", stats["social"], flush=True)
    auxiliary = set()
    for name in AUXILIARY:
        stats[name], keys = sample_training(name, social)
        auxiliary.update(keys)
        print(name, stats[name], flush=True)
    Path("results/corpus.json").write_text(json.dumps(stats, indent=2) + "\n")

    social.update(auxiliary)
    short, long = dialogue(social)
    samples = {
        "dialogue": sample("dialogue", short, 23745),
        "social-long": sample("social-long", long_posts, 256, 1200),
        "dialogue-long": sample("dialogue-long", long, 256, 1200),
    }
    Path("results/additional-data.json").write_text(json.dumps(samples, indent=2) + "\n")


def lines(name):
    with open("work/" + name + ".txt", encoding="utf8") as f:
        for line in f:
            yield line.rstrip("\n")


def validate():
    active = set()
    info = {}
    for name in ["train", "dev", "test", "dialogue", "social-long", "dialogue-long"]:
        hist = Counter()
        # the short training file must be exactly the stable filter of train
        if name == "train":
            expected = iter(lines("short"))
        for s in lines(name):
            n = len(s)
            hist[n] += 1
            k = identity(URL.sub("", s))
            if k in active:
                raise AssertionError("duplicate identity in " + name)
            active.add(k)
            if name in ("train", "dev", "test"):
                assert split_for(k) == name
            if name == "train":
                assert 20 <= n <= 12000
                if n <= 200:
                    assert s == next(expected)
            elif name.endswith("-long"):
                assert n == 1200
            else:
                assert 20 <= n <= 200
            if name.startswith("dialogue"):
                assert DASH.match(s)
                if name == "dialogue":
                    assert TERMINAL.search(s)
        if name == "train":
            assert next(expected, None) is None
        info[name] = dict(records=hist.total(), chars=sum(n * count for n, count in hist.items()),
                          min_chars=min(hist), max_chars=max(hist), at_200_chars=hist[200])
        print(name, info[name], flush=True)
    # check against the exact auxiliary input paragraphs as well
    # for the long probes also check the clipped prefix
    probes = {identity(URL.sub("", s)) for name in ("dialogue", "social-long", "dialogue-long")
              for s in lines(name)}
    for name in AUXILIARY:
        if any(identity(URL.sub("", s)) in probes for s in lines(name)):
            raise AssertionError("auxiliary overlap with " + name)
    Path("results/data-check.json").write_text(json.dumps(info, indent=2) + "\n")
    print("Unique canonical identities across all six files. No probe overlaps with auxiliary records.")


if __name__ == "__main__":
    prepare()
    validate()

#!/usr/bin/env bash
set -euo pipefail

usage() {
    echo "Usage: $0 NEW_DIRECTORY [--train|--tune] [--no-evaluation]" >&2
    exit 2
}

[[ $# -gt 0 && $1 != -* ]] || usage
dest=$1
shift
mode=pretrained
evaluate=true
for option in "$@"; do
    case "$option" in
        --train|--tune)
            [[ $mode == pretrained ]] || usage
            mode=${option#--} ;;
        --no-evaluation) evaluate=false ;;
        *) usage ;;
    esac
done

root=$(cd "$(dirname "$0")" && pwd)
export LC_ALL=C.UTF-8
if [[ -n ${JAVA_HOME:-} ]]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi
if [[ ! -d $root/datasets ]]; then
    echo "Add the five files listed in bench/config/inputs.sha256 under datasets/." >&2
    exit 1
fi

mkdir -- "$dest"
cd -- "$dest"
ln -s "$root"/{Makefile,src,bench,vendor,datasets} .
mkdir results
make benchmark
{
    java -version
    uname -srm
    grep -m1 'model name' /proc/cpuinfo
    gcc -dumpfullversion
    g++ -dumpfullversion
    python3 --version
    pkg-config --modversion libzstd
} > results/environment.txt 2>&1

sha256sum -c bench/config/inputs.sha256
python3 bench/prepare.py
sha256sum -c bench/config/splits.sha256
if [[ $mode == pretrained ]]; then
    cp -r "$root/models" .
    cp bench/config/zstd-dev.csv results/
else
    mkdir models
    python3 bench/train.py "$mode"
    cmp bench/config/zstd-dev.csv results/zstd-dev.csv
fi
sha256sum -c bench/config/models.sha256
make test
compact=ukcodec.jar:build/bench
dense=build/dense.jar:build/bench
java -cp "$compact" Compatibility > results/compatibility.csv
if ! $evaluate; then
    grep -E 'compatibility.csv|data-check.json|additional-data.json' bench/config/expected.sha256 | sha256sum -c -
    exit 0
fi

native=(--enable-native-access=ALL-UNNAMED -Djava.library.path=build)
timing=("${native[@]}" --add-opens=java.base/java.lang=ALL-UNNAMED -javaagent:build/measure.jar
        -XX:ActiveProcessorCount=4 -Xms1g -Xmx1g -XX:+UseSerialGC)
for cache in -1 0 240 400; do
    runtime=$compact
    if (( cache < 0 )); then runtime=$dense; fi
    java "${timing[@]}" -cp "$runtime" Speed "$cache"
done | awk 'NR == 1 || !/^variant,/' > results/speed-rounds.csv

for split in dev test dialogue; do
    java "${timing[@]}" -cp "$compact" Bench "$split"
done
java "${native[@]}" -Xmx1400m -Djobs="${CAPACITY_JOBS:-8}" -cp "$dense" Capacity
java -cp "$compact" Capacity check
python3 bench/report.py
sha256sum -c bench/config/expected.sha256

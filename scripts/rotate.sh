#!/usr/bin/env bash
# Run two additional JVMs sequentially alongside a previously collected paired arm.
set -euo pipefail
if (( $# < 2 || $# > 3 )) || [[ $# == 3 && $3 != --offline ]];then
    echo 'Usage: bash scripts/rotate.sh NEW_RUN_DIRECTORY MEASUREMENT_DIRECTORY [--offline]' >&2
    exit 2
fi
root=$(cd "$(dirname "$0")/.." && pwd)
out=$(realpath -m "$1")
archive=$(realpath "$2")
cd "$root"
python3 -B scripts/paired.py "$archive/paired" --check
mkdir "$out"
for r in 1 2; do
    echo "Starting independent rotation $r"
    python3 -B scripts/paired.py "$out/r$r" --rotation "$r" "${@:3}"
    python3 -B scripts/paired.py "$out/r$r" --rotation "$r" --create "$archive/r$r"
    python3 -B scripts/paired.py "$archive/r$r" --rotation "$r" --check
done

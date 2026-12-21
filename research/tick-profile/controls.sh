#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir "$1"
out=$(realpath "$1")
for pass in forward reverse;do
  reverse=false
  versions=(vanilla forge 1.2.0 1.3.0)
  if [[ $pass == reverse ]];then reverse=true; versions=(1.3.0 1.2.0 forge vanilla); fi
  for v in "${versions[@]}"; do
    echo "$pass $v"
    if [[ $v == vanilla ]];then
      bash vanilla.sh "$out/$pass-$v" plain "$reverse"
    else
      bash forge.sh "$out/$pass-$v" "$v" "$reverse"
    fi
  done
done

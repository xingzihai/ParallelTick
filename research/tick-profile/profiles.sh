#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir "$1"
out=$(realpath "$1")
javac --release 17 -cp "$ASM" -d "$out" Probe.java Meter.java Samples.java
for pass in forward reverse;do
    rev=false
    modes=(timing audit sample)
    if [[ $pass == reverse ]];then rev=true; modes=(sample audit timing); fi
    for mode in "${modes[@]}";do
        dir="$out/$pass-$mode"
        echo "$pass $mode"
        bash vanilla.sh "$dir" "$mode" "$rev"
        if [[ $mode == sample ]];then
            java -cp "$out:$ASM" profile.Samples "$dir/samples.jfr" "$dir/samples.csv"
        else
            test -s "$dir/profile.csv"
        fi
    done
done

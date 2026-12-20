#!/bin/sh
# Only JDK 17+ and standard POSIX utilities. Paths are relative to the caller.
set -eu
if [ "$#" -lt 2 ] || [ "$#" -gt 3 ]; then
    echo "Usage: sh bench/run.sh PREVIOUS.jar REPORT_DIR [CURRENT.jar]" >&2
    exit 2
fi
if [ ! -f "$1" ]; then echo "Missing previous JAR: $1" >&2; exit 2; fi
base=$(CDPATH='' cd "$(dirname "$0")" && pwd)
mkdir -p "$2"
work=$(mktemp -d "$2/.classes.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
if [ -n "${JAVA_HOME:-}" ]; then PATH="$JAVA_HOME/bin:$PATH"; export PATH; fi
if [ "$#" -eq 3 ]; then
    current=$3
    if [ ! -f "$current" ]; then echo "Missing current JAR: $current" >&2; exit 2; fi
else
    current="$work/current"
    # Keep source file arguments relative so a checkout path can contain spaces.
    mkdir -p "$current"
    target=$(CDPATH='' cd "$current" && pwd)
    (cd "$base/../core" && find src/main/java -name '*.java' -print > "$target/sources.txt" &&
        javac --release 17 -encoding UTF-8 -proc:none -d "$target" @"$target/sources.txt")
fi
javac --release 17 -encoding UTF-8 -proc:none -d "$work/runner" "$base/KernelBench.java"
java -Xbatch -Xms512m -Xmx512m -XX:+UseG1GC -cp "$work/runner" KernelBench "$1" "$current" "$2"

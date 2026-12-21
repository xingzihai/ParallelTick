#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")/.."
out=$(mktemp -d "${TMPDIR:-/tmp}/pt-budget.XXXXXXXX")
trap 'rm -rf "$out"' EXIT
javac --release 17 -Xlint:all -Werror -encoding UTF-8 -d "$out" \
  core/src/main/java/dev/paralleltick/core/live/WorkBudget.java bench/BudgetMatrix.java
java -cp "$out" BudgetMatrix

#!/bin/bash
# notes.sh 0.7.0: what the changelogs say about this version, in both languages
cd "$(dirname "$0")/.." || exit 1
part() { awk -v v="## $1" '$0 == v { on = 1; next } /^## / { on = 0 } on' "$2"; }
part "$1" CHANGELOG.md
echo "## По-русски"
part "$1" CHANGELOG.ru.md

#!/bin/bash
# Fills a folder with the small tree that tests/smb.rs expects to find on the share.
# Usage: make_share.sh <folder> [mac]. Serve it with "read only = yes": the core never writes.
set -euo pipefail
[ $# -ge 1 ] || { echo "usage: $0 <folder> [mac]" >&2; exit 2; }
mac=${2:-}; mkdir -p "$1"; cd "$1"

island="Trips/2024 Island"
mkdir -p "$island" "Trips/Дача Ёлки" Many
printf 'picture one' > "$island/IMG_1.jpg"
printf 'picture two' > "$island/IMG_2.jpg"
: > "$island/empty.jpg"
# 12 MiB and 123 bytes; the period of 17 makes every block of a megabyte different
{ yes 0123456789abcdef || true; } | head -c 12583035 > "$island/video.mp4"
printf 'snow' > "Trips/Дача Ёлки/$(printf 'e\xcc\x81te\xcc\x81').jpg"    # été the way a Mac spells it, in pieces
# "Lake 23/25 " with "why?.jpg", the way a Mac writes the characters that SMB forbids
lake="Trips/$(printf 'Lake 23\xef\x80\xa225\xef\x80\xa8')"
why="$(printf 'why\xef\x80\xa5').jpg"
# a Mac keeps them on its own disk as they are and translates them when it is the server
[ -z "$mac" ] || { lake='Trips/Lake 23:25 '; why='why?.jpg'; }
mkdir -p "$lake"; printf 'water' > "$lake/$why"
i=1; while [ $i -le 1500 ]; do printf 'x' > "$(printf 'Many/%04d a name long enough to need several answers.jpg' $i)"; i=$((i + 1)); done
TZ=UTC0 touch -t 202403151200.00 "$island/IMG_1.jpg"

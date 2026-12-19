#!/bin/sh
# Makes the bundled terminal fonts: static Regular (400) and Bold (700) instances of
# Noto Sans Mono, from the variable font in the Google Fonts repository.
# Needs uv (https://docs.astral.sh/uv/).
set -eu

out="$(dirname "$0")/../app/src/main/assets/fonts"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

base="https://github.com/google/fonts/raw/main/ofl/notosansmono"
curl -sfL -o "$work/NotoSansMono.ttf" "$base/NotoSansMono%5Bwdth%2Cwght%5D.ttf"
curl -sfL -o "$out/NotoSansMono-OFL.txt" "$base/OFL.txt"

for spec in Regular:400 Bold:700; do
    name="${spec%%:*}"
    weight="${spec##*:}"
    uv run -q --with fonttools fonttools varLib.instancer \
        "$work/NotoSansMono.ttf" wdth=100 wght="$weight" --update-name-table \
        -o "$out/NotoSansMono-$name.ttf"
done

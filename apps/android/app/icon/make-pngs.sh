#!/usr/bin/env bash
# Renders the legacy launcher PNGs (res/mipmap-*dpi) from icon/ic_launcher.svg with ImageMagick.
# Android 8+ uses the adaptive icon in res/mipmap-anydpi-v26 instead; keep both drawings in step.
set -euo pipefail
cd "$(dirname "$0")/.."
for pair in mdpi:48 hdpi:72 xhdpi:96 xxhdpi:144 xxxhdpi:192; do
  dpi=${pair%%:*} px=${pair##*:}
  out=src/main/res/mipmap-$dpi
  mkdir -p "$out"
  convert -background none -density 288 icon/ic_launcher.svg -resize "${px}x${px}" -strip "PNG32:$out/ic_launcher.png"
  # Round variant: the same square, cut to a circle.
  convert "$out/ic_launcher.png" \
    \( -size "${px}x${px}" xc:none -fill white -draw "circle $((px / 2)),$((px / 2)) $((px / 2)),0" \) \
    -compose DstIn -composite -strip "PNG32:$out/ic_launcher_round.png"
done

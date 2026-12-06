#!/usr/bin/env bash
# Downloads a small, public, anonymized subset of LIDC-IDRI (The Cancer Imaging Archive) into ./testdata.
# No account or TCIA download tool needed: uses the public NBIA REST API.
#   LIDC-IDRI-0001: CT (133 instances) + DX (2 instances)
#   LIDC-IDRI-0002: DX (1 instance)
set -euo pipefail
cd "$(dirname "$0")/.."
API="https://services.cancerimagingarchive.net/nbia-api/services/v1"
OUT="testdata"

SERIES=(
  "LIDC-IDRI-0001 1.3.6.1.4.1.14519.5.2.1.6279.6001.141365756818074696859567662357"
  "LIDC-IDRI-0001 1.3.6.1.4.1.14519.5.2.1.6279.6001.179049373636438705059720603192"
  "LIDC-IDRI-0002 1.3.6.1.4.1.14519.5.2.1.6279.6001.493562949900213760403901722902"
)

for entry in "${SERIES[@]}"; do
  read -r patient uid <<<"$entry"
  dir="$OUT/$patient/$uid"
  if [ -d "$dir" ]; then echo "skip   $patient $uid (already downloaded)"; continue; fi
  mkdir -p "$OUT/$patient"
  tmp="$(mktemp -d)"
  curl -sSf "$API/getImage?SeriesInstanceUID=$uid" -o "$tmp/series.zip"
  unzip -q "$tmp/series.zip" -d "$tmp/files"
  mv "$tmp/files" "$dir" && rm -rf "$tmp"   # move only after a complete download
  echo "done   $patient $uid ($(ls "$dir" | wc -l) files)"
done

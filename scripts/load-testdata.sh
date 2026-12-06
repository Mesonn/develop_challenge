#!/usr/bin/env bash
# Uploads all DICOM files from ./testdata into the Orthanc test PACS (REST API, no DICOM involved).
set -euo pipefail
cd "$(dirname "$0")/.."
ORTHANC_URL="${ORTHANC_URL:-http://localhost:8042}"

count=0
while IFS= read -r -d '' f; do
  curl -sSf -X POST "$ORTHANC_URL/instances" --data-binary @"$f" -o /dev/null
  count=$((count + 1))
done < <(find testdata -name '*.dcm' -print0)

echo "uploaded $count instances to $ORTHANC_URL"
curl -s "$ORTHANC_URL/statistics"; echo

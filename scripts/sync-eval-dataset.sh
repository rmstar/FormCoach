#!/usr/bin/env bash
# Saved-set regression eval: download the real-recording dataset (kept out of git, OSS-2) from the
# owner's private Google Cloud Storage bucket into the git-ignored folder eval/dataset/.
#
# The bucket is NOT named in this repository (OSS-1). Put it in local.properties (git-ignored):
#   formcoach.evalDatasetBucket=gs://<your-bucket>
#
# Usage: scripts/sync-eval-dataset.sh [--with-videos]
#   default        landmark streams only (all the rep-count eval needs)
#   --with-videos  also the trimmed videos and stored AI reports (needed to compare Gemini models)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROPS="${ROOT}/local.properties"
VERSION="$(sed -n 's/.*"datasetVersion"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "${ROOT}/eval/ground_truth.json" | head -n 1)"

BUCKET=""
if [[ -f "${PROPS}" ]]; then
  BUCKET="$(sed -n 's/^formcoach\.evalDatasetBucket=//p' "${PROPS}" | head -n 1)"
fi
if [[ -z "${BUCKET}" ]]; then
  echo "ERROR: set formcoach.evalDatasetBucket=gs://<your-bucket> in local.properties (see eval/README.md)." >&2
  exit 2
fi
if [[ -z "${VERSION}" ]]; then
  echo "ERROR: could not read datasetVersion from eval/ground_truth.json." >&2
  exit 2
fi

SRC="${BUCKET%/}/formcoach-eval/${VERSION}"
DST="${ROOT}/eval/dataset/${VERSION}"
mkdir -p "${DST}/landmarks"
gcloud storage cp "${SRC}/manifest.jsonl" "${DST}/manifest.jsonl"
gcloud storage rsync -r "${SRC}/landmarks" "${DST}/landmarks"
# Stored AI reviews are small and are scored by the runner (FB-9).
mkdir -p "${DST}/reports"
gcloud storage rsync -r "${SRC}/reports" "${DST}/reports"
if [[ "${1:-}" == "--with-videos" ]]; then
  mkdir -p "${DST}/videos"
  gcloud storage rsync -r "${SRC}/videos" "${DST}/videos"
fi
echo "Dataset ${VERSION} synced to ${DST}"

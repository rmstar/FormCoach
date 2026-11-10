#!/usr/bin/env bash
# OSS-2: Reject accidental commits of real lifter video, image, or audio files.
set -euo pipefail

FORBIDDEN_EXT_REGEX='\.(mp4|mov|mkv|avi|webm|jpg|jpeg|png|wav|m4a|aac)$'

STAGED_MEDIA=$(git diff --cached --name-only --diff-filter=ACM | grep -Ei "${FORBIDDEN_EXT_REGEX}" | grep -Ev '/res/(drawable|mipmap)' || true)

if [[ -n "${STAGED_MEDIA}" ]]; then
  echo "ERROR (OSS-2): Real media files must NEVER be committed to git:"
  echo "${STAGED_MEDIA}"
  echo "Use SyntheticLiftGenerator (DEV-9) or anonymized *.landmarks.json fixtures (DEV-6) instead."
  exit 1
fi

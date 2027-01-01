#!/usr/bin/env bash
# Regenerates openkey-core/src/test/resources/engine-baseline/*.tsv. Review the diff: each changed line is a typing result that changed.
set -euo pipefail
cd "$(dirname "$0")/.."
OPENKEY_UPDATE_BASELINE=1 ./gradlew \
  :openkey-core:test --tests '*EngineBaselineTest' --rerun \
  :openkey-core:replayTest --tests '*EngineBaselineTest' --rerun \
  --no-daemon
git --no-pager diff --stat -- openkey-core/src/test/resources/engine-baseline

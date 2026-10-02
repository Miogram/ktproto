#!/usr/bin/env bash
# runs every check of the library with one command
#   scripts/check-all.sh                 everything, integration tests if credentials are set
#   scripts/check-all.sh --no-integration skip the telegram test servers
set -euo pipefail
cd "$(dirname "$0")/.."

integration=1
[[ "${1:-}" == "--no-integration" ]] && integration=0

./gradlew -p build-logic test
./gradlew build :koverXmlReport :koverHtmlReport :koverVerify \
  :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug
scripts/tree-shaking-report.py > /dev/null && echo "tree shaking: ok (build/reports/tree-shaking.md)"
if [[ $integration == 1 ]]; then
  ./gradlew :integration-tests:integrationTest
fi
scripts/coverage-summary.py
scripts/test-summary.py

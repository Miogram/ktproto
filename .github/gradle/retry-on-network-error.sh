#!/usr/bin/env bash
# runs "$@" and, when it fails while fetching dependencies (rate limits, timeouts, resets) and not because of a test,
# runs it once more after a minute. the output goes to the log as it comes
set -uo pipefail
log=$(mktemp)
"$@" 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
if [ "$status" -ne 0 ] \
  && grep -Eq "Received status code (429|5[0-9][0-9])|Could not (GET|HEAD|resolve|download)|Read timed out|Connect timed out|Connection reset|Remote host terminated the handshake|Unable to tunnel" "$log" \
  && ! grep -Eq "There were failing tests|tests completed, [0-9]+ failed" "$log"; then
  echo "::warning::a dependency download failed (see above); trying once more in 60 s"
  sleep 60
  "$@"
  status=$?
fi
rm -f "$log"
exit "$status"

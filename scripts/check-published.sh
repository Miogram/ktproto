#!/usr/bin/env bash
# publishes every ktproto module to maven local and runs a separate build that uses only those artifacts
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew publishToMavenLocal
./gradlew -p samples/maven-consumer run

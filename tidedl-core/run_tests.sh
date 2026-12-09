#!/usr/bin/env bash
# Run the pure-Kotlin self-checks without any test framework:
# compiles src/main + src/test with kotlinc and runs TestMainKt.
# Requires kotlinc + java on PATH (Android Studio / a dev machine).
# NOTE: this VM has neither kotlinc nor java, so this script is verified
# on the dev machine, not here. See README.md § "验证".
set -euo pipefail
cd "$(dirname "$0")"

OUT=/tmp/tidedl-core-test.jar
MAIN_SRC=$(find src/main/kotlin -name '*.kt' ! -path '*/service/android/*')
TEST_SRC=$(find src/test/kotlin -name '*.kt')

# shellcheck disable=SC2086
kotlinc $MAIN_SRC $TEST_SRC -include-runtime -d "$OUT"
java -jar "$OUT"

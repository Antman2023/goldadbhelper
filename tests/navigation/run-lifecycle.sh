#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
OUT=build/nav02-lifecycle-host-tests
mkdir -p "$OUT/classes"
python3 tests/navigation/lifecycle/extract.py "$OUT/generated"
java -m jdk.compiler/com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -encoding UTF-8 -d "$OUT/classes" \
  -sourcepath core/src/main/java \
  app/src/main/java/io/github/devicebridge/android/TransferBatch.java \
  tests/navigation/lifecycle/TransferBatchTests.java \
  core/src/main/java/io/github/devicebridge/core/OperationScope.java \
  core/src/main/java/io/github/devicebridge/core/RetainedModuleState.java \
  "$OUT/generated/Nav02LifecycleTests.java" \
  "$OUT/generated/ScreenAppearanceTests.java"
{
  java -ea -cp "$OUT/classes" io.github.devicebridge.android.TransferBatchTests
  java -ea -cp "$OUT/classes" Nav02LifecycleTests
  java -ea -cp "$OUT/classes" io.github.devicebridge.android.ScreenAppearanceTests
} | tee "$OUT/results.txt"

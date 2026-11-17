#!/bin/sh
# Builds and runs Caving Manager on Linux. Usage: ./run.sh [--release]
# Uses the system Qt 6 (qmake6); set QMAKE to override.
set -e
cd "$(dirname "$0")"
export QMAKE="${QMAKE:-$(command -v qmake6 || command -v qmake)}"
if [ "$1" = "--release" ]; then exec cargo run --release; else exec cargo run; fi

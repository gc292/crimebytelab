#!/usr/bin/env bash
# Runs every test: the unit tests (Maven), then the end-to-end test (tests/integration.sh).
#   tests/run.sh            both
#   tests/run.sh unit       unit tests only (nothing else needed)
#   tests/run.sh integration  end-to-end only (needs `make pki` and PostgreSQL; PGBIN names its folder)
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
what=${1:-all}
if [[ $what == all || $what == unit ]]; then
    mvn -q test
    echo "unit tests: passed"
fi
if [[ $what == all || $what == integration ]]; then
    mvn -q -DskipTests package
    bash tests/integration.sh
fi

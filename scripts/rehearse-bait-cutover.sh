#!/usr/bin/env bash
# A disposable local PostgreSQL cluster, synthetic accounts only.
set -euo pipefail
cd "$(dirname "$0")/.."
export RIV31_TEST_PG_PASSWORD="$(openssl rand -hex 20)"
export POSTGRES_PASSWORD="$RIV31_TEST_PG_PASSWORD"
container=$(docker run --rm -d -e POSTGRES_PASSWORD -e POSTGRES_DB=riv31_test -p 127.0.0.1::5432 postgres:17-alpine)
trap 'docker stop "$container" >/dev/null' EXIT
export RIV39_TEST_CONTAINER="$container"
export RIV31_TEST_PG_PORT="$(docker port "$container" 5432/tcp | cut -d: -f2)"
for i in {1..30}; do
    if docker exec "$container" pg_isready -h 127.0.0.1 -U postgres >/dev/null; then break; fi
    sleep 1
done
./gradlew --offline :test --rerun --tests db.BaitCutoverTest --tests service.BaitRewardsTest \
    --tests 'service.BaitFishingTest.emptyCastSurvivesRetriesAndRestart' \
    --tests 'app.AuthRoutesTest.*play purchase*' --tests 'app.BotRoutesTest.*invoice*'
grep 'RIV-39 restored backup' build/test-results/test/TEST-db.BaitCutoverTest.xml

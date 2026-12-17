#!/bin/bash
# Three PostgreSQL runs per app, with the policy order changed each time so that no policy always
# gets the slow stretch. Keep the machine awake, the power source the same for all three and nothing
# else busy. Results go to bench/results/postgres-runs/run<n>/; report the median and range of all
# three. To repeat a run that was interrupted, pass its number: bench/postgres-repeats.sh 3
cd "$(dirname "$0")/.." || exit 1
[ $# -eq 0 ] && set -- 1 2 3
for run in "$@"; do
  for app in conduit petclinic; do
    shipped=EAGER
    [ "$app" = petclinic ] && shipped=SHIPPED
    case $run in
      1) policies="LAZY,OBSERVE,COUNTING_ENDPOINT,BATCH16,COUNTING_ENDPOINT_BATCH16,COUNTING,$shipped" ;;
      2) policies="$shipped,COUNTING,COUNTING_ENDPOINT_BATCH16,BATCH16,COUNTING_ENDPOINT,OBSERVE,LAZY" ;;
      3) policies="BATCH16,COUNTING_ENDPOINT_BATCH16,LAZY,COUNTING,$shipped,COUNTING_ENDPOINT,OBSERVE" ;;
    esac
    ./gradlew :bench:run -q --args="--app $app --db postgres --pg-password bench --measure 1500 --prime COUNTING --policies $policies --out bench/results/postgres-runs/run$run" \
      || { echo "run$run $app failed"; exit 1; }
    echo "run$run $app done $(date +%T)"
  done
done
echo "done: run $*"

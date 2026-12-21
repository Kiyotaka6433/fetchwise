# bench

Runs a vendored app ([Conduit](../conduit/README.md) or [PetClinic](../petclinic/README.md)) once
per fetch policy against the same data and the same request sequence, and writes what each policy
cost. Each app plugs in through `App.java`: its policies, its database settings, a seeded data set
and a seeded workload.

## What one run does

For each policy:

1. Start the app in-process on a random port, with a fresh database (`bench_<app>_<policy>`) and
   that policy's properties.
2. Build the world. Conduit: 60 users signed up over HTTP, then 300 articles, 25 tags, favourites
   (Zipf popularity), follows and comments inserted over JDBC with fixed timestamps. PetClinic: 400
   owners with 1 to 4 pets each and 0 to 6 visits per pet, inserted over JDBC on top of the app's
   own `data.sql`.
3. Replay the workload: `--warmup` requests (the learners train here), then `--measure` requests.
   Requests go one at a time over real HTTP. That makes Hibernate's statement counter an exact
   per-request delta, and open-in-view and the session-end labelling run as in production.
4. Record each request: statement count, entities and collections loaded, latency, fetchwise
   overhead, and a digest of the response body.

The Conduit mix (`ConduitWorkload.java`) is what a RealWorld front end sends while people browse:
article lists (home, by tag, by author, favourited by), article pages and their comments,
profiles, tags, and a small share of writes (favourite, unfavourite, comment). Half of the requests
that allow it are signed in. The PetClinic mix (`PetClinicWorkload.java`) is what the front desk
does: list and search owners, open an owner, open the edit forms, book visits, and look at the
vets. In both, the sequence depends only on `--seed`, never on responses, so every policy replays
the same requests.

**Correctness check.** Each measured response is digested after removing timestamps and tokens
and sorting arrays (`Canonical.java`). PetClinic's HTML is digested as it is, line order
included. Each digest is compared with LAZY's at the same index, along with the status
code. A policy that changed what the app returns would show up in the "Responses differing from
LAZY" column.

Don't let a PetClinic run cross midnight: the visit form is filled in with tomorrow's date, so every one of
those pages would differ between the policies before and after.

Two upstream queries don't fully define their row order: Conduit's favourites listings
(`/articles/feed`, `/articles?favorited`) page with no `ORDER BY`, and PetClinic orders visits by
date alone. On PostgreSQL their order follows the query plan. Left alone, autovacuum re-analyzes
the tables partway through a run and the plan can switch, so slow policies (which run long enough
to see it) and fast ones returned different pages: up to 158 of 1500 Conduit responses differed,
under policies without fetchwise as much as with it. So on PostgreSQL the bench analyzes once after
seeding and turns autovacuum off for the run's tables. That brought Conduit to zero. PetClinic can
still show a few responses where two visits on the same day swap places. Run with `BENCH_DUMP` to check any mismatch
against the bodies.

## Policies

Conduit:

| Policy | What it is |
|---|---|
| `EAGER` | the app as shipped: `orm-eager.xml` puts the upstream EAGER mappings back |
| `LAZY` | every association LAZY, nothing else |
| `BATCH16` | LAZY plus `hibernate.default_batch_fetch_size=16` |
| `OBSERVE` | fetchwise labels every call but never prefetches: the overhead baseline |
| `STATIC` | fetchwise prefetches the upstream EAGER paths on every `Article` result |
| `COUNTING` | fetchwise, use rate per (call site, path) |
| `COUNTING_ENDPOINT` | fetchwise, use rate per (call site, path, endpoint) |
| `LEARNED` | fetchwise, online logistic regression over request features |
| `COUNTING_BATCH16` | `COUNTING` on top of batch size 16 |
| `COUNTING_ENDPOINT_BATCH16` | `COUNTING_ENDPOINT` on top of batch size 16 |
| `LEARNED_BATCH16` | `LEARNED` on top of batch size 16 |

PetClinic has the same policies, plus `SHIPPED`: upstream's EAGER mappings together with upstream's
own `default_batch_fetch_size=16`, which is how the app ships, except that the bench keeps
open-in-view on for every policy. `EAGER` there is the EAGER
mappings without the batch size. `STATIC` prefetches `Owner.pets`, `Owner.pets.visits`,
`Owner.pets.type`, `Pet.visits`, `Pet.type` and `Vet.specialties`.

## Running it

H2 in memory (statement counts). Every policy at the defaults took about 6 minutes for Conduit and 13
for PetClinic on a laptop:

```powershell
./gradlew :bench:run --args="--app conduit --db h2"
```

```powershell
./gradlew :bench:run --args="--app petclinic --db h2"
```

PostgreSQL (latency is only meaningful here, because the statements cross a socket). Any
PostgreSQL 14+ works; for example:

```powershell
docker run -d --name fetchwise-pg -e POSTGRES_PASSWORD=bench -p 55432:5432 postgres:16
```

The committed results used PostgreSQL 16.4 from the `postgis/postgis:16-3.4` image, without the PostGIS
extension. The ones in `results/<app>/postgres/` come from the two commands below. `--prime` runs one
policy first and throws it away, so that no measured policy pays for a cold JVM:

```powershell
./gradlew :bench:run --args="--app conduit --db postgres --pg-password bench --measure 1500 --prime COUNTING --policies LAZY,OBSERVE,COUNTING_ENDPOINT,BATCH16,COUNTING_ENDPOINT_BATCH16,COUNTING,EAGER"
```

```powershell
./gradlew :bench:run --args="--app petclinic --db postgres --pg-password bench --measure 1500 --prime COUNTING --policies LAZY,OBSERVE,COUNTING_ENDPOINT,BATCH16,COUNTING_ENDPOINT_BATCH16,COUNTING,SHIPPED"
```

Use those two folders for statement counts and response checks only. They also list latency, but from a
single run in which LAZY and OBSERVE, which send the same statements, differed by 11 ms on Conduit. The
latency to use is in `results/postgres-runs/`.

The repeated latency runs in `results/postgres-runs/` come from a script that changes the policy order
each time. Pass a run number to repeat one that was interrupted:

```bash
bench/postgres-repeats.sh
```

The server defaults to `jdbc:postgresql://localhost:55432/` and user `postgres`; `--pg-url` and
`--pg-user` change that. The run creates and drops one database per policy on that server.

### Options

| Option | Default | Meaning |
|---|---|---|
| `--app` | `conduit` | `conduit` or `petclinic` |
| `--db` | `h2` | `h2` or `postgres` |
| `--policies` | all | comma-separated subset, run in the order given, e.g. `LAZY,BATCH16,LEARNED` |
| `--prime` | | a policy to run first and discard, so no measured policy runs on a cold JVM |
| `--warmup` | 3000 | requests before measuring |
| `--measure` | 3000 | measured requests |
| `--window` | 100 | learning-curve window |
| `--seed` | 7 | data and workload seed |
| `--out` | `bench/results` | results directory |
| `--set` | | extra app properties for every policy, `"k=v;k2=v2"` |

`BENCH_DUMP=<dir>` keeps every measured response body as `<dir>/<app>-<db>-<policy>/measure-<n>.txt`,
for explaining a mismatch.

`BENCH_JVM_ARGS` adds JVM flags to the run, e.g. a flight recording:
`BENCH_JVM_ARGS="-XX:StartFlightRecording=filename=build/bench.jfr"`.

## Output

Under `bench/results/<app>/<db>/`:

- `summary.md`: the tables (measured phase, per endpoint, fetchwise internals, learning curve)
- `policies.csv`, `groups.csv`, `learning.csv`: the numbers behind them

`bench/results/raw/<app>-<db>-<policy>.csv` has every request. It is not committed.

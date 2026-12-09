# bench

Runs the vendored [Conduit](../conduit/README.md) app once per fetch policy against the same data
and the same request sequence, and writes what each policy cost.

## What one run does

For each policy:

1. Start Conduit in-process on a random port, with a fresh database (`bench_<policy>`) and that
   policy's properties.
2. Build the world: 60 users signed up over HTTP, then 300 articles, 25 tags, favourites (Zipf
   popularity), follows and comments inserted over JDBC with fixed timestamps.
3. Replay the workload: `--warmup` requests (the learners train here), then `--measure` requests.
   Requests go one at a time over real HTTP. That makes Hibernate's statement counter an exact
   per-request delta, and open-in-view and the session-end labelling run as in production.
4. Record each request: statement count, entities and collections loaded, latency, fetchwise
   overhead, and a digest of the response body.

The request mix (`Workload.java`) is what a RealWorld front end sends while people browse: article
lists (home, by tag, by author, favourited by), article pages and their comments, profiles, tags,
and a small share of writes (favourite, unfavourite, comment). Half of the requests that allow it
are signed in. The sequence depends only on `--seed`, never on responses, so every policy replays
the same requests.

**Correctness check.** Each measured response is digested after removing timestamps and tokens
and sorting arrays (`Canonical.java`). Each digest is compared with LAZY's at the same index. A
policy that changed what the app returns would show up in the "Responses differing from LAZY"
column.

## Policies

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

## Running it

H2 in memory (statement counts; about 12 minutes for every policy at the defaults):

```powershell
./gradlew :bench:run --args="--db h2"
```

PostgreSQL (latency is only meaningful here, because the statements cross a socket). Any
PostgreSQL 14+ works; for example:

```powershell
docker run -d --name fetchwise-pg -e POSTGRES_PASSWORD=bench -p 55432:5432 postgres:16
```

```powershell
./gradlew :bench:run --args="--db postgres --pg-url jdbc:postgresql://localhost:55432/ --pg-user postgres --pg-password bench"
```

The run creates and drops one database per policy on that server.

### Options

| Option | Default | Meaning |
|---|---|---|
| `--db` | `h2` | `h2` or `postgres` |
| `--policies` | all | comma-separated subset, e.g. `LAZY,BATCH16,LEARNED` |
| `--warmup` | 3000 | requests before measuring |
| `--measure` | 3000 | measured requests |
| `--window` | 100 | learning-curve window |
| `--seed` | 7 | data and workload seed |
| `--out` | `bench/results` | results directory |
| `--set` | | extra app properties for every policy, `"k=v;k2=v2"` |

`BENCH_JVM_ARGS` adds JVM flags to the run, e.g. a flight recording:
`BENCH_JVM_ARGS="-XX:StartFlightRecording=filename=build/bench.jfr"`.

## Output

Under `bench/results/<db>/`:

- `summary.md`: the tables (measured phase, per endpoint, fetchwise internals, learning curve)
- `policies.csv`, `groups.csv`, `learning.csv`: the numbers behind them

`bench/results/raw/<db>-<policy>.csv` has every request. It is not committed.

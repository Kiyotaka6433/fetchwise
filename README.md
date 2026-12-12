# fetchwise

A Spring Boot starter that learns, per call site and per endpoint, which JPA associations a
Spring Data repository call's results will actually use, and prefetches only those.

Spring Data apps usually choose between two bad defaults. With LAZY everywhere, code that loops over
results fires one query per entity (N+1). With EAGER or a hand-written join fetch, every call loads
the association, including the many calls that never read it. fetchwise watches what each
repository call's results end up using and prefetches those associations on later calls. It does
this with no code changes: add the dependency, and every repository is covered.

The idea is not new. AutoFetch (Ibrahim & Cook, ECOOP 2006) profiled Hibernate 3 queries the same
way. fetchwise brings it to Hibernate 7 and Spring Boot 4, adds request context (endpoint, caller,
parameters), and tests it against strong baselines on two real third-party apps.

## Results

Two apps written by other people, vendored with their associations switched to LAZY. Each runs
under every policy against the same seeded data and the same 3000 warm-up and 3000 measured HTTP
requests. Statement counts come from Hibernate's statistics with one request in flight, so they are
exact. **On H2, every policy returned the same responses as LAZY**, checked per request: identical
HTML for PetClinic, and identical JSON for Conduit once timestamps, tokens and array order are
normalised.

On PostgreSQL a few responses differ under every policy, including the ones without fetchwise
(`default_batch_fetch_size=16` alone differs most). The saved response bodies show why: the apps
have queries whose row order isn't fully defined. Conduit pages through a user's favourites with
no `ORDER BY`, so Postgres may return a different ten. PetClinic sorts visits by date only, so two
visits on the same day can swap. No response had different content for the same rows.

### Conduit (RealWorld API, JSON)

| Policy | Statements / request | vs LAZY | Extra rows loaded vs LAZY |
|---|---:|---:|---:|
| EAGER (as shipped) | 26.22 | +25% | +8.6 |
| LAZY | 20.98 | | |
| `default_batch_fetch_size=16` | 4.78 | −77% | +4.7 |
| fetchwise, per call site (AutoFetch-style counting) | 5.57 | −73% | +9.6 |
| **fetchwise, per call site and endpoint** | **5.23** | **−75%** | **+0.0** |
| fetchwise, learned model | 5.23 | −75% | +0.0 |
| fetchwise per endpoint + batch size 16 | 4.28 | −80% | +4.4 |

### PetClinic (server-rendered HTML)

| Policy | Statements / request | vs LAZY | Extra rows loaded vs LAZY |
|---|---:|---:|---:|
| EAGER mappings, no batching | 8.77 | +48% | +22.7 |
| **As shipped** (EAGER + `default_batch_fetch_size=16`) | **3.16** | **−47%** | **+22.7** |
| LAZY | 5.92 | | |
| `default_batch_fetch_size=16` | 3.70 | −37% | +1.2 |
| fetchwise, per call site (AutoFetch-style counting) | 3.43 | −42% | +0.9 |
| **fetchwise, per call site and endpoint** | **3.34** | **−44%** | **+0.8** |
| fetchwise, learned model | 3.34 | −44% | +0.8 |
| fetchwise per endpoint + batch size 16 | 3.27 | −45% | +1.2 |

PetClinic's authors already tuned its fetching by hand, and that plan issues the fewest statements.
It does so by loading 2.3 times the rows LAZY needs: every owner on a list page comes with all its
pets' visits and types, which the page never shows. fetchwise with batching on gets within 4% of
its statement count while loading about one extra row per request.

### Latency on PostgreSQL

Statement counts are what fetchwise controls. Latency is what users feel, and it is only meaningful
over a real socket: PostgreSQL 16 in Docker on the same Windows machine, 3000 warm-up and 1500
measured requests per policy, with a discarded priming run first so that no policy measures a cold
JVM. LAZY and OBSERVE (same statements, plus fetchwise's bookkeeping) land within 0.3 ms of each
other on both apps, which is the check that the comparison is fair.

| Policy | Conduit p50 / p95 ms | PetClinic p50 / p95 ms |
|---|---:|---:|
| LAZY | 24.95 / 75.66 | 16.25 / 36.96 |
| fetchwise, observe only | 24.80 / 74.69 | 15.98 / 36.18 |
| EAGER (Conduit) / as shipped (PetClinic) | 19.04 / 94.96 | **7.65** / 28.99 |
| `default_batch_fetch_size=16` | **10.55 / 15.84** | 10.43 / **27.52** |
| fetchwise, per call site | 13.23 / 20.11 | 9.69 / 28.41 |
| fetchwise, per endpoint | 11.48 / 18.28 | 9.78 / 28.36 |
| fetchwise per endpoint + batch size 16 | 11.28 / 17.25 | 9.52 / 27.82 |

Both fetchwise and batch fetching more than halve the median against LAZY. Fewer statements do not
always mean faster pages, though. On Conduit, batch fetching alone is about 0.7 ms faster at the
median than fetchwise on top of it, despite issuing 10% more statements. About 0.3 ms of that is fetchwise's own bookkeeping; the
rest is not broken down yet. On
PetClinic fetchwise with batching is 9% faster than batching alone. The hand-tuned plan is fastest
there at the median, because its owner page needs one round trip fewer, and level at p95.

Full tables, per endpoint and over time: [`bench/results/`](bench/results/).

### What the numbers say, honestly

- **Batch fetching alone gets most of the way.** One Hibernate property cuts statements by 77% on
  Conduit and 37% on PetClinic. Any tool in this space has to be measured against that, not
  against plain LAZY.
- **fetchwise gets about as far without over-fetching.** On Conduit the endpoint-aware policies
  load exactly the rows LAZY loads while cutting statements 75%. On PetClinic they beat batch
  fetching (3.34 against 3.70) and come close to the hand-tuned plan with under a twentieth of
  its extra rows.
- **Combined with batch fetching, fetchwise saves 10 to 12% more statements** than batch fetching
  alone (Conduit 4.28 against 4.78, PetClinic 3.27 against 3.70).
- **It does not beat a good hand-written plan on statements.** PetClinic's owner page costs 3
  statements with fetchwise and 2 as shipped, because an EAGER join loads owner and pets in one
  query, while fetchwise prefetches after the root query returns. The hand-written plan pays for
  that on the edit pages, which load pets and visits they never show.
- **The gain over AutoFetch-style counting comes from endpoint context, not from the model.** The
  learned model and the per-endpoint counter end up with the same statement counts on both apps. The model
  only matters when the same call site and endpoint behave differently depending on who calls it.
  `ConditionalUsageTest` shows such a case: there, the counter prefetches for both callers and the
  model only for the one that reads the association.
- **On latency it is a wash against batch fetching.** Faster on PetClinic, slower on Conduit,
  both by under a millisecond (table above).

So the claim is narrow: endpoint-aware counting comes close to batch fetching's statement savings on
one app and beats them on the other, with less over-fetching, adds 10 to 12% when combined with it, and gets close to a
hand-tuned plan without hand-tuning. It is not "machine learning beats the baseline".

## How it works

```
repository call ─► interceptor ─► real query ─► roots
                       │                          ├─ which candidate paths are still lazy?
                       │  call site, endpoint,    ├─ predict: will this path be used?
                       │  params, N               └─ prefetch the ones worth it (id-IN join fetch)
                       ▼
             session end ─► label each path left lazy: did the app load it for most owners?
                       └──► update the predictor
```

- **Hook.** A `BeanPostProcessor` adds an advice to every Spring Data repository proxy. Calls
  with no session bound to the thread are skipped, since their results can't lazy-load later.
- **Decision rule.** Prefetch when `p̂ · lazyQueries > 1 + (1 − p̂) · waste`, where `p̂` is a
  *pessimistic* estimate (one standard error below the observed use rate). A wrong "don't prefetch"
  corrects itself because the path keeps producing labels. A wrong "prefetch" stops producing them,
  so the rule leans lazy.
- **Chains.** A single owner never justifies a prefetch on its own, but an article page loads one
  article, then its comments, then each comment's author. Depth-2 paths under a lazy parent are
  decided as a chain and fetched together.
- **Labels.** At Hibernate session end (so the view layer counts under open-in-view), each path
  that was *not* prefetched is labelled used if the app loaded it for at least half its owners.
  Values that fetchwise itself loaded are tracked per session and never count as evidence.
- **Predictors.** `COUNTING` (per call site), `COUNTING_ENDPOINT` (per call site and endpoint), and
  `LEARNED` (online logistic regression over hashed request features, AdaGrad, starting from the
  same prior). 5% of calls explore, without prefetching, so prefetched paths keep getting labels.

The full design, with the reasoning behind each rule, is in [`docs/design.md`](docs/design.md).

## Things the benchmark caught

Each of these looked fine in unit tests and broke on a real app.

- **Labels contaminated by fetchwise's own prefetches.** A user prefetched as an article's
  favoriter is also some article's author, so a prefetch made a different path look used, which got
  that path prefetched in turn. Fix: remember every value a prefetch initialized, per session.
- **Starvation on large fan-outs.** At 60 owners the break-even use rate is about 3%, and a
  smoothed estimate stayed above it for dozens of "unused" labels. The first runs fetched four
  times the rows LAZY did. Fix: decide on a lower confidence bound.
- **"Used for one owner" is not "used".** On Conduit's favourite endpoint, the signed-in user's own
  favourites were loaded by the app, and that user is one of the article's favoriters. So
  `userFavorited.articleFavorited` looked used and was prefetched for every favoriter. Filling
  those `HashSet`s called `Article.hashCode()`, which read a lazy author: 23.6 statements per
  request, where counting per call site needed 8.4 and LAZY 27. Fix: a path counts as used only
  when the app loads it for at least half of its owners.
- **Call sites in apps under a framework's namespace.** PetClinic lives in
  `org.springframework.samples`, and a name-prefix rule treated its controllers as framework code,
  so every call site lost its caller. Fix: use Spring Boot's own record of the application's
  packages.
- **Proxy-unsafe `equals` in the upstream apps.** Going LAZY exposed `equals` methods and a profile
  lookup in Conduit that read fields straight off Hibernate proxies. These are real upstream bugs,
  invisible while everything is EAGER (see [`conduit/README.md`](conduit/README.md)).

## Overhead

fetchwise does its bookkeeping on the request thread: find the call site, check which paths are
loaded, and label at session end. In `OBSERVE` mode (labels only, never prefetches) that costs
about **190 µs per request** at the median on PetClinic and **280 µs** on Conduit, after 3000
warm-up requests (H2, in-process). Conduit's requests label about 2.7 times as many paths. A page
takes a few milliseconds.

Timing each step inside a real run showed that most of it is building the call context: finding
the calling frames and reading the request. Two changes brought PetClinic's median down in a short
500-request run (measured before session-end labelling was counted, so not comparable with the
figures above). Stopping the stack walk at `DispatcherServlet` took it from 442 µs to 302 µs, and
recognising PetClinic's own packages, which also fixed its call sites, took it to 271 µs. Caching
the context per handler method is the obvious next step.

On PostgreSQL, the OBSERVE runs put it at 166 µs (PetClinic) and 226 µs (Conduit) per request at
the median.

## Limits

- One `EntityManagerFactory`, or a primary one. With several and no primary, fetchwise stays off.
- A prefetch reads the association right after the repository call, as EAGER would. If the app then
  writes rows of that association without updating the in-memory collection, lazy loading would see
  them and the prefetched collection doesn't.
- Single-column ids. `@ElementCollection` and collections of embeddables aren't prefetched.
- The waste estimate counts queries, not rows or bytes.
- Labels are about objects, not access paths: if the same collection is reached through another
  call in the same request, both calls see it as used.
- N+1 over *repository calls* is out of reach. PetClinic's pet form runs `findPetTypes()` once per
  `<option>`, and no fetch plan can remove that.
- Two apps are evidence, not proof.

## Using it

The starter isn't published to a repository yet. Inside this build, depend on the module:

```kotlin
dependencies {
    implementation(project(":starter"))
}
```

| Property | Default | Meaning |
|---|---|---|
| `fetchwise.enabled` | `true` | turn the starter off entirely |
| `fetchwise.mode` | `COUNTING_ENDPOINT` | `OFF`, `OBSERVE`, `STATIC`, `COUNTING`, `COUNTING_ENDPOINT`, `LEARNED` |
| `fetchwise.exploration` | `0.05` | share of calls that never prefetch, so labels keep coming |
| `fetchwise.confidence` | `1.0` | standard errors subtracted from the use rate before deciding |
| `fetchwise.min-observations` | `3` | labels needed before a path can be prefetched |
| `fetchwise.max-depth` | `2` | association path depth considered |
| `fetchwise.application-packages` | Boot's packages | where call sites are looked for |

The default mode is the per-endpoint counter, because on both apps it saved as much as the
learned model. Set `hibernate.default_batch_fetch_size` as well: fetchwise reads it and only
prefetches where batching alone would still cost more.

## Building and running

Requires JDK 25 or newer.

```powershell
./gradlew build
```

```powershell
./gradlew :bench:run --args="--app conduit --db h2"
```

See [`bench/README.md`](bench/README.md) for PostgreSQL runs and options.

## Layout

| Module | What it is |
|---|---|
| `starter` | the Spring Boot starter |
| `conduit` | [raeperd/realworld-springboot-java](https://github.com/raeperd/realworld-springboot-java) (MIT), vendored with LAZY mappings |
| `petclinic` | [spring-projects/spring-petclinic](https://github.com/spring-projects/spring-petclinic) (Apache 2.0), vendored with LAZY mappings |
| `bench` | runs either app under each policy and writes the results |

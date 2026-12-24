# fetchwise

[![build](https://github.com/Kiyotaka6433/fetchwise/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Kiyotaka6433/fetchwise/actions/workflows/ci.yml)

**Finds the repeated database queries that slow down Spring Boot apps, tries the fixes on your own requests, and
shows what each one really saves.**

A page that lists 20 owners often asks the database for each owner's pets one by one: 21 queries where
2 would do. This is called the N+1 problem, and it is easy to write and hard to notice. fetchwise
watches a running application and names the page and the method that cause it. It can then replay the same
request with each fix switched on, before you change any code, and tell you which one works. If you
would rather not fix it by hand, it can also load the missing data ahead of time itself, learning what
each endpoint really reads.

![Opening the new-pet form of Spring PetClinic three times, and fetchwise reporting in the console that it runs the same query six times per request](docs/demo.gif)

*Spring PetClinic, unmodified except for the dependency and one property. The browser and the application's
console were recorded at the same time.*

It needs no code changes. It runs on Java 17 or newer, with Spring Boot 3.5 or 4 and Hibernate.

## Start with the report

Add the dependency ([how](#adding-it)) and one property:

```properties
fetchwise.mode=OBSERVE
```

Use the application for a few minutes, or run its integration tests, then stop it. In this mode
fetchwise never adds or changes a query. It only watches, and on shutdown it logs what it saw. This
is from Spring PetClinic with its associations set to LAZY, shortened to four of its nine findings:

```
fetchwise report: 9 N+1 query patterns
1. OwnerRepository.findByLastNameStartingWith, called from OwnerController.findPaginatedForOwnersLastName [GET /owners?lastName,page]
    loads Owner.pets one piece at a time: 4.8 extra queries per call (536 of 536 calls read it)
    fix: @EntityGraph(attributePaths = "pets") on OwnerRepository.findByLastNameStartingWith
3. OwnerRepository.findById, called from OwnerController.findOwner [GET /owners/{ownerId}]
    loads Owner.pets.visits one piece at a time: 2.5 extra queries per call (1167 of 1167 calls read it)
    fix: set spring.jpa.properties.hibernate.default_batch_fetch_size (an entity graph would join two collections and multiply the rows)
4. OwnerRepository.findById, called from OwnerController.findOwner [GET /owners/{ownerId}]
    loads Owner.pets.type one piece at a time: 2.3 extra queries per call (1167 of 1167 calls read it)
    fix: @EntityGraph(attributePaths = "pets.type") on OwnerRepository.findById
6. PetTypeRepository.findPetTypes, called from PetTypeFormatter.parse:53 [GET /owners/{ownerId}/pets/new]
    runs the same query 6.0 times per request (104 of 104 requests)
    fix: run it once and pass the result on, or cache it with @Cacheable
```

The report covers three kinds of N+1:

- **An association loaded piece by piece** after a repository call, like findings 1 to 4.
- **A repository method called in a loop**, like finding 6: one line that runs at least three queries in
  one request, either the same query again or one query per value, such as `findById(id)` for each id.
  A call that the persistence context or a cache answered is not counted.
- **The same SQL again and again without a repository**, since 0.4.0: a query or a `find` on the
  `EntityManager` in a loop, and associations loaded one by one on entities that such a query returned.

Finding 6 is in PetClinic as its authors ship it. While Thymeleaf draws the pet form, it asks the
formatter about each option of the pet type list, and the formatter runs the query every time.

Each N+1 is also logged once while the application runs, as soon as three calls have shown it.

### Let it try the fixes

Since 0.4.0. An N+1 fix is easy to suggest and easy to get wrong. Add one more property:

```properties
fetchwise.prove=true
```

When a request runs N+1 queries, fetchwise sends that same request to your application again, as it is and then
with each fix switched on, and compares. This is from Spring PetClinic, from the list of owners:

```
GET /owners?page, replayed: 7 queries as it is
    best  3 queries    spring.jpa.properties.hibernate.default_batch_fetch_size=16 (same response)
    no    2 queries    @EntityGraph(attributePaths = "pets") on OwnerRepository.findByLastNameStartingWith (returns the same content in a different order)
```

The entity graph runs fewer queries, but the owners come back in another order. No count of queries shows that. A fix
is turned down when it changes the response, saves nothing, or loads over 25% more entities. When
the unchanged request gives other numbers the second time, fetchwise says that nothing is proven.

An annotation counts for every caller of a method. So a graph that breaks one page is also turned down on the others that
call the same method, and the report stops suggesting it. Searching owners by name runs that same query, and the graph passed there
when it was replayed alone.

**Are the replayed numbers right?** I restarted both benchmark applications without fetchwise, once unchanged and once
with the batch size really set, and sent the same requests. On Conduit all 16 query counts were the same as in the replay. On
PetClinic 8 of 9 were. The ninth is a page that PetClinic caches, and there fetchwise reports that nothing is proven
([both lists](bench/results/proofs)). Entity graphs are checked in the tests: a switched-on graph runs the same
SQL as the annotation.

**It can catch a fix that loses data.** For a page of Conduit's articles, fetchwise itself used to suggest an entity graph for
`contents.tags`. With Hibernate 7.4.15 that query returned 7 articles where 20 were asked for, because the limit counted joined rows. The
replay turned it down, and the report no longer suggests it.

Other tools find N+1 queries too, and some suggest a fix. In December 2026 none of these described trying the fix and measuring it in
its documentation: [QuickPerf](https://github.com/quick-perf/quickperf), [JPlusOne](https://github.com/adgadev/jplusone),
[hibernate-doctor](https://github.com/adeshsuryan/hibernate-doctor),
[N+1 query problem detector](https://github.com/fabioformosa/n-plus-one-query-problem-detector),
[hibernate-n-plus-one-detector](https://github.com/mazy06/hibernate-n-plus-one-detector),
[IntelliJ's Hibernate Debugger](https://www.jetbrains.com/help/idea/hibernate-debugger.html),
[JOptimize](https://www.joptimize.io/blog/spring-boot-n-plus-one-query-fix) and
[Hypersistence Optimizer](https://vladmihalcea.com/hypersistence-optimizer/docs/user-guide/).

What to know before you turn it on:

- **Use it where you develop, not in production.** A request with an N+1 is sent several more times, usually five to ten, for at most three
  requests per endpoint.
- **Only `GET` requests that answered 200 are replayed**, and never one that wrote through Hibernate. A write through
  Hibernate during a replay is refused.
- **Other side effects do happen again**: writes with `JdbcTemplate`, e-mails, calls to other services. If your `GET` requests
  do such things, leave this off.
- The replay goes over plain HTTP to the same address and port, with the headers of the original request, so a signed-in
  page stays signed in. fetchwise doesn't log the headers or the values in the URL. Servers that use HTTPS themselves are left out.
- A loop with a different value each time needs a different query, which fetchwise can't switch on. It says so.
- A proof is about the requests that were replayed. Another request to the same page can have other data, so test the fix
  after you make it.
- It counts queries and entities. It does not measure time.

### See it while the application runs

Since 0.3.0. Add one more property and open `http://localhost:8080/fetchwise/`:

```properties
fetchwise.dashboard.enabled=true
```

![The page filling up while Spring PetClinic is used, then the best fix being tried and one request replayed](docs/page.gif)

*Recorded with Spring PetClinic. The best fix is one setting and would leave 15 of 51 unneeded queries. With the
setting really made, the same pages also ran 15.*

Every line is a query. Wide towers ran many queries in all, tall ones many per request. "Try the best
fix" picks the change that saves the most, and its towers fall before you change any code. One change often
helps several pages, and the page counts that. With `fetchwise.prove=true` the page also shows what the replays
measured. Play a request to follow its queries one by one, now and with the fix.

Fixing an N+1 means a restart, and a restart empties the report. The page remembers the last run in your
browser and shows what became of each finding: no extra queries in so many requests, or not used yet, so an endpoint
nobody called doesn't pass for fixed.

The page is off by default because it names your classes and endpoints. Turn it on where you develop, not
in production. It only reads, loads nothing from other sites, and needs Spring MVC.

With Spring Security the page answers 403 or asks for a login until you allow it. This bean does that, only in the
`dev` profile, and leaves your own rules alone:

```java
@Bean
@Order(1)
@Profile("dev")
SecurityFilterChain fetchwisePage(HttpSecurity http) throws Exception {
    return http.securityMatcher("/fetchwise/**")
            .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
            .build();
}
```

## Fail a test when someone adds an N+1

Put `@FailOnNPlusOne` on a Spring test class. It turns on `OBSERVE` mode for that class, and each test
in it fails if the application ran N+1 queries:

```java
@SpringBootTest
@AutoConfigureMockMvc
@FailOnNPlusOne
class OwnerPagesTest { ... }
```

It works the same in a test of the JPA layer alone. There it catches EAGER associations that a query
loads one piece at a time, even when the test calls the repository itself:

```java
@DataJpaTest
@FailOnNPlusOne
class OwnerRepositoryTest { ... }
```

The failure shows the same findings and fixes as the report. To accept one you know about, name its
association, its repository method or the method that calls it:
`@FailOnNPlusOne(allow = "Owner.pets")`.

A test can only show an N+1 that its data allows:

- Give every list at least three rows.
- In a `@Transactional` test, call `entityManager.flush()` and `clear()` after saving the test data.
  Otherwise the rows are still in memory and nothing is loaded.
- Call the application over HTTP (`MockMvc` or a real port), or call a service method that is
  `@Transactional`. Repository calls of a plain method called straight from a test are not checked.
- Don't run these tests in parallel in one JVM, because they share one report.

Queries that the test class runs itself don't count. The full list is also a bean, `FetchwiseReport`,
if you want to check `report.findings()` yourself.

## What the report suggests

The advice depends on your Hibernate version. For finding 1, a list on a paged query, it suggests batch
fetching before Hibernate 7.4, because an entity graph
[would load the whole table](docs/the-n-plus-one-fix-that-loads-your-whole-table.md) there.

To put an `@EntityGraph` on an inherited method such as `findById`, declare the method again in your
repository interface.

## Or let it prefetch

Without that property fetchwise acts on what it learns. Spring Data apps usually choose between two
bad defaults. With LAZY everywhere, code that loops over results fires one query per entity. With
EAGER or a hand-written join fetch, every call loads the association, including the many calls that
never read it. fetchwise watches what each repository call's results end up using, per call site and
per endpoint, and prefetches only those associations on later calls.

The idea is not new. AutoFetch (Ibrahim & Cook, ECOOP 2006) profiled Hibernate 3 queries the same
way. fetchwise brings it to current Hibernate and Spring Boot, adds request context (endpoint, caller,
parameters), and tests it against strong baselines on two real third-party apps.

## Results

Two apps written by other people, vendored with their associations switched to LAZY. Each runs
under every policy against the same seeded data and the same 3000 warm-up and 3000 measured HTTP
requests. Statement counts come from Hibernate's statistics with one request in flight, so they are
exact. "As shipped" means the app's own fetch settings; open-in-view is on for every policy, which
both apps turn off upstream. **On H2, every policy returned the same responses as LAZY**, checked per request: identical
HTML for PetClinic, and identical JSON for Conduit once timestamps, tokens and array order are
normalised.

On PostgreSQL, Conduit's responses also match under every policy. PetClinic's match except for one
owner's page, where two visits fall on the same day. PetClinic sorts visits by date only, so those
two lines can swap. That happened in at most 5 of 1500 responses, with and without
fetchwise, and the saved pages contain the same lines.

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

### On other data and traffic

The tables above come from one random seed, which decides both the data and the requests. With two
seeds that were never used while building fetchwise, and nothing else changed:

| App, seed | LAZY | `default_batch_fetch_size=16` | **fetchwise, per call site and endpoint** | Extra rows, fetchwise |
|---|---:|---:|---:|---:|
| Conduit, 101 | 21.88 | 4.80 (−78%) | **5.36 (−75%)** | +0.0 |
| Conduit, 202 | 22.47 | 4.84 (−78%) | **5.30 (−76%)** | +0.0 |
| PetClinic, 101 | 5.77 | 3.70 (−36%) | **3.34 (−42%)** | +0.5 |
| PetClinic, 202 | 5.74 | 3.71 (−35%) | **3.35 (−42%)** | +0.8 |

Statements per request over 3000 measured requests on H2. No response differed from LAZY's and fetchwise
logged no errors. These are still the same two applications: the runs show that the result does not depend
on the data, not that every application gains as much
([full tables](bench/results/other-seeds)).

### On three applications it had never seen

Public Spring Boot applications by other people, with the published fetchwise 0.1.0 added as a
dependency and nothing tuned for them. Each had 600 warm-up and 600 measured requests on H2.
Statements were counted by Hibernate's own session log, not by fetchwise.

| Application | Without fetchwise | With fetchwise | `default_batch_fetch_size=16` |
|---|---:|---:|---:|
| [spring-boot-blog-app](https://github.com/gtiwari333/spring-boot-blog-app), as shipped | 9.59 | **4.22 (−56%)** | 4.00 |
| [twitter-backend-java](https://github.com/ohbus/twitter-backend-java), as shipped | 4.79 | 4.79 (no change) | 6.66 |
| [spring-petclinic-rest](https://github.com/spring-petclinic/spring-petclinic-rest), as shipped | 32.13 | 32.13 (**no change**) | 4.18 |
| spring-petclinic-rest, associations LAZY and open-in-view on | 62.51 | **6.22 (−90%)** | 6.72 |

- **The blog's home page went from 13 statements to 4.** The report named both causes, the author and the
  attachments of each note.
- **The Twitter backend had nothing to fix.** Its authors already batch in groups of 50, so a size of 16 is a
  step back.
- **On spring-petclinic-rest as shipped, fetchwise missed the problem.** Its associations are EAGER, so
  Hibernate loads them one by one inside the repository call, 71 statements for the list of owners.
  fetchwise looks only at what is loaded after the call, and its report said it had seen no N+1. With the
  associations LAZY it found 15 patterns and removed most of them. One batch size setting does nearly as
  well, and needs no LAZY.
  **Fixed in 0.2.0:** `OBSERVE` mode now also counts the statements during each repository call. On the
  same app it reported 11 patterns, such as `Owner.pets` with 40 extra queries for the list of owners, each
  with a fix. It still doesn't prefetch them: an EAGER association is already loaded when the call returns.
- **Nothing broke.** Every response of the Twitter backend and spring-petclinic-rest was the same with and
  without fetchwise. The blog orders its generated notes differently at each start, so there I checked
  that title, text and author belonged together on 1,500 notes.
- **It found a bug in fetchwise 0.1.0.** With `spring.main.lazy-initialization=true`, which the blog uses, the
  report at shutdown was never printed. That is fixed in 0.2.0.

Commits used: blog `4600a86`, Twitter `2564857`, petclinic-rest `476026a`
([statements per page](bench/results/third-party)).

### Latency on PostgreSQL

Three runs per app, each with 3000 warm-up and 1500 measured requests per policy, and the policy
order changed every time ([`bench/postgres-repeats.sh`](bench/postgres-repeats.sh)). One request in
flight, PostgreSQL 16.4 in Docker on the same Windows laptop. The tables give the median and range of
all three runs.

The conditions were not equal. Runs 1 and 2 were on battery. Run 3 was cut off when the laptop went
to sleep, and its repeat was on mains power, where most policies were faster. That widens the ranges
below, so the claims rest on comparing policies within the same run.

**Conduit**

| Policy | p50 ms, median (range) | p95 ms, median (range) |
|---|---:|---:|
| EAGER (as shipped) | 26.9 (22.8–29.1) | 148.0 (121.0–157.3) |
| LAZY | 38.5 (33.3–46.4) | 113.2 (103.1–163.1) |
| LAZY, with fetchwise only watching | 38.6 (34.8–43.2) | 118.3 (115.1–141.8) |
| `default_batch_fetch_size=16` | 16.3 (15.6–17.8) | 28.4 (26.6–45.4) |
| fetchwise, per call site | 18.8 (15.4–19.0) | 35.8 (25.2–37.5) |
| **fetchwise, per call site and endpoint** | 17.7 (13.8–21.1) | 37.6 (24.8–43.6) |
| fetchwise per endpoint + batch size 16 | 16.0 (14.9–16.7) | 28.7 (24.9–29.8) |

**PetClinic**

| Policy | p50 ms, median (range) | p95 ms, median (range) |
|---|---:|---:|
| As shipped (EAGER + batch size 16) | 13.9 (13.8–15.9) | 65.8 (51.6–67.5) |
| LAZY | 23.9 (18.5–25.3) | 65.9 (44.4–71.5) |
| LAZY, with fetchwise only watching | 25.4 (18.5–26.5) | 68.9 (43.0–82.9) |
| `default_batch_fetch_size=16` | 16.5 (15.0–18.3) | 51.1 (41.1–59.0) |
| fetchwise, per call site | 16.1 (11.8–17.4) | 50.1 (34.1–68.7) |
| **fetchwise, per call site and endpoint** | 15.6 (12.3–16.9) | 52.3 (36.4–56.3) |
| fetchwise per endpoint + batch size 16 | 17.1 (11.6–17.3) | 61.2 (33.1–65.4) |

"Only watching" (`OBSERVE`) sends exactly the statements LAZY does, so the gap between those two is
mostly noise plus fetchwise's overhead. Within a run their medians differed by up to 3.1 ms on
Conduit and 1.5 ms on PetClinic. Smaller gaps than that between other policies mean nothing.

- **fetchwise was faster than LAZY in every run**: 54 to 59% lower at the median on Conduit and 29 to
  38% on PetClinic. At p95 it was 67 to 76% lower on Conduit. On PetClinic it was 15 to 27% lower at
  p95, but there LAZY and `OBSERVE` differed by up to 16%, so that figure is weak.
- **fetchwise was faster than EAGER on Conduit in every run**: 27 to 39% lower at the median and 72 to
  80% lower at p95.
- **Endpoint context made no measurable difference to latency.** Counting per endpoint against
  counting per call site, the faster one changed between runs on both apps, and the medians were never
  more than 2.1 ms apart. The benefit shows in statements and rows, not in time.
- **fetchwise was not clearly faster than batch fetching.** On Conduit it was slower at the median in
  two runs and faster in one. On PetClinic it was faster in all three, by 0.9 to 2.7 ms, which is too
  close to the noise to claim.
- **fetchwise against PetClinic's own tuning is also undecided**: slower at the median in both battery
  runs, faster in the mains run.

An earlier single run is not used here: LAZY and `OBSERVE` came out 11 ms apart on Conduit, so it could
not separate the policies. Its files are kept for their statement counts and response checks.

Full tables, per endpoint and over time: [`bench/results/postgres-runs/`](bench/results/postgres-runs/)
for latency, [`bench/results/`](bench/results/) for the rest.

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
  learned model and the per-endpoint counter end up with the same statement counts on both apps.
  The model only matters when the same call site and endpoint behave differently depending on who calls it.
  `ConditionalUsageTest` shows such a case: there, the counter prefetches for both callers and the
  model only for the one that reads the association.

So the claim is narrow. On statements, endpoint-aware counting comes close to batch fetching on one
app and beats it on the other, with less over-fetching on both. Combined with batch fetching it
saves another 10 to 12%, and it gets close to a hand-tuned plan without hand-tuning. On latency it
clearly beats plain LAZY, and these runs can't separate it from batch fetching. It is not "machine
learning beats the baseline".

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
  Only `OBSERVE` mode still counts them, to find loops within one request.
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
  same prior). 5% of calls hold back one owner from
  the prefetch and watch whether the app loads it, so prefetched paths keep getting labels for one query.

The full design, with the reasoning behind each rule, is in [`docs/design.md`](docs/design.md).

## Things the real apps caught

The starter's own unit tests missed the first four. The last is a bug in the app, not in fetchwise.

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
takes a few milliseconds. In the three PostgreSQL runs it was 180 to 230 µs on PetClinic and 370 to
450 µs on Conduit.

These figures predate the search for repeated calls, which has to find the
calling line and compare arguments. With it, two runs of PetClinic in `OBSERVE` mode cost 340 and 390 µs
at the median and 1.4 and 2.0 ms at the 95th percentile. The other modes skip that search.

Adding the report made no difference that these runs could show. Alternating the code before and after
it, twice each, gave medians of 214 and 237 µs before and 216 and 216 µs after on PetClinic, and 385 and
424 µs before and 316 and 505 µs after on Conduit. Two runs each, this far apart, can't rule out a small cost.

Finding loops without a repository, new in 0.4.0, costs more, because it looks at the call stack: once per request
for a statement that a repository runs, and every time for one that runs without a repository. Alternating the version before and after it, twice each, gave medians of 519 and 496 µs
before and 1230 and 1258 µs after on PetClinic, and 725 and 701 µs before and 1523 and 1363 µs after on Conduit (500 warm-up and 1000
measured requests, H2). Neither application
has such a loop, so one that does will pay more. Only `OBSERVE` mode pays this.

Timing each step inside a real run showed that most of it is building the call context: finding
the calling frames and reading the request. Two changes brought PetClinic's median down in a short
500-request run (measured before session-end labelling was counted, so not comparable with the
figures above). Stopping the stack walk at `DispatcherServlet` took it from 442 µs to 302 µs, and
recognising PetClinic's own packages, which also fixed its call sites, took it to 271 µs. Caching
the context per handler method is the obvious next step.

## Limits

- One `EntityManagerFactory`, or a primary one. With several and no primary, fetchwise stays off.
- A prefetch reads the association right after the repository call, as EAGER would. If the app then
  writes rows of that association without updating the in-memory collection, lazy loading would see
  them and the prefetched collection doesn't.
- Single-column ids. `@ElementCollection` and collections of embeddables aren't prefetched.
- The waste estimate counts queries, not rows or bytes.
- Labels are about objects, not access paths: if the same collection is reached through another
  call in the same request, both calls see it as used.
- The report works out query counts from what got loaded; it does not read them from the database. An
  association the application loads with a query of its own is counted as a lazy load.
- A path counts as read only if at least half of its entities were loaded, so the report leaves out
  loads that touch a few entities of a long list.
- Repository calls in a loop are reported, but fetchwise never fixes them itself: no fetch plan can
  remove them. They are seen only in `OBSERVE` mode, and only inside an HTTP request or a transaction.
  A background job with neither has nothing to count them in.
- EAGER associations are reported only in `OBSERVE` mode, and only when they are mapped with annotations
  (`orm.xml` is not read). The extra statements of a call are shared out over its EAGER paths, parent first,
  so when several are loaded one by one the split between them is an estimate; their total is measured.
  The other modes never change them, because they are already loaded when the call returns.
- SQL without a repository is recognized by its text, in `OBSERVE` mode only. Queries with an `offset` are left out,
  because reading page by page is not a loop to fix. If a request also reads through repositories, associations loaded one by one on
  entities that came straight from the `EntityManager` are left out, so that nothing is reported twice.
- Each statement text is looked up once per request. If a repository ran it first, a later loop over the same text without a
  repository is missed.
- Queries that don't go through Hibernate, such as those of `JdbcTemplate`, are not seen.
- Two applications measured in detail and three more briefly are evidence, not proof.

## Adding it

fetchwise is [on Maven Central](https://central.sonatype.com/artifact/io.github.kiyotaka6433/fetchwise-spring-boot-starter).

```kotlin
implementation("io.github.kiyotaka6433:fetchwise-spring-boot-starter:0.3.0")
```

```xml
<dependency>
    <groupId>io.github.kiyotaka6433</groupId>
    <artifactId>fetchwise-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
```

The starter brings no dependencies of its own, so it can't change your Spring Boot or Hibernate
version. The application needs Spring Data JPA with Hibernate already; without them fetchwise stays off.

| Property | Default | Meaning |
|---|---|---|
| `fetchwise.enabled` | `true` | turn the starter off entirely |
| `fetchwise.mode` | `COUNTING_ENDPOINT` | `OFF`, `OBSERVE`, `STATIC`, `COUNTING`, `COUNTING_ENDPOINT`, `LEARNED` |
| `fetchwise.dashboard.enabled` | `false` | serve the page at `/fetchwise/` |
| `fetchwise.prove` | `false` | in `OBSERVE` mode, replay requests with N+1 queries to try the fixes |
| `fetchwise.exploration` | `0.05` | share of calls that hold back one owner to check that a prefetch is still needed |
| `fetchwise.confidence` | `1.0` | standard errors subtracted from the use rate before deciding |
| `fetchwise.min-observations` | `3` | labels needed before a path can be prefetched, or an N+1 logged in `OBSERVE` |
| `fetchwise.max-depth` | `2` | association path depth considered |
| `fetchwise.application-packages` | Boot's packages | where call sites are looked for |

The default mode is the per-endpoint counter, because on both apps it saved as much as the
learned model. Set `hibernate.default_batch_fetch_size` as well: fetchwise reads it and only
prefetches where batching alone would still cost more.

## Building and running

The page is a small React application in [`dashboard/`](dashboard). Its build is committed in the starter,
so you need Node only to change it: `npm ci`, then `npm run dev` next to an application on port 8080, and
`npm run build` when you are done. `./gradlew :petclinic:run` starts
PetClinic there with the page turned on.

The starter compiles for Java 17. The benchmark and its two apps need JDK 25 or newer, so the whole
build does too.

```powershell
./gradlew build
```

```powershell
./gradlew :bench:run --args="--app conduit --db h2"
```

See [`bench/README.md`](bench/README.md) for PostgreSQL runs and options.

The starter's tests also run on Java 17 against Spring Boot 3.5 in CI, with the classes that were
compiled for Spring Boot 4:

```powershell
./gradlew -Pboot3 :compat-boot3:test
```

## Layout

| Module | What it is |
|---|---|
| `starter` | the Spring Boot starter |
| `compat-boot3` | the starter's tests on Spring Boot 3.5 |
| `conduit` | [raeperd/realworld-springboot-java](https://github.com/raeperd/realworld-springboot-java) (MIT), vendored with LAZY mappings |
| `petclinic` | [spring-projects/spring-petclinic](https://github.com/spring-projects/spring-petclinic) (Apache 2.0), vendored with LAZY mappings |
| `bench` | runs either app under each policy and writes the results |

## Licence

MIT, see [`LICENSE`](LICENSE). The two vendored apps keep their own licences: `conduit` is MIT
([`conduit/LICENSE`](conduit/LICENSE)) and `petclinic` is Apache 2.0
([`petclinic/LICENSE.txt`](petclinic/LICENSE.txt)).

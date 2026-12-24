# fetchwise: design

## Why

Spring Data JPA apps usually pick one of two bad defaults for associations:

- **LAZY everywhere.** Code that loops over a list of entities and touches an association fires one query per entity (the N+1 problem).
- **EAGER, or a hand-written join fetch.** Every call loads the association, including the many calls that never read it.

Existing tools (Hypersistence Utils, spring-hibernate-query-utils, QueryAudit) *detect* N+1 with fixed rules and leave the fix to a human. AutoFetch (Ibrahim & Cook, ECOOP 2006) showed that a profiler could choose prefetches automatically by counting which associations each query's results ended up using. That work targeted Hibernate 3, and I'm not aware of anything comparable for current Hibernate.

fetchwise is a Spring Boot starter that does this for Hibernate 7. It watches what each repository call's results actually use and prefetches those associations on later calls. It compares a counting profiler (the AutoFetch idea) against a small online model that also sees request context, and the comparison is the point of the project.

## Goals

- Cut queries per request on real Spring Data apps without code changes, beyond what `hibernate.default_batch_fetch_size` already achieves.
- Never break semantics: no extra flushes, no change to which entities a query returns, no LazyInitializationException that wasn't there before.
- Measure honestly. Count queries deterministically, report latency only against PostgreSQL, and use a real third-party app with its own access patterns.

**Non-goals:** rewriting the user's queries, adding second-level caching (that's veloc's job), or supporting every exotic mapping (composite ids, inheritance with `@Any`, and so on).

**Anti-goals:** a model that "wins" only on a demo app whose access patterns were written to be learnable.

## How it works

```
repository call ──► interceptor ──► real query ──► roots (entity, Optional, List, Page, Slice)
                         │                              │
                         │  context: call site,         ├─ snapshot: which candidate paths are already loaded
                         │  endpoint, params, auth, N   ├─ decide per path: prefetch?  (predictor + cost rule)
                         │                              └─ prefetch: one id-IN join-fetch query per chosen path
                         ▼
                 session-end listener ──► labels: was each NOT-prefetched path loaded by the end? ──► predictor.update
```

1. **Hook.** A `BeanPostProcessor` adds a `RepositoryProxyPostProcessor` to every Spring Data repository factory, so each repository method goes through `RepositoryCallInterceptor`. Calls made when no session is bound to the thread (no transaction and no open-in-view) are skipped: their results can't lazy-load anything later anyway.
2. **Candidate paths.** These are association paths from the root entity's metamodel, up to depth 2 by default (`comments`, `comments.author`, `contents.tags` through an embeddable). Paths that are already loaded when the call returns (EAGER or join-fetched by the query) are ignored. A depth-2 path that only walks back along its parent's `mappedBy` (`books.author` from `Author`) is never a candidate: it reaches entities that are already loaded, so it would always look used.
3. **Context.** A call site is the application's repository interface and the method called on it, plus the first application frame on the stack, found with `StackWalker`. An application frame is one in Spring Boot's auto-configuration packages (or `fetchwise.application-packages`), never a proxy and never fetchwise itself. A list of framework prefixes is only the fallback. Prefixes alone were the first version, and they silently broke on PetClinic, whose code lives under `org.springframework.samples`: every call site lost its caller. The walk stops at `DispatcherServlet`, since nothing below it calls a repository from application code, and it never covers more than 256 frames. The request features are the endpoint pattern and HTTP method, the query-string parameter names and short values, whether the request was authenticated, a log₂ bucket of N (the number of roots), and the next two caller frames. Parameters come from the query string, never from `getParameterMap()`: for a form post that call reads the request body, which the app may still need. Clients choose parameter names, so at most 8 names of 32 characters are used, and the label tables stop taking new keys at 20,000. A key that doesn't fit has no labels, so its paths stay lazy.
4. **Decision rule** (shared by every predictor). Let `p` be the predicted probability that the path gets used, `L` the queries lazy loading would cost if it is used (divided by the batch size, if one is set), and `w` the waste cost of an unused prefetch (default 1 query). The interceptor prefetches when `p̂·L > 1 + (1−p̂)·w`, where `p̂` is a *pessimistic* estimate: `p` minus `fetchwise.confidence` (default 1) standard errors of a rate seen over the labels so far. It also waits for `fetchwise.min-observations` labels (default 3).

   `L` counts distinct loads, not owners. A collection costs one load per owner, but a to-one costs one per distinct target, because owners that share a target share its proxy: twenty books by one author need one load, not twenty.

   The pessimism is there because the two mistakes are not symmetric. A path left lazy keeps producing labels, so a wrong "don't prefetch" corrects itself. A prefetched path stops producing labels, except on exploration calls, so a wrong "prefetch" can persist. Large fan-outs make this sharp: at 60 owners the break-even rate is 2/61 ≈ 3 %, and a smoothed estimate stays above that for dozens of "unused" labels. The first benchmark runs, before this rule, fetched four times the rows LAZY did.

   A single owner can never justify prefetching on its own (`p·1 > 1 + …` never holds). But the path under it may: an article page loads one article, then all its comments, then each comment's author. So a depth-2 path whose parent was left lazy is decided as a **chain**: prefetching parent and child together saves the parent's loads plus the child's, `ceil(N/b) + ceil(m/b)`. Here `N` and `m` are distinct loads as above, and `m` is the mean seen on earlier calls. The chain costs one join query when the child is a to-one, and two queries when it is a collection, because Hibernate refuses to join-fetch two bags and two joined collections multiply rows.
5. **Prefetch.** It runs `select distinct e from E e left join fetch e.<path> where e.id in :ids`, in chunks of 500 ids, with `FlushMode.COMMIT` so it never triggers an early flush. The roots are already in the persistence context, so Hibernate fills their collections and proxies in place. A spike test confirmed this on Hibernate 7.4. One query per path avoids the cartesian blow-up and the in-memory pagination warning (HHH000104) that a multi-collection join fetch on a paged query causes. Depth-2 paths run after their parent, using the parent's loaded children as owners. A chain runs `select distinct o from E o left join fetch o.parent p left join fetch p.child where o.id in :ids` for a to-one child, or the parent's and then the child's query for a collection child.
6. **Labels.** Once a path is prefetched, there is no way to tell whether the code would have used it. So labels come only from paths that were *not* prefetched in that call: at session end, the path is "used" if it became loaded after the call returned. A fraction ε of calls (default 5 %) are checks: every path is prefetched for all of its owners but one, picked at random, and that one is labelled. If the application loads it, the path is still used, and finding out cost one query. Owners that share a to-one target are held back together, because they share its proxy. A chain loads its parent in full and holds back one of the path's own owners. Until 0.3.0 a check skipped the prefetch entirely and so paid for the whole N+1 again; on Conduit that was 1.1 of fetchwise's 5.2 statements per request. Labels are applied when the Hibernate `Session` ends, not at transaction commit, because with open-in-view on, the view layer is where lazy loads happen.

   "Loaded" does not say *who* loaded it. fetchwise's own prefetches initialize collections that other paths also reach. A user loaded as an article's favoriter may also be another article's author, so prefetching `userFavorited.followingUsers` made `author.followingUsers` look used, which got that prefetched in turn. Every collection and proxy a prefetch initialized is therefore kept in a per-session identity set. A label whose only evidence is one of those is skipped (`labelsSkipped` in the metrics) rather than counted as used.

   "Used" also means *most* owners, not any owner: the path counts as used when it was loaded for at least half of the owners it had. The decision rule values a used path at about one lazy load per owner, and a path touched for one owner out of twenty cost one load. The first version labelled on any owner, and Conduit showed why that is wrong. On `POST /articles/{slug}/favorite` the signed-in user's own favourites are loaded by the app, and that user is also one of the article's favoriters. So `Article.userFavorited.articleFavorited` looked used and got chain-prefetched for every favoriter. Filling those `HashSet<Article>`s then called `Article.hashCode()`, which reads the lazy `author`, and fired one select per article. On the first full H2 run, the endpoint-aware learners spent 23.6 statements per favourite, where the per-call-site counter spent 8.4 and LAZY 27.2.
7. **Predictors** (selected with `fetchwise.mode`):
   - `OBSERVE`: label only, never prefetch. The N+1 report (`FetchwiseReport`) is complete in this mode. It also counts repository calls repeated from one line of code (`RepeatedQueries`): per request, or per session outside one, only calls that ran SQL, and at least three. If the arguments differ, the callers above that line must be the same too, so a helper used once by three methods is no loop. If only the page differs, the code is reading page by page, which is fine. Arguments are compared by identity, and with `equals` only for JDK and Spring Data values, because an entity's `equals` may load associations.
   - `STATIC`: always prefetch a configured list of paths (the hand-written plan baseline).
   - `COUNTING`: a smoothed use rate per (call site, path), `(used + 2·prior) / (seen + 2)` with `prior` = 0.25. This is the AutoFetch idea.
   - `COUNTING_ENDPOINT`: the same, keyed on (call site, path, endpoint). This is a deliberately strong counting baseline.
   - `LEARNED`: online logistic regression over hashed features, each crossed with (call site, path), trained with AdaGrad and an L2 penalty, starting from the same prior. With only the bias feature it reduces to `COUNTING`, so any difference between the two comes from the context features. Its label count, which feeds the confidence bound, is kept per (call site, path, endpoint).

## Evaluation

- **Apps.** Two, chosen because their data access was written by other people for their own reasons.
  - **Conduit.** [raeperd/realworld-springboot-java](https://github.com/raeperd/realworld-springboot-java) (MIT, Spring Boot 4.1). It is vendored under `conduit/` with the changes listed in its README: open-in-view on (the Spring Boot default), associations switched to LAZY (the shipped EAGER plan comes back through `orm-eager.xml`), and three proxy-safety fixes that LAZY made necessary. The app itself does not depend on the starter. The `bench` module puts both on one classpath. Its access patterns come from its own code. For example, `ArticleService.getArticleBySlug` serves the article page, the comments endpoints and the favorite endpoints, and each of those reads different associations.
  - **PetClinic.** [spring-projects/spring-petclinic](https://github.com/spring-projects/spring-petclinic) (Apache 2.0), vendored under `petclinic/` with `Owner.pets`, `Pet.type`, `Pet.visits` and `Vet.specialties` switched to LAZY and the upstream plan kept in `petclinic-orm-eager.xml`. It is a different shape from Conduit: server-rendered Thymeleaf pages over a tree-shaped model, and its upstream configuration already tunes fetching by hand (EAGER plus `default_batch_fetch_size=16`). That configuration is the `SHIPPED` policy, a stronger baseline than Conduit's.
- **Workload.** A seeded generator per app. For Conduit it registers users, writes articles with tags, follows users, favorites articles and adds comments, then replays a request mix over the RealWorld API endpoints, with anonymous and authenticated requests. For PetClinic it inserts 400 owners with pets and visits, then replays front-desk traffic: list and search owners, open an owner, open the edit forms, book visits, view the vets. The *data* and the *mix* are authored. *Which associations each endpoint reads* is decided by the app's code.
- **Policies compared.**
  - as-shipped EAGER, restored through an `orm.xml` override
  - LAZY
  - LAZY + `default_batch_fetch_size=16`
  - STATIC (the paths the authors marked EAGER, prefetched on every `Article` result)
  - OBSERVE (labels only: the overhead baseline)
  - COUNTING, COUNTING_ENDPOINT and LEARNED on top of `default_batch_fetch_size=16`
  - COUNTING
  - COUNTING_ENDPOINT
  - LEARNED
- **Metrics:**
  - SQL statements per request, from Hibernate `Statistics` with one request in flight at a time, so the count is exact.
  - Entities and collections loaded per request, compared with LAZY (which loads only what is used) to measure over-fetching.
  - p50 and p95 latency on PostgreSQL in Docker.
  - Interceptor overhead in µs per call.
  - The learning curve over the request sequence.

## Decisions made without asking

- **Project name.** `fetchwise`.
- **Layout.** Gradle multi-project (`starter`, `conduit`, `petclinic`, `bench`), Spring Boot 4.1.2. The starter is Java 17 bytecode, so that applications on Spring Boot 3.5 can use it; `compat-boot3` runs its tests there against the classes compiled for Boot 4. The rest is Java 25.
- **No dependencies in the starter's POM.** A starter that brought its own Spring Data JPA could move an application to another Spring Boot version. It is compiled against Boot 4 and switches itself off where JPA or Hibernate is missing.
- **The report reuses the labels.** A path labelled used at session end is a lazy load that happened, so the report needs no second mechanism. It turns loaded values into queries with Hibernate's batch size and counts each value once per session, even when two calls returned its owner. It suggests an entity graph only where one is safe: not for a collection on a paged query before Hibernate 7.4 (it would page in memory; 7.4 limits in a subquery, and a test checks which one happens) and not for two collections on one path.
- **Confidence bound and chain prefetch.** Both were added after the first benchmark runs showed the problems described above. The fixture tests in `starter` cover both.
- **Default mode.** `COUNTING_ENDPOINT`, not `LEARNED`. On the benchmark apps the learned model made the same savings, and the counter has fewer moving parts. `LEARNED` stays available for apps where one call site behaves differently depending on its callers.
- **The model is pure Java** (no ONNX and no Python). The model is tiny and trains online, so a second runtime would add nothing.
- **Prefetch runs after the query.** Plans are applied as follow-up id-IN queries rather than by injecting entity graphs into Spring Data's query creation. This works the same for derived queries, `@Query` methods and paging.

- **Fixes are tried by replaying the request.** With `fetchwise.prove=true`, a request with N+1 queries is sent again over HTTP to the same port. A secret header, new at each start, marks it, and a thread-local `Trial` switches the fixes on for that thread. An entity graph is set as the same query hint that `@EntityGraph` sets, a batch size is set on the session, and a query to run once is answered from the first result.
- **What counts as proven.** The order is: unchanged, each plan, the best plan with one change left out at a time, unchanged again. If the two unchanged runs differ in queries or entities, nothing is proven. If only their responses differ, responses are not compared and the report says so. The best plan has the fewest queries, then the fewest changes, then the fewest entities.
- **A graph that did harm is turned down everywhere.** If a request changed or loaded too much with a graph as the only change besides queries run once, the report remembers its lists (or all its paths, if it has no list) for that repository method. Every other endpoint's proof and the advice of every finding are compared with that when they are read. Where a plan with a list did harm, the same plan is also tried with only the to-one associations.
- **A replay may only read.** A Hibernate `StatementInspector` refuses anything but a select while a trial runs, and remembers which normal requests wrote, so that those are never replayed. It cannot see SQL that doesn't go through Hibernate.
- **SQL without a repository is found from the stack.** The same inspector looks at each reading statement in `OBSERVE` mode. If a repository call comes before any application code, that call is already counted. Otherwise the frames of Hibernate tell a query from a lazy or an EAGER load.

## Known limits (stated up front)

- EAGER associations are loaded during the repository call, so nothing can be prefetched for them. In
  `OBSERVE` mode the statements a call runs beyond its own query (and a page's count query) are shared out
  over the root's EAGER paths, parent first, each taking at most one query per entity or batch it loaded.
  Only annotations are read, not `orm.xml`.
- A prefetch reads the association right after the repository call, as EAGER would. Lazy loading reads it at first use. If the code in between writes rows of that association without updating the in-memory collection, lazy loading would see them and the prefetched collection doesn't.
- A prefetch query that fails is logged and the call's result is returned, but inside a transaction JPA may already have marked it for rollback.
- One `EntityManagerFactory`, or a primary one. With several and no primary, fetchwise stays off.
- Single-column ids only. Collections of embeddables and `@ElementCollection` aren't prefetched.
- The waste estimate is in queries, not bytes or rows.
- Labels are about objects, not access paths. If the app reaches the same comment collection through a different call in the same request, the label for this call still says "used". Requiring most owners and the confidence bound keep rare cases like this from causing prefetches, but neither can tell them apart.
- A prefetch's cost is estimated as its own queries. Anything the loaded objects do while they are being put into collections is not counted: an entity whose `hashCode` reads a lazy association triggers that load when it goes into a `HashSet`. The benchmark's statement counts include these loads. The internal "prefetch statements" metric does not.
- N+1 over repository calls, rather than over associations, is reported in `OBSERVE` mode but never fixed. PetClinic's pet form runs `findPetTypes()` once per `<option>` (Thymeleaf asks the formatter whether each option is selected), and no fetch plan can remove that. Calls are grouped by request, because without a transaction or open-in-view each one has its own session. A Hibernate listener on every session (`hibernate.session.events.auto`, set in this mode only) tells which of them ran SQL. Calls with neither a request nor a transaction aren't seen.
- The call context is rebuilt on every repository call, and that is most of the 190 to 280 µs per request that labelling costs (median, H2). It could be cached per handler method.
- The chain fan-out `m` is a mean per call site. A call site whose fan-out varies widely gets one average decision.
- Results on two real apps are evidence, not proof.

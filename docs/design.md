# fetchwise: design

## Why

Spring Data JPA apps usually pick one of two bad defaults for associations:

- **LAZY everywhere.** Code that loops over a list of entities and touches an association fires one query per entity (the N+1 problem).
- **EAGER, or a hand-written join fetch.** Every call loads the association, including the many calls that never read it.

Existing tools (Hypersistence Utils, spring-hibernate-query-utils, QueryAudit) *detect* N+1 with fixed rules and leave the fix to a human. AutoFetch (Ibrahim & Cook, ECOOP 2006) showed that a profiler could choose prefetches automatically by counting which associations each query's results ended up using. That work targeted Hibernate 3, and nothing comparable exists for current Hibernate.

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
2. **Candidate paths.** These are association paths from the root entity's metamodel, up to depth 2 by default (`comments`, `comments.author`, `contents.tags` through an embeddable). Paths that are already loaded when the call returns (EAGER or join-fetched by the query) are ignored.
3. **Context.** A call site is the repository method plus the first application frame on the stack, found with `StackWalker` while skipping Spring, Hibernate, JDK and proxy frames. The request features are the endpoint pattern and HTTP method, the query parameter names and short values, whether the request was authenticated, a log₂ bucket of N (the number of roots), and the next two caller frames.
4. **Decision rule** (shared by every predictor). Let `p` be the predicted probability that the path gets used, `L` the queries lazy loading would cost if it is used (≈ N, or N / batch size), and `w` the waste cost of an unused prefetch (default 1 query). The interceptor prefetches when `p·L > 1 + (1−p)·w`. Single-row lookups (N = 1) never prefetch, because there is nothing to save.
5. **Prefetch.** It runs `select distinct e from E e left join fetch e.<path> where e.id in :ids`, in chunks of 500 ids, with `FlushMode.COMMIT` so it never triggers an early flush. The roots are already in the persistence context, so Hibernate fills their collections and proxies in place. A spike test confirmed this on Hibernate 7.4. One query per path avoids the cartesian blow-up and the in-memory pagination warning (HHH000104) that a multi-collection join fetch on a paged query causes. Depth-2 paths run after their parent, using the parent's loaded children as owners.
6. **Labels.** Once a path is prefetched, there is no way to tell whether the code would have used it. So labels come only from paths that were *not* prefetched in that call: at session end, the path is "used" if it became loaded after the call returned. A fraction ε of calls (default 5 %) skip prefetching entirely, so prefetched paths keep getting fresh labels. Labels are applied when the Hibernate `Session` ends, not at transaction commit, because with open-in-view on, the view layer is where lazy loads happen.
7. **Predictors** (selected with `fetchwise.mode`):
   - `OBSERVE`: label only, never prefetch.
   - `STATIC`: always prefetch a configured list of paths (the hand-written plan baseline).
   - `COUNTING`: a Beta(1,1)-smoothed use rate per (call site, path). This is the AutoFetch idea.
   - `COUNTING_ENDPOINT`: the same, keyed on (call site, path, endpoint). This is a deliberately strong counting baseline.
   - `LEARNED`: online logistic regression over hashed features, each crossed with (call site, path), trained with AdaGrad and an L2 penalty. With only the bias feature it reduces to `COUNTING`, so any difference between the two comes from the context features.

## Evaluation

- **App.** [raeperd/realworld-springboot-java](https://github.com/raeperd/realworld-springboot-java) (MIT, Spring Boot 4.1). It is vendored under `bench/conduit` with three changes, each listed in its README: open-in-view on (the Spring Boot default), associations switched to LAZY, and the starter added. Its access patterns come from its own code. For example, `ArticleService.getArticleBySlug` serves the article page, the comments endpoints and the favorite endpoints, and each of those reads different associations.
- **Workload.** A seeded generator registers users, writes articles with tags, follows users, favorites articles and adds comments. It then replays a request mix over the RealWorld API endpoints, with anonymous and authenticated requests. The *data* and the *mix* are authored. *Which associations each endpoint reads* is decided by the app's code.
- **Policies compared.**
  - as-shipped EAGER, restored through an `orm.xml` override
  - LAZY
  - LAZY + `default_batch_fetch_size=16`
  - STATIC (the paths the authors marked EAGER)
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
- **Layout.** Gradle multi-project (`starter`, `bench`, `bench:conduit`), Spring Boot 4.1.2, Java 25 bytecode, the same toolchain as veloc.
- **The model is pure Java** (no ONNX and no Python). The model is tiny and trains online, so a second runtime would add nothing.
- **Prefetch runs after the query.** Plans are applied as follow-up id-IN queries rather than by injecting entity graphs into Spring Data's query creation. This works the same for derived queries, `@Query` methods and paging.

## Known limits (stated up front)

- Single-column ids only. Collections of embeddables and `@ElementCollection` aren't prefetched.
- The waste estimate is in queries, not bytes.
- Results on one real app are evidence, not proof. A second app is the first follow-up.

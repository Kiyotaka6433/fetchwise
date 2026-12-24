# Changelog

## 0.4.0, 24 December 2026

- **It tries the fixes for you.** With `fetchwise.prove=true` in `OBSERVE` mode, a `GET` request that ran N+1 queries is sent
  to the application again with each fix switched on. The report and the page show the queries each one leaves, and turn
  down a fix that changes the response, loads many more entities or saves nothing.
- **Loops without a repository are reported**, as a new kind of finding, `REPEATED_SQL`: queries and `find` calls on the
  `EntityManager`, and associations loaded one by one on the entities they return. **`@FailOnNPlusOne` counts them
  too**, so a test that passed before can fail after the update. Loops in the test class itself still don't count.
- **Fixed: wrong advice for a list inside an embeddable on a paged query.** The report suggested an entity graph. With
  Hibernate 7.4 the page then came back with results missing. It now suggests a batch size.
- **Checking whether a prefetch is still needed costs one query instead of the whole N+1.** Now and then
  fetchwise has to find out if the application still reads what it loads ahead. It used to skip the
  prefetch for that request, which brought all its extra queries back. Now it holds back a single owner
  and watches that one.

## 0.3.0, 22 December 2026

- **A page that shows the report while the application runs.** Set `fetchwise.dashboard.enabled=true` and
  open `/fetchwise/`. It draws every query, lists the N+1 queries by endpoint with the fix for each, and
  shows how many queries would be left with the fixes you try. After a restart it shows which ones of the
  last run are gone and which endpoints have not been used yet. It is off by default and only for Spring
  MVC applications.

## 0.2.0, 22 December 2026

- **EAGER associations are reported.** Hibernate loads an EAGER association during the repository call,
  with one query per entity or batch when the call runs a query. `OBSERVE` mode now counts the statements
  of each call and reports those loads as a new kind of finding, `EAGER_ASSOCIATION`, with a fix. Before,
  an application mapped EAGER throughout could run dozens of queries per request while the report said it
  saw no N+1. On [spring-petclinic-rest](https://github.com/spring-petclinic/spring-petclinic-rest) it now
  names 11 patterns, such as 40 extra queries for the list of owners. Only annotations are read, not
  `orm.xml`.
- **`@FailOnNPlusOne` works in `@DataJpaTest`** with nothing else to import. EAGER findings count there even
  when the test calls the repository itself.
- **Fixed:** with `spring.main.lazy-initialization=true`, the report at shutdown was never printed.
- The README has results on three applications fetchwise had never seen, and on two new data seeds.

## 0.1.0, 21 December 2026

First release.

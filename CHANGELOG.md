# Changelog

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

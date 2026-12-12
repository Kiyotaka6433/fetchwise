# PetClinic (benchmark app)

This is [Spring PetClinic](https://github.com/spring-projects/spring-petclinic), vendored at
commit `1a87d29` under its Apache 2.0 licence (see `LICENSE.txt`). It is the second app the `bench`
module runs under each fetch policy, next to [Conduit](../conduit/README.md). Like Conduit, it does
not depend on fetchwise.

PetClinic is a different shape of app from Conduit. It renders HTML with Thymeleaf rather than
returning JSON. Its object graph is a tree (owner → pets → visits, pet → type) rather than a web of
users and articles. And its upstream code already tunes fetching by hand: four EAGER associations
plus `hibernate.default_batch_fetch_size=16`. That makes "the app as shipped" a strong baseline.

Only `src/main` is vendored. The MySQL profile, the build files and the tests are left out, and the
Gradle build is this repository's (`build.gradle.kts`, Spring Boot 4.1.2). Actuator is left out too,
because it would also turn on in the Conduit runs that share the classpath.

## Changes from upstream

The `petclinic:` commit makes these changes. Each code patch carries a comment.

1. **Associations are LAZY.** `Owner.pets`, `Pet.visits` and `Vet.specialties` were
   `FetchType.EAGER`. `Pet.type` was a plain `@ManyToOne`, which is EAGER by default. All four are
   LAZY here.
2. **The upstream plan is kept as `META-INF/petclinic-orm-eager.xml`.** Setting
   `spring.jpa.mapping-resources=META-INF/petclinic-orm-eager.xml` makes the four associations
   EAGER again. `PetClinicOrmEagerMappingTest` in `bench` checks the fetch timing Hibernate resolves
   for each, with and without the file.
3. **The batch size moved to the benchmark.** Upstream sets `default_batch_fetch_size=16`. Here the
   policies set it, so the benchmark can run EAGER with and without it. `SHIPPED` is
   upstream's fetch configuration; only open-in-view differs (next point).
4. **Open-in-view is on.** Upstream turned it off, which is fine while everything is EAGER. With
   LAZY mappings the Thymeleaf views read `owner.pets` and `pet.visits` while rendering, so the
   session has to stay open.
5. **The config is `petclinic.properties`, not `application.properties`.** Both apps share a
   classpath in `bench`, so the bench starts PetClinic with `--spring.config.name=petclinic`. The
   bench also excludes Spring Security's auto-configuration, which Conduit puts on the classpath.

## Things worth knowing when reading the results

- **`/vets.html` costs nothing after the first request.** `VetRepository.findAll` is `@Cacheable`,
  so the vet list is served from Caffeine. That is upstream behaviour, and it is kept.
- **The pet forms cost 8 or 9 statements under every policy.** The type `<select>` asks
  `PetTypeFormatter.parse` whether each option is the selected one, and `parse` runs
  `findPetTypes()` again every time. Six pet types make six queries. That is an N+1 over repository
  calls, not over an association, so no fetch plan can remove it.
- **Owner pages read everything.** The owner page shows every pet with its type and every visit.
  The list and search pages show each owner's pet names. So on PetClinic the useful paths are
  mostly *always* used. The test there is whether fetchwise gets close to the hand-tuned plan
  without its over-fetching on the edit pages, which read none of them.

# Conduit (benchmark app)

This is the [RealWorld](https://github.com/gothinkster/realworld) "Conduit" backend from
[raeperd/realworld-springboot-java](https://github.com/raeperd/realworld-springboot-java), vendored
at commit `c3db513` under its MIT licence (see `LICENSE`). It is the app the `bench` module runs
under each fetch policy. It does not depend on fetchwise; the `bench` module puts both on one
classpath.

The app was picked because its data access was written by someone else, for its own reasons. Its
controllers and services are unchanged, so every lazy load in the benchmark is one the app's own
code asks for.

## Changes from upstream

The `conduit:` commits make these changes, and each code patch carries a comment saying why.

1. **Associations are LAZY.** `Article.author`, `Article.userFavorited`, `ArticleContents.tags`,
   `Comment.article` and `Comment.author` were EAGER upstream. They are LAZY here, so that every
   policy starts from the same point and the difference is what the policy fetches.
2. **The upstream EAGER plan is kept as `META-INF/orm-eager.xml`.** Setting
   `spring.jpa.mapping-resources=META-INF/orm-eager.xml` puts those five associations back to
   EAGER without touching the code. The benchmark's `EAGER` policy is the app's shipped
   fetch plan; only open-in-view differs (next point).
3. **Open-in-view is on** (`spring.jpa.open-in-view=true`), the Spring Boot default. Upstream
   turned it off. With it off, the LAZY app would throw `LazyInitializationException` while
   writing responses.
4. **Proxy-safe identity.** Going LAZY exposed three places that read another entity's fields
   directly, which fails on a Hibernate proxy (its fields are never filled in):
   - `User.equals` compared `email` fields directly. It now uses `instanceof` and `getEmail()`, so
     a proxy equals its loaded entity. Upstream's `delete_comment` test fails without this.
   - `Article.equals` did the same with `author` and `contents`.
   - `User.viewProfile` read `user.profile` from a possibly proxied user, which threw a
     `NullPointerException`.

   These are real bugs in the upstream code. They are invisible while everything is EAGER,
   because nothing is ever a proxy.

## API notes for the benchmark

- No `/api` prefix: `/users`, `/users/login`, `/user`, `/articles`, `/profiles/{username}`, `/tags`.
- Auth header: `Authorization: Token <jwt>`.
- Paging is `limit` and `offset`, where `offset` is a page number, not a row offset.
- `GET /articles/feed` returns the signed-in user's *favorited* articles (upstream behaviour).
- `ArticleService.getArticleBySlug` is shared by the article page, the comment list, favourite
  and comment creation. That makes it the main test of whether a policy can tell endpoints
  apart.

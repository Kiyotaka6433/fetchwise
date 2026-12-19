# The N+1 fix that loads your whole table (until Hibernate 7.4)

A page shows 20 customers and how many purchases each has made. The code is ordinary Spring Data:

```java
Slice<Customer> findByNameStartingWith(String name, Pageable page);
```

The log shows 21 queries: one for the customers, then one per customer for the purchases. That is the N+1 problem, and the
usual answer takes one line:

```java
@EntityGraph(attributePaths = "purchases")
Slice<Customer> findByNameStartingWith(String name, Pageable page);
```

One query instead of 21. Done?

It depends on your Hibernate version, and the difference is large. I measured it with 10,000 customers who have 5
purchases each, for one page of 20:

| | Queries | Objects loaded |
|---|---|---|
| Lazy loading | 21 | 121 |
| Entity graph, before Hibernate 7.4 | **1** | **60,000** |
| Entity graph, Hibernate 7.4 and later | 1 | 126 |
| Lazy loading with batch size 20, any version | 2 | 121 |

(It is 121 and not 120 because Spring Data reads one customer more, to know whether there is a next page.)

I measured all rows on Hibernate 7.4.13 with H2. For the second one I switched the old behaviour back on with the query hint
that Hibernate provides for it, `org.hibernate.limitInMemory`.

In the second row, the "fix" reads all customers and all purchases to show 20 of them. It looks perfect in the query log.

## Why

The graph turns the query into a join, and a join returns one row per purchase. The database can only limit *rows*, and 20
rows are 4 customers here, not 20.

So Hibernate used to leave the limit out, read everything, and cut the page in Java. It did warn you, with a line in the
log that is easy to miss: `firstResult/maxResults specified with collection fetch; applying in memory`.

Hibernate 7.4 [solved this](https://github.com/hibernate/hibernate-orm/blob/7.4/whats-new.adoc#limits-and-fetch-joins). It
limits the customers in a subquery and joins the purchases to the result:

```sql
select ... from (select id, name from customer where name like ? order by id offset ? rows fetch first ? rows only) c
left join purchase p on c.id = p.customer_id order by c.id
```

The notes say it works on all supported databases except Sybase ASE.

## Which one do you have?

Spring Boot chooses the Hibernate version for you. 3.5 comes with 6.6, so it has the problem. 4.1 comes with 7.4, so it
does not. To see for yourself: `./gradlew dependencies | grep hibernate-core`, or `mvn dependency:tree`.

To make the old behaviour fail instead of warn:

```properties
spring.jpa.properties.hibernate.query.fail_on_pagination_over_collection_fetch=true
```

I would set that in tests in any project before 7.4.

## What to do before 7.4

One property fixes the page, and most other N+1 queries in the application with it:

```properties
spring.jpa.properties.hibernate.default_batch_fetch_size=20
```

The first time the code reads the purchases of one customer, Hibernate loads them for up to 20 customers at once. The page
takes two queries, and the limit stays in SQL. On the two open-source applications I test with, this one property removed
77 % and 37 % of all statements.

Entity graphs are still right before 7.4 for a single object (`customer` of a purchase), and for lists on a query that has
no limit.

## How I found out

I maintain [fetchwise](https://github.com/Kiyotaka6433/fetchwise), which watches a running Spring Boot application, lists its
N+1 queries and suggests a fix for each. It told everybody to avoid entity graphs on paged queries. I wrote the small
test above to show why, and the test disagreed: 126 objects, not 60,000. My advice had been outdated since 7.4.

Now fetchwise checks the version. And its tests check what Hibernate really does, on both 6.6 and 7.4, instead of what I
remember about it.

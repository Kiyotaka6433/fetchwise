# Statements per request, by page

600 measured requests per setting, seed 7, H2, fetchwise 0.1.0. A page's figure is the average of up to ten requests to it.

## spring-boot-blog-app

| Page | Requests | Without fetchwise | Batch size 16 | fetchwise |
|---|---:|---:|---:|---:|
| `/?page` | 375 | 13.0 | 4.0 | 4.0 |
| `/note?page` | 225 | 4.0 | 4.0 | 4.0 |
| **All** | 600 | 9.59 | 4.00 | 4.22 |

## twitter-backend-java

| Page | Requests | Without fetchwise | Batch size 16 | fetchwise |
|---|---:|---:|---:|---:|
| `/v1/hashtags/cache/posts` | 10 | 7.0 | 11.0 | 7.0 |
| `/v1/hashtags/java/posts` | 15 | 7.0 | 11.0 | 7.0 |
| `/v1/hashtags/jpa/posts` | 20 | 7.0 | 11.0 | 7.0 |
| `/v1/hashtags/redis/posts` | 20 | 7.0 | 11.0 | 7.0 |
| `/v1/hashtags/spring/posts` | 17 | 7.0 | 11.0 | 7.0 |
| `/v1/hashtags/sql/posts` | 16 | 7.0 | 11.0 | 7.0 |
| `/v1/posts/{id}` | 82 | 4.0 | 4.0 | 4.0 |
| `/v1/posts/{id}/replies` | 74 | 4.4 | 4.4 | 4.4 |
| `/v1/posts?page` | 214 | 5.0 | 8.0 | 5.0 |
| `/v1/search/posts?q` | 30 | 5.0 | 8.0 | 5.0 |
| `/v1/users/{id}/followers` | 54 | 3.0 | 3.0 | 3.0 |
| `/v1/users/{id}/followings` | 48 | 3.0 | 3.0 | 3.0 |
| **All** | 600 | 4.79 | 6.66 | 4.79 |

## spring-petclinic-rest

| Page | Requests | Without fetchwise | Batch size 16 | fetchwise |
|---|---:|---:|---:|---:|
| `/petclinic/api/owners` | 69 | 71.0 | 6.0 | 71.0 |
| `/petclinic/api/owners/{id}` | 183 | 6.1 | 3.0 | 6.1 |
| `/petclinic/api/owners?lastName` | 112 | 37.5 | 4.4 | 37.5 |
| `/petclinic/api/pets` | 40 | 71.0 | 6.0 | 71.0 |
| `/petclinic/api/v2/owners?page&size` | 98 | 22.0 | 4.0 | 22.0 |
| `/petclinic/api/v2/pets?page&size` | 26 | 15.0 | 3.0 | 15.0 |
| `/petclinic/api/vets` | 53 | 7.0 | 2.0 | 7.0 |
| `/petclinic/api/visits` | 19 | 178.0 | 13.0 | 178.0 |
| **All** | 600 | 32.13 | 4.18 | 32.13 |

## spring-petclinic-rest, associations LAZY and open-in-view on

| Page | Requests | Without fetchwise | Batch size 16 | fetchwise |
|---|---:|---:|---:|---:|
| `/petclinic/api/owners` | 69 | 245.0 | 20.0 | 4.0 |
| `/petclinic/api/owners/{id}` | 183 | 6.1 | 3.0 | 3.4 |
| `/petclinic/api/owners?lastName` | 112 | 37.5 | 4.4 | 6.4 |
| `/petclinic/api/pets` | 40 | 175.0 | 13.0 | 37.4 |
| `/petclinic/api/v2/owners?page&size` | 98 | 73.6 | 8.6 | 5.0 |
| `/petclinic/api/v2/pets?page&size` | 26 | 28.0 | 5.0 | 6.4 |
| `/petclinic/api/vets` | 53 | 7.0 | 2.0 | 2.5 |
| `/petclinic/api/visits` | 19 | 1.0 | 1.0 | 1.0 |
| **All** | 600 | 62.51 | 6.72 | 6.22 |

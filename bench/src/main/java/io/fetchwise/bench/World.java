package io.fetchwise.bench;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import javax.sql.DataSource;

/**
 * The data set, generated from a seed so every policy sees exactly the same rows. Users sign up
 * over HTTP (for real password hashes and tokens); everything else is inserted with JDBC so seeding
 * neither takes long nor trains the predictors before the measured phases start.
 */
final class World {

    static final int USERS = 60;
    static final int ARTICLES_PER_USER = 5;
    static final int TAGS = 25;
    static final int FAVORITES_PER_USER = 20;
    static final int FOLLOWS_PER_USER = 8;
    static final int MAX_COMMENTS = 12;

    /** Seeded rows use ids far above the identity start (1000), so rows the workload inserts never collide. */
    static final long COMMENT_ID_BASE = 1_000_000;
    static final Instant EPOCH = Instant.parse("2026-01-01T00:00:00Z");

    final List<String> usernames = new ArrayList<>();
    final List<String> tokens = new ArrayList<>();
    final List<Long> userIds = new ArrayList<>();
    final List<String> slugs = new ArrayList<>();
    final List<String> tags = new ArrayList<>();

    private final Random random;
    final Zipf articlePopularity;
    final Zipf tagPopularity;
    final Zipf userPopularity;

    World(long seed) {
        this.random = new Random(seed);
        for (int u = 0; u < USERS; u++) {
            usernames.add("user" + u);
        }
        for (int t = 0; t < TAGS; t++) {
            tags.add("tag" + t);
        }
        for (int a = 0; a < USERS * ARTICLES_PER_USER; a++) {
            slugs.add("post-" + a);
        }
        articlePopularity = new Zipf(slugs.size(), 1.0);
        tagPopularity = new Zipf(TAGS, 1.0);
        userPopularity = new Zipf(USERS, 0.8);
    }

    /** Signs every user up; the app's identity column assigns ids 1000, 1001, ... in order. */
    void signUp(Client client) {
        for (String name : usernames) {
            String body = "{\"user\":{\"email\":\"" + name + "@bench.test\",\"username\":\"" + name
                    + "\",\"password\":\"pw-" + name + "\"}}";
            Client.Response r = client.send("POST", "/users", body, null);
            if (r.status() != 200) {
                throw new IllegalStateException("sign-up failed: " + r.status() + " " + r.body());
            }
            tokens.add(Client.stringField(r.body(), "token"));
        }
    }

    void insert(DataSource dataSource) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ids = c.prepareStatement("select id from users order by id")) {
                var rs = ids.executeQuery();
                while (rs.next()) {
                    userIds.add(rs.getLong(1));
                }
            }
            if (userIds.size() != USERS) {
                throw new IllegalStateException("expected " + USERS + " users, found " + userIds.size());
            }
            try (PreparedStatement ps = c.prepareStatement("insert into tags (id, tag_value) values (?, ?)")) {
                for (int t = 0; t < TAGS; t++) {
                    ps.setLong(1, 1000 + t);
                    ps.setString(2, tags.get(t));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement article = c.prepareStatement("insert into articles (id, author_id, title, slug,"
                    + " description, body, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)");
                 PreparedStatement tag = c.prepareStatement(
                         "insert into articles_tags (article_id, tag_id) values (?, ?)")) {
                for (int a = 0; a < slugs.size(); a++) {
                    Timestamp at = Timestamp.from(EPOCH.plusSeconds(60L * a));
                    article.setLong(1, 1000 + a);
                    article.setLong(2, userIds.get(a % USERS));
                    article.setString(3, "Post " + a);
                    article.setString(4, slugs.get(a));
                    article.setString(5, "About post " + a);
                    article.setString(6, "Body of post " + a + ". ".repeat(20));
                    article.setTimestamp(7, at);
                    article.setTimestamp(8, at);
                    article.addBatch();
                    Set<Integer> chosen = new LinkedHashSet<>();
                    int n = 1 + random.nextInt(4);
                    while (chosen.size() < n) {
                        chosen.add(tagPopularity.sample(random));
                    }
                    for (int t : chosen) {
                        tag.setLong(1, 1000 + a);
                        tag.setLong(2, 1000 + t);
                        tag.addBatch();
                    }
                }
                article.executeBatch();
                tag.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "insert into article_favorites (article_id, user_id) values (?, ?)")) {
                for (int u = 0; u < USERS; u++) {
                    Set<Integer> chosen = new LinkedHashSet<>();
                    while (chosen.size() < FAVORITES_PER_USER) {
                        chosen.add(articlePopularity.sample(random));
                    }
                    for (int a : chosen) {
                        ps.setLong(1, 1000 + a);
                        ps.setLong(2, userIds.get(u));
                        ps.addBatch();
                    }
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "insert into user_followings (follower_id, followee_id) values (?, ?)")) {
                for (int u = 0; u < USERS; u++) {
                    Set<Integer> chosen = new LinkedHashSet<>();
                    while (chosen.size() < FOLLOWS_PER_USER) {
                        int other = userPopularity.sample(random);
                        if (other != u) {
                            chosen.add(other);
                        }
                    }
                    for (int o : chosen) {
                        ps.setLong(1, userIds.get(u));
                        ps.setLong(2, userIds.get(o));
                        ps.addBatch();
                    }
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement("insert into comments (id, author_id, article_id, body,"
                    + " created_at, updated_at) values (?, ?, ?, ?, ?, ?)")) {
                long id = COMMENT_ID_BASE;
                for (int a = 0; a < slugs.size(); a++) {
                    // Popular articles collect more comments.
                    int n = a < 30 ? 3 + random.nextInt(MAX_COMMENTS - 2) : random.nextInt(5);
                    for (int k = 0; k < n; k++) {
                        Timestamp at = Timestamp.from(EPOCH.plusSeconds(60L * a + k + 1));
                        ps.setLong(1, id++);
                        ps.setLong(2, userIds.get(random.nextInt(USERS)));
                        ps.setLong(3, 1000 + a);
                        ps.setString(4, "Comment " + k + " on post " + a);
                        ps.setTimestamp(5, at);
                        ps.setTimestamp(6, at);
                        ps.addBatch();
                    }
                }
                ps.executeBatch();
            }
            c.commit();
        }
    }

    /** Zipf-distributed ranks 0..n-1 by inverse CDF over precomputed weights. */
    static final class Zipf {
        private final double[] cdf;

        Zipf(int n, double s) {
            cdf = new double[n];
            double sum = 0;
            for (int i = 0; i < n; i++) {
                sum += 1 / Math.pow(i + 1, s);
                cdf[i] = sum;
            }
            for (int i = 0; i < n; i++) {
                cdf[i] /= sum;
            }
        }

        int sample(Random random) {
            double x = random.nextDouble();
            int lo = 0;
            int hi = cdf.length - 1;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (cdf[mid] < x) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            return lo;
        }
    }
}

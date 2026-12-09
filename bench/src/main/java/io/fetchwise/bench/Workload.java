package io.fetchwise.bench;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The request mix: what a RealWorld front end sends while people browse. An article page fetches
 * the article and its comments as two requests, so both groups get the same weight. Writes are a
 * small share. The sequence depends only on the seed, never on responses, so every policy replays
 * exactly the same requests.
 */
final class Workload {

    record Request(String group, String method, String path, String body, String token) {
    }

    enum Group {
        HOME("GET /articles", 22),
        FEED("GET /articles/feed", 8),
        BY_TAG("GET /articles?tag", 8),
        BY_AUTHOR("GET /articles?author", 6),
        FAVORITED_BY("GET /articles?favorited", 4),
        ARTICLE("GET /articles/{slug}", 18),
        COMMENTS("GET /articles/{slug}/comments", 18),
        PROFILE("GET /profiles/{name}", 6),
        TAGS("GET /tags", 3),
        FAVORITE("POST /articles/{slug}/favorite", 4),
        UNFAVORITE("DELETE /articles/{slug}/favorite", 1),
        COMMENT("POST /articles/{slug}/comments", 2);

        final String label;
        final int weight;

        Group(String label, int weight) {
            this.label = label;
            this.weight = weight;
        }
    }

    private final World world;
    private final Random random;
    private final int totalWeight;
    private int comments;

    Workload(World world, long seed) {
        this.world = world;
        this.random = new Random(seed);
        int sum = 0;
        for (Group g : Group.values()) {
            sum += g.weight;
        }
        this.totalWeight = sum;
    }

    List<Request> next(int n) {
        List<Request> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(next());
        }
        return out;
    }

    private Request next() {
        int x = random.nextInt(totalWeight);
        Group group = null;
        for (Group g : Group.values()) {
            x -= g.weight;
            if (x < 0) {
                group = g;
                break;
            }
        }
        boolean signedIn = random.nextBoolean();
        String token = world.tokens.get(world.userPopularity.sample(random));
        String slug = world.slugs.get(world.articlePopularity.sample(random));
        String user = world.usernames.get(world.userPopularity.sample(random));
        String tag = world.tags.get(world.tagPopularity.sample(random));
        int page = random.nextDouble() < 0.7 ? 0 : 1 + random.nextInt(4);
        return switch (group) {
            case HOME -> get(group, "/articles?limit=20&offset=" + page, signedIn ? token : null);
            case FEED -> get(group, "/articles/feed?limit=10&offset=0", token);
            case BY_TAG -> get(group, "/articles?tag=" + tag + "&limit=20&offset=0", signedIn ? token : null);
            case BY_AUTHOR -> get(group, "/articles?author=" + user + "&limit=20&offset=0", signedIn ? token : null);
            case FAVORITED_BY -> get(group, "/articles?favorited=" + user + "&limit=20&offset=0",
                    signedIn ? token : null);
            case ARTICLE -> get(group, "/articles/" + slug, signedIn ? token : null);
            case COMMENTS -> get(group, "/articles/" + slug + "/comments", signedIn ? token : null);
            case PROFILE -> get(group, "/profiles/" + user, signedIn ? token : null);
            case TAGS -> get(group, "/tags", null);
            case FAVORITE -> new Request(group.label, "POST", "/articles/" + slug + "/favorite", null, token);
            case UNFAVORITE -> new Request(group.label, "DELETE", "/articles/" + slug + "/favorite", null, token);
            case COMMENT -> new Request(group.label, "POST", "/articles/" + slug + "/comments",
                    "{\"comment\":{\"body\":\"Bench comment " + (comments++) + "\"}}", token);
        };
    }

    private static Request get(Group group, String path, String token) {
        return new Request(group.label, "GET", path, null, token);
    }
}

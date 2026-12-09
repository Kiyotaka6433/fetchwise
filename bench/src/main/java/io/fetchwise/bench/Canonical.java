package io.fetchwise.bench;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import tools.jackson.databind.json.JsonMapper;

/**
 * A digest of a response body that ignores what legitimately differs between runs: timestamps
 * and tokens, and the order of JSON arrays (the app builds several of them from hash sets whose
 * order depends on those timestamps). Two policies that return the same data get the same digest.
 */
final class Canonical {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final Set<String> IGNORED = Set.of("createdAt", "updatedAt", "token");

    static String digest(String body) {
        Object canonical;
        try {
            canonical = canon(MAPPER.readValue(body, Object.class));
        } catch (RuntimeException notJson) {
            canonical = body;
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(String.valueOf(canonical).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object canon(Object o) {
        if (o instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((k, v) -> {
                if (!IGNORED.contains(String.valueOf(k))) {
                    sorted.put(String.valueOf(k), canon(v));
                }
            });
            return sorted;
        }
        if (o instanceof List<?> list) {
            return list.stream().map(x -> String.valueOf(canon(x))).sorted().toList();
        }
        return o;
    }
}

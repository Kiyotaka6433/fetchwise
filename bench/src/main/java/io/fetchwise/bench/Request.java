package io.fetchwise.bench;

/**
 * One HTTP request of a workload.
 *
 * @param group       the endpoint it belongs to in the report, e.g. {@code GET /articles/{slug}}
 * @param contentType of {@code body}, or null when there is no body
 * @param token       Conduit's auth token, or null
 */
record Request(String group, String method, String path, String body, String contentType, String token) {

    static Request get(String group, String path, String token) {
        return new Request(group, "GET", path, null, null, token);
    }
}

package io.fetchwise.context;

import java.util.List;

/**
 * What the interceptor knows about one repository call when it decides what to prefetch.
 *
 * @param callSite repository method plus the first application frame that called it
 * @param endpoint HTTP method and matched route, or {@code none} outside a web request
 * @param features hashed into the learned model; each is crossed with (call site, path)
 */
public record CallContext(String callSite, String endpoint, List<String> features) {
}

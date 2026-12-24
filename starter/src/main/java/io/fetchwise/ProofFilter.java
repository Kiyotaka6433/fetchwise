package io.fetchwise;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/** Hands a request with N+1 queries to the {@link Prover}, and switches the fixes on in the replays. */
final class ProofFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;

    static final String HEADER = "X-Fetchwise-Trial";

    /** The client sets the first ones itself; the others would get a different response. */
    private static final Set<String> LEFT_OUT = Set.of("host", "connection", "content-length", "expect", "upgrade",
            "transfer-encoding", "te", "trailer", "keep-alive", "http2-settings", "accept-encoding", "range",
            "if-none-match", "if-modified-since", "if-match", "if-unmodified-since", "if-range",
            HEADER.toLowerCase(Locale.ROOT));

    private final transient Prover prover;
    /** Whether a request came to a port that a replay can reach. */
    private final transient Predicate<HttpServletRequest> reachable;

    ProofFilter(Prover prover, Predicate<HttpServletRequest> reachable) {
        this.prover = prover;
        this.reachable = reachable;
    }

    @Override
    protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request.getDispatcherType() != DispatcherType.REQUEST) {
            chain.doFilter(request, response);
            return;
        }
        String header = request.getHeader(HEADER);
        Trial trial = header == null ? null : prover.trialFor(header);
        if (trial != null) {
            trial.start();
            try {
                chain.doFilter(request, response);
            } finally {
                Trial.stop();
                trial.end();
            }
            return;
        }
        if (!request.getMethod().equals("GET")) {
            chain.doFilter(request, response);
            return;
        }
        Watch watch = Watch.start();
        try {
            chain.doFilter(request, response);
        } finally {
            Watch.stop();
        }
        if (response.getStatus() == 200 && !request.isAsyncStarted() && prover.wants(watch) && reachable.test(request)) {
            prover.offer(sample(request), watch);
        }
    }

    private static Prover.Sample sample(HttpServletRequest request) {
        Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String name : Collections.list(request.getHeaderNames())) {
            if (!LEFT_OUT.contains(name.toLowerCase(Locale.ROOT))) {
                headers.put(name, Collections.list(request.getHeaders(name)));
            }
        }
        String query = request.getQueryString();
        return new Prover.Sample(request.getRequestURI() + (query == null ? "" : "?" + query), headers,
                request.getLocalAddr(), request.getLocalPort());
    }
}

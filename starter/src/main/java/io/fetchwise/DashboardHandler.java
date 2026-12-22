package io.fetchwise;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.web.HttpRequestHandler;

/** Serves the page, its two files and the report as JSON. It never changes anything. */
final class DashboardHandler implements HttpRequestHandler {

    /**
     * The only files that can be asked for. They are not under {@code static/} or
     * {@code META-INF/resources/}, where Spring Boot would serve them with the page turned off.
     */
    private static final Map<String, String> FILES = Map.of(
            "index.html", "text/html;charset=UTF-8",
            "app.js", "text/javascript;charset=UTF-8",
            "app.css", "text/css;charset=UTF-8",
            "app.woff2", "font/woff2");

    private final FetchwiseReport report;
    private final FetchwiseProperties.Mode mode;
    /** Its base package. Applications on one address share the browser's storage, so the page has to tell them apart. */
    private final String application;
    private final long startedAt = System.currentTimeMillis();

    DashboardHandler(FetchwiseReport report, FetchwiseProperties.Mode mode, String application) {
        this.report = report;
        this.application = application;
        this.mode = mode;
    }

    @Override
    public void handleRequest(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String uri = request.getRequestURI();
        if (uri.endsWith("/fetchwise")) {
            response.sendRedirect("fetchwise/"); // relative, so it can only lead back here
            return;
        }
        if (!request.getMethod().equals("GET") && !request.getMethod().equals("HEAD")) {
            response.setHeader("Allow", "GET, HEAD");
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        int start = uri.lastIndexOf("/fetchwise/") + "/fetchwise/".length();
        String name = start == uri.length() ? "index.html" : uri.substring(start);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        if (name.equals("report.json")) {
            send(response, "application/json;charset=UTF-8",
                    ReportJson.write(report, mode, startedAt, application).getBytes(StandardCharsets.UTF_8));
        } else if (FILES.containsKey(name)) {
            response.setHeader("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self';"
                    + " connect-src 'self'; img-src data:; font-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
            try (InputStream file = DashboardHandler.class.getResourceAsStream("dashboard/" + name)) {
                if (file == null) {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND);
                } else {
                    send(response, FILES.get(name), file.readAllBytes());
                }
            }
        } else {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
        }
    }

    private static void send(HttpServletResponse response, String type, byte[] body) throws IOException {
        response.setContentType(type);
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }
}

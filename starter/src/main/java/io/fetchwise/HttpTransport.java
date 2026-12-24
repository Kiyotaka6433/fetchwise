package io.fetchwise;

import io.fetchwise.Prover.Response;
import io.fetchwise.Prover.Sample;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;

/**
 * Sends a replay to the address and port the request came in on, and nowhere else: it follows no redirect and
 * uses no proxy, because the request carries the user's cookies.
 */
final class HttpTransport implements Prover.Transport {

    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Override
    public Response send(Sample sample, String header, String value) throws IOException, InterruptedException {
        String host = sample.host().contains(":") ? "[" + sample.host().replaceFirst("%.*", "") + "]" : sample.host();
        HttpRequest.Builder request = HttpRequest
                .newBuilder(URI.create("http://" + host + ":" + sample.port() + sample.uri()))
                .timeout(Duration.ofSeconds(30));
        sample.headers().forEach((name, values) -> values.forEach(v -> request.header(name, v)));
        var response = client.send(request.setHeader(header, value).build(), BodyHandlers.ofByteArray());
        return new Response(response.statusCode(), response.body());
    }
}

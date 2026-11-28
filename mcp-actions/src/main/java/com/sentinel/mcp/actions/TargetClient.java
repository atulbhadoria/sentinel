package com.sentinel.mcp.actions;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Calls a target's admin endpoints. Non-2xx answers are returned, not thrown, so they are audited as failures. */
public class TargetClient {

    private final RestClient http;
    private final String adminToken;

    public TargetClient(RestClient.Builder builder) {
        this(builder, null);
    }

    public TargetClient(RestClient.Builder builder, String adminToken) {
        this.adminToken = adminToken;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.http = builder.requestFactory(factory).build();
    }

    public TargetResponse post(URI url, Map<String, Object> body) {
        return http.post().uri(url).contentType(MediaType.APPLICATION_JSON)
                .headers(h -> {
                    if (adminToken != null && !adminToken.isBlank()) {
                        h.set("X-Admin-Token", adminToken);
                    }
                })
                .body(body)
                .exchange((request, response) -> new TargetResponse(response.getStatusCode().value(),
                        new String(response.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
    }
}

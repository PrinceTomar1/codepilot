package com.codepilot.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The ai-service has no private network on some hosts (e.g. Render's free tier), so every client
 * the backend uses to call it must carry the shared X-Internal-Token -- including the streaming
 * one, which is built separately. Checked against a real local HTTP server.
 */
class WebClientConfigTest {

    private final WebClientConfig config = new WebClientConfig();
    private final List<String> receivedTokens = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String token = exchange.getRequestHeaders().getFirst(WebClientConfig.INTERNAL_TOKEN_HEADER);
            receivedTokens.add(token == null ? "<none>" : token);
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private void call(WebClient client) {
        client.get().uri("/query").retrieve().toBodilessEntity().block(Duration.ofSeconds(5));
    }

    @Test
    void allAiServiceClientsSendTheInternalTokenWhenConfigured() {
        call(config.aiServiceWebClient(baseUrl, "s3cret"));
        call(config.aiServiceIndexWebClient(baseUrl, "s3cret"));
        call(config.aiServiceReviewWebClient(baseUrl, "s3cret"));
        call(config.aiServiceStreamWebClient(baseUrl, "s3cret"));

        assertThat(receivedTokens).containsExactly("s3cret", "s3cret", "s3cret", "s3cret");
    }

    @Test
    void noHeaderWhenNoTokenIsConfigured() {
        call(config.aiServiceWebClient(baseUrl, ""));
        call(config.aiServiceIndexWebClient(baseUrl, null));
        call(config.aiServiceReviewWebClient(baseUrl, null));
        call(config.aiServiceStreamWebClient(baseUrl, "  "));

        assertThat(receivedTokens).containsExactly("<none>", "<none>", "<none>", "<none>");
    }
}

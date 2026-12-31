package com.codepilot.config;

import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.handler.timeout.WriteTimeoutHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.util.concurrent.TimeUnit;

@Configuration
public class WebClientConfig {

    /** LLM calls on the Python side can be slow, so a generous 60s timeout is used. */
    private static final int TIMEOUT_MS = 60_000;

    // PR review runs 4 agents concurrently plus a summarizer -- real-world LLM latency variance
    // means one of those five calls regularly exceeds 60s even though the other four return in a
    // few seconds (typically 3-4 back within 3s, one taking 30s+). The 60s shared timeout
    // was cutting the whole review off mid-flight, and since ai-service has no way to resume a
    // request the caller already gave up on, every retry just restarted the same slow work from
    // scratch -- it could never actually finish. Review is already invoked via @Async
    // (PrReviewService), so nothing user-facing blocks on this longer budget.
    private static final int REVIEW_TIMEOUT_MS = 180_000;

    // Indexing chunks and embeds every file and writes all the chunks in one request. A repository
    // near the 300-file cap on a free-tier host's fraction of a CPU can take minutes, and a request
    // cut off by a timeout is simply redone from scratch by the retry, so it could never finish.
    // Indexing always runs in the background (IndexingService), so nobody waits on this budget.
    private static final int INDEX_TIMEOUT_MS = 600_000;

    /** Header carrying the shared secret the ai-service checks when it has a public URL. */
    static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";

    @Bean
    public WebClient aiServiceWebClient(@Value("${app.ai-service.base-url}") String baseUrl,
                                        @Value("${app.ai-service.token:}") String token) {
        return buildAiServiceWebClient(baseUrl, token, TIMEOUT_MS);
    }

    @Bean
    public WebClient aiServiceIndexWebClient(@Value("${app.ai-service.base-url}") String baseUrl,
                                             @Value("${app.ai-service.token:}") String token) {
        return buildAiServiceWebClient(baseUrl, token, INDEX_TIMEOUT_MS);
    }

    @Bean
    public WebClient aiServiceReviewWebClient(@Value("${app.ai-service.base-url}") String baseUrl,
                                              @Value("${app.ai-service.token:}") String token) {
        return buildAiServiceWebClient(baseUrl, token, REVIEW_TIMEOUT_MS);
    }

    /**
     * For the token-by-token chatbot stream (ai-service's SSE {@code POST /query/stream}). A
     * streaming response stays open for the whole generation while dribbling out bytes, so the
     * fixed response/read timeouts the other clients use would kill it mid-answer -- they're
     * disabled here. The connect timeout still applies (a server that never accepts the
     * connection should fail fast), and an overall ceiling is enforced one layer up by
     * {@code SseEmitter}'s own timeout in QaService.
     */
    @Bean
    public WebClient aiServiceStreamWebClient(@Value("${app.ai-service.base-url}") String baseUrl,
                                              @Value("${app.ai-service.token:}") String token) {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, TIMEOUT_MS);

        return withInternalToken(WebClient.builder(), token)
                .baseUrl(baseUrl)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(16 * 1024 * 1024))
                .build();
    }

    private static WebClient.Builder withInternalToken(WebClient.Builder builder, String token) {
        return token == null || token.isBlank() ? builder : builder.defaultHeader(INTERNAL_TOKEN_HEADER, token);
    }

    private WebClient buildAiServiceWebClient(String baseUrl, String token, int timeoutMs) {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, Math.min(timeoutMs, TIMEOUT_MS))
                .responseTimeout(java.time.Duration.ofMillis(timeoutMs))
                .doOnConnected(conn -> conn
                        .addHandlerLast(new ReadTimeoutHandler(timeoutMs, TimeUnit.MILLISECONDS))
                        .addHandlerLast(new WriteTimeoutHandler(timeoutMs, TimeUnit.MILLISECONDS)));

        return withInternalToken(WebClient.builder(), token)
                .baseUrl(baseUrl)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(16 * 1024 * 1024))
                .build();
    }

    /** github.com (not api.github.com) -- used only for the OAuth code-for-token exchange. */
    @Bean
    public WebClient gitHubOAuthWebClient() {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, TIMEOUT_MS)
                .responseTimeout(java.time.Duration.ofMillis(TIMEOUT_MS))
                .doOnConnected(conn -> conn
                        .addHandlerLast(new ReadTimeoutHandler(TIMEOUT_MS, TimeUnit.MILLISECONDS))
                        .addHandlerLast(new WriteTimeoutHandler(TIMEOUT_MS, TimeUnit.MILLISECONDS)));

        return WebClient.builder()
                .baseUrl("https://github.com")
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .defaultHeader("Accept", "application/json")
                .build();
    }

    /** api.sendgrid.com -- see EmailService; only used when app.mail.provider=sendgrid. */
    @Bean
    public WebClient sendgridWebClient() {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, TIMEOUT_MS)
                .responseTimeout(java.time.Duration.ofMillis(TIMEOUT_MS))
                .doOnConnected(conn -> conn
                        .addHandlerLast(new ReadTimeoutHandler(TIMEOUT_MS, TimeUnit.MILLISECONDS))
                        .addHandlerLast(new WriteTimeoutHandler(TIMEOUT_MS, TimeUnit.MILLISECONDS)));

        return WebClient.builder()
                .baseUrl("https://api.sendgrid.com")
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .build();
    }

    /** Brevo's transactional email API -- HTTPS, so it works where outbound SMTP is blocked. */
    @Bean
    public WebClient brevoWebClient() {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, TIMEOUT_MS)
                .responseTimeout(java.time.Duration.ofMillis(TIMEOUT_MS))
                .doOnConnected(conn -> conn
                        .addHandlerLast(new ReadTimeoutHandler(TIMEOUT_MS, TimeUnit.MILLISECONDS))
                        .addHandlerLast(new WriteTimeoutHandler(TIMEOUT_MS, TimeUnit.MILLISECONDS)));

        return WebClient.builder()
                .baseUrl("https://api.brevo.com")
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .build();
    }

    @Bean
    public WebClient gitHubWebClient() {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, TIMEOUT_MS)
                .responseTimeout(java.time.Duration.ofMillis(TIMEOUT_MS))
                .doOnConnected(conn -> conn
                        .addHandlerLast(new ReadTimeoutHandler(TIMEOUT_MS, TimeUnit.MILLISECONDS))
                        .addHandlerLast(new WriteTimeoutHandler(TIMEOUT_MS, TimeUnit.MILLISECONDS)));

        return WebClient.builder()
                .baseUrl("https://api.github.com")
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                // A large repository's recursive file tree is one single JSON response with one
                // entry per file -- 16MB was enough for most repos but not for
                // something the size of torvalds/linux (~80k files). This still isn't unbounded:
                // a repository whose tree alone exceeds 64MB of JSON is treated as genuinely too
                // large (see GitHubClient.fetchRepositoryTree's error handling below), rather than
                // letting a single request buffer an arbitrary amount of memory.
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(64 * 1024 * 1024))
                .defaultHeader("Accept", "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .build();
    }

    /** Generic, no-base-URL client for KeepWarmPinger -- hits whatever full URLs are configured
     * in app.keep-warm.urls, so it can't have a fixed base like the other clients here. Short
     * timeout: a ping that's slow to respond has already done its job of touching the route. */
    @Bean
    public WebClient keepWarmWebClient() {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10_000)
                .responseTimeout(java.time.Duration.ofSeconds(10));

        return WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .build();
    }
}

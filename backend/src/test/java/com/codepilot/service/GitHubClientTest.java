package com.codepilot.service;

import com.codepilot.dto.ai.AiFileContent;
import com.codepilot.dto.ai.AiReviewFile;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises fetchRepositoryFiles()'s file-selection logic against a local HTTP server standing in
 * for the GitHub API (same pattern as GitHubOAuthServiceTest). Covers the security-relevant path:
 * secret-bearing files (.env, .env.local, private keys, credentials.json) must never reach the
 * indexer, since indexed content is embedded and becomes retrievable via the RAG chatbot.
 */
class GitHubClientTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private GitHubClient startServerWithFiles(Map<String, String> pathToContent) throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);

        List<String> paths = List.copyOf(pathToContent.keySet());
        String treeJson = "{\"sha\":\"root\",\"truncated\":false,\"tree\":[" + paths.stream()
                .map(p -> "{\"path\":" + jsonString(p) + ",\"mode\":\"100644\",\"type\":\"blob\","
                        + "\"sha\":" + jsonString(shaFor(p)) + ",\"size\":" + pathToContent.get(p).length() + "}")
                .collect(Collectors.joining(",")) + "]}";

        server.createContext("/repos/octocat/hello-world/git/trees/main", exchange -> {
            byte[] bytes = treeJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        server.createContext("/repos/octocat/hello-world/git/blobs/", exchange -> {
            String sha = exchange.getRequestURI().getPath().substring(
                    exchange.getRequestURI().getPath().lastIndexOf('/') + 1);
            String path = paths.stream().filter(p -> shaFor(p).equals(sha)).findFirst().orElseThrow();
            String base64 = Base64.getEncoder().encodeToString(pathToContent.get(path).getBytes(StandardCharsets.UTF_8));
            String blobJson = "{\"sha\":" + jsonString(sha) + ",\"content\":" + jsonString(base64)
                    + ",\"encoding\":\"base64\",\"size\":" + pathToContent.get(path).length() + "}";
            byte[] bytes = blobJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        server.start();

        WebClient webClient = WebClient.builder()
                .baseUrl("http://localhost:" + server.getAddress().getPort())
                .clientConnector(new ReactorClientHttpConnector())
                .build();
        return new GitHubClient(webClient, "", "");
    }

    private static String shaFor(String path) {
        return "sha-" + path.replaceAll("[^a-zA-Z0-9]", "-");
    }

    private static String jsonString(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    @Test
    void secretBearingFilesAreExcludedFromIndexing() throws Exception {
        GitHubClient client = startServerWithFiles(Map.of(
                ".env", "API_KEY=super-secret-value",
                ".env.local", "DB_PASSWORD=another-secret",
                ".env.example", "API_KEY=your-key-here",
                "id_rsa", "-----BEGIN OPENSSH PRIVATE KEY-----",
                "certs/private.pem", "-----BEGIN PRIVATE KEY-----",
                "config/credentials.json", "{\"apiKey\":\"secret\"}",
                "src/main.py", "print('hello world')"
        ));

        List<AiFileContent> files = client.fetchRepositoryFiles("octocat", "hello-world", "main", "token");
        List<String> indexedPaths = files.stream().map(AiFileContent::path).toList();

        assertThat(indexedPaths).containsExactlyInAnyOrder("src/main.py", ".env.example");
        assertThat(indexedPaths).doesNotContain(
                ".env", ".env.local", "id_rsa", "certs/private.pem", "config/credentials.json");
    }

    @Test
    void dependencyLockfilesAreExcludedFromIndexing() throws Exception {
        // Real bug: a huge, machine-generated lockfile has no value for understanding a codebase,
        // but its package names can substring-match a real keyword by accident (e.g.
        // "micromark-util-symbol" matching a search for "symbol") -- enough such incidental
        // matches can outrank and bury genuinely relevant chunks in keyword search. Against a real
        // repository, the query "gold symbol" never surfaced the two chunks that actually mention
        // "gold" because pnpm-lock.yaml alone contributed several higher-scoring
        // "symbol" matches ahead of them.
        GitHubClient client = startServerWithFiles(Map.of(
                "package-lock.json", "{\"packages\":{}}",
                "yarn.lock", "# yarn lockfile v1",
                "pnpm-lock.yaml", "lockfileVersion: '9.0'",
                "Gemfile.lock", "GEM\n  remote: https://rubygems.org/",
                "go.sum", "example.com/pkg v1.0.0 h1:abc=",
                "src/main.py", "print('hello world')"
        ));

        List<AiFileContent> files = client.fetchRepositoryFiles("octocat", "hello-world", "main", "token");
        List<String> indexedPaths = files.stream().map(AiFileContent::path).toList();

        assertThat(indexedPaths).containsExactly("src/main.py");
    }

    @Test
    void pullRequestFilesNeverCarryNullPatchOrContent() throws Exception {
        // Real bug: a removed file and a binary file (GitHub omits "patch" entirely
        // for binary diffs) both used to produce a null field here, which crashed the entire PR
        // review with a 422 from ai-service the moment such a file appeared in a real PR --
        // ai-service's schema requires plain (non-optional) strings, and a null explicitly present
        // in the JSON fails that validation even though an *omitted* field would have defaulted
        // to "". Verified against a real GitHub PR after this fix: review completed clean.
        server = HttpServer.create(new InetSocketAddress(0), 0);

        String filesJson = "["
                + "{\"filename\":\"deleted.txt\",\"status\":\"removed\",\"sha\":\"s1\"},"
                + "{\"filename\":\"image.png\",\"status\":\"modified\",\"sha\":\"s2\"},"
                + "{\"filename\":\"normal.txt\",\"status\":\"modified\",\"patch\":\"@@ -1 +1 @@\\n-old\\n+new\",\"sha\":\"s3\"}"
                + "]";
        server.createContext("/repos/octocat/hello-world/pulls/42/files", exchange -> {
            byte[] bytes = filesJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        // image.png: no handler registered at all -- fetchFileContentAtRef must treat the
        // resulting connection failure as "no content available", not propagate a null through.
        server.createContext("/repos/octocat/hello-world/contents/normal.txt", exchange -> {
            String base64 = Base64.getEncoder().encodeToString("new content".getBytes(StandardCharsets.UTF_8));
            String blobJson = "{\"content\":" + jsonString(base64) + ",\"encoding\":\"base64\"}";
            byte[] bytes = blobJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        WebClient webClient = WebClient.builder()
                .baseUrl("http://localhost:" + server.getAddress().getPort())
                .clientConnector(new ReactorClientHttpConnector())
                .build();
        GitHubClient client = new GitHubClient(webClient, "", "");

        List<AiReviewFile> files = client.fetchPullRequestFiles("octocat", "hello-world", 42, "headsha", "token");

        assertThat(files).hasSize(3);
        for (AiReviewFile f : files) {
            assertThat(f.diff()).as("diff for %s", f.path()).isNotNull();
            assertThat(f.fullContent()).as("fullContent for %s", f.path()).isNotNull();
        }
        AiReviewFile normal = files.stream().filter(f -> "normal.txt".equals(f.path())).findFirst().orElseThrow();
        assertThat(normal.fullContent()).isEqualTo("new content");
    }

    /** Which credentials reach GitHub: the user's token when there is one; otherwise this app's
     * OAuth client credentials (public data, e.g. the demo repository), so the request counts
     * against the app's 5,000/hour limit instead of a shared IP address's 60/hour. */
    @Test
    void requestsWithoutAUserTokenIdentifyAsTheOAuthApp() throws Exception {
        java.util.List<String> authorizations = new java.util.concurrent.CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/repos/psf/requests/pulls/6963", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            authorizations.add(auth == null ? "<none>" : auth);
            byte[] bytes = "{\"number\":6963,\"title\":\"Fix netrc leak\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        WebClient webClient = WebClient.builder()
                .baseUrl("http://localhost:" + server.getAddress().getPort())
                .clientConnector(new ReactorClientHttpConnector())
                .build();

        GitHubClient withApp = new GitHubClient(webClient, "client-id", "client-secret");
        withApp.fetchPullRequestInfo("psf", "requests", 6963, null);
        withApp.fetchPullRequestInfo("psf", "requests", 6963, "user-token");
        new GitHubClient(webClient, "", "").fetchPullRequestInfo("psf", "requests", 6963, null);

        String basic = "Basic " + Base64.getEncoder().encodeToString("client-id:client-secret".getBytes(StandardCharsets.UTF_8));
        assertThat(authorizations).containsExactly(basic, "Bearer user-token", "<none>");
    }

    /** A revoked or expired OAuth token must surface as "sign in with GitHub again" (409), never a
     * 401 (the browser would sign the user out of CodePilot) nor a generic 502 outage. */
    @Test
    void aRejectedSavedTokenAsksTheUserToSignInWithGithubAgain() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/user/repos", exchange -> {
            byte[] bytes = "{\"message\":\"Bad credentials\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(401, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        WebClient webClient = WebClient.builder()
                .baseUrl("http://localhost:" + server.getAddress().getPort())
                .clientConnector(new ReactorClientHttpConnector())
                .build();

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new GitHubClient(webClient, "", "").fetchUserRepositories("revoked-token"))
                .isInstanceOfSatisfying(com.codepilot.exception.ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("Sign in with GitHub again");
                });
    }
}

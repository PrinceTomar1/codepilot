package com.codepilot.service;

import com.codepilot.dto.ai.AiFileContent;
import com.codepilot.entity.CodeRepository;
import com.codepilot.repository.CodeRepositoryRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DemoRepositoryServiceTest {

    private final CodeRepositoryRepository repositories = mock(CodeRepositoryRepository.class);
    private final IndexingService indexingService = mock(IndexingService.class);
    private final PrReviewService prReviewService = mock(PrReviewService.class);
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private DemoRepositoryService service(boolean enabled, String archiveBaseUrl, String reviewPullRequests) {
        return new DemoRepositoryService(repositories, indexingService, prReviewService, enabled,
                "psf", "requests", "v2.34.2", archiveBaseUrl, reviewPullRequests, 0);
    }

    private static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                if (entry.getValue() != null) {
                    zip.write(entry.getValue());
                }
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    /** Serves {@code body} with {@code status} for every path; returns the base URL. */
    private String serve(int status, byte[] body, AtomicReference<String> requestedPath) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestedPath.set(exchange.getRequestURI().getPath());
            exchange.getResponseHeaders().add("Content-Type", "application/zip");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private CodeRepository existingDemo(String indexedRef) {
        return CodeRepository.builder().id(UUID.randomUUID()).demo(true)
                .githubOwner("psf").githubRepo("requests").defaultBranch(indexedRef)
                .status(CodeRepository.RepositoryStatus.INDEXED).build();
    }

    @Test
    void archiveFilesAreFilteredLikeAConnectedRepositorysAndKeepProjectRelativePaths() throws Exception {
        byte[] tooBig = new byte[(int) RepositoryFiles.MAX_FILE_SIZE_BYTES + 1];
        Arrays.fill(tooBig, (byte) 'a');
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("requests-2.34.2/", null);
        entries.put("requests-2.34.2/src/requests/api.py", "def get(url):\n    pass\n".getBytes(UTF_8));
        entries.put("requests-2.34.2/README.md", "# Requests".getBytes(UTF_8));
        entries.put("requests-2.34.2/.env", "API_KEY=secret".getBytes(UTF_8));
        entries.put("requests-2.34.2/docs/logo.png", new byte[]{1, 2, 3});
        entries.put("requests-2.34.2/node_modules/pkg/index.js", "module.exports = 1".getBytes(UTF_8));
        entries.put("requests-2.34.2/tests/fixture.dat", new byte[]{'a', 0, 'b'});
        entries.put("requests-2.34.2/HISTORY.txt", tooBig);

        List<AiFileContent> files = DemoRepositoryService.readArchive(new ByteArrayInputStream(zip(entries)));

        assertThat(files).extracting(AiFileContent::path).containsExactly("src/requests/api.py", "README.md");
        assertThat(files).extracting(AiFileContent::language).containsExactly("python", "markdown");
        assertThat(files.get(0).content()).isEqualTo("def get(url):\n    pass\n");
    }

    @Test
    void aNewDemoIsCreatedIndexedFromTheArchiveAndItsPullRequestsReviewedOnce() throws Exception {
        AtomicReference<String> requestedPath = new AtomicReference<>();
        String baseUrl = serve(200, zip(Map.of("requests-2.34.2/src/requests/api.py", "x = 1\n".getBytes(UTF_8))),
                requestedPath);
        UUID demoId = UUID.randomUUID();
        when(repositories.findFirstByDemoTrueAndGithubOwnerIgnoreCaseAndGithubRepoIgnoreCase("psf", "requests"))
                .thenReturn(Optional.empty());
        when(repositories.saveAndFlush(any())).thenAnswer(inv -> {
            CodeRepository repo = inv.getArgument(0);
            repo.setId(demoId);
            return repo;
        });
        when(repositories.findByDemoTrueOrderByCreatedAtAsc()).thenReturn(List.of());
        AtomicReference<List<AiFileContent>> indexed = new AtomicReference<>();
        when(indexingService.indexDemoRepository(eq(demoId), eq("v2.34.2"), any())).thenAnswer(inv -> {
            Supplier<List<AiFileContent>> files = inv.getArgument(2);
            indexed.set(files.get());
            return true;
        });
        UUID pullRequestId = UUID.randomUUID();
        when(prReviewService.prepareDemoReview(demoId, 6963)).thenReturn(pullRequestId);
        when(prReviewService.prepareDemoReview(demoId, 7671)).thenReturn(null); // already reviewed

        service(true, baseUrl + "/", "6963, 7671").refresh();

        ArgumentCaptor<CodeRepository> created = ArgumentCaptor.forClass(CodeRepository.class);
        verify(repositories).saveAndFlush(created.capture());
        assertThat(created.getValue().isDemo()).isTrue();
        assertThat(created.getValue().getUser()).isNull();
        assertThat(requestedPath.get()).isEqualTo("/psf/requests/zip/v2.34.2");
        assertThat(indexed.get()).extracting(AiFileContent::path).containsExactly("src/requests/api.py");
        verify(prReviewService).review(pullRequestId);
        verify(prReviewService, times(1)).review(any());
    }

    @Test
    void aDemoAlreadyIndexedAtTheConfiguredTagIsLeftAsItIs() throws Exception {
        CodeRepository demo = existingDemo("v2.34.2");
        when(repositories.findFirstByDemoTrueAndGithubOwnerIgnoreCaseAndGithubRepoIgnoreCase("psf", "requests"))
                .thenReturn(Optional.of(demo));
        when(repositories.findByDemoTrueOrderByCreatedAtAsc()).thenReturn(List.of(demo));

        service(true, "http://127.0.0.1:9", "").refresh();

        verify(indexingService, never()).indexDemoRepository(any(), anyString(), any());
        verify(repositories, never()).saveAndFlush(any());
        verify(repositories, never()).delete(any());
    }

    @Test
    void aNewTagIsReindexedAndADemoOfAPreviouslyConfiguredProjectRemoved() throws Exception {
        CodeRepository demo = existingDemo("v2.33.0");
        CodeRepository previous = CodeRepository.builder().id(UUID.randomUUID()).demo(true)
                .githubOwner("pallets").githubRepo("flask").build();
        when(repositories.findFirstByDemoTrueAndGithubOwnerIgnoreCaseAndGithubRepoIgnoreCase("psf", "requests"))
                .thenReturn(Optional.of(demo));
        when(repositories.findByDemoTrueOrderByCreatedAtAsc()).thenReturn(List.of(previous, demo));
        when(indexingService.indexDemoRepository(eq(demo.getId()), eq("v2.34.2"), any())).thenReturn(true);

        service(true, "http://127.0.0.1:9", "").refresh();

        verify(indexingService).indexDemoRepository(eq(demo.getId()), eq("v2.34.2"), any());
        verify(repositories).delete(previous);
        verify(repositories, never()).delete(demo);
    }

    @Test
    void indexingIsRetriedAndReviewsWaitForASuccessfulIndex() throws Exception {
        CodeRepository demo = existingDemo(null);
        demo.setStatus(CodeRepository.RepositoryStatus.FAILED);
        when(repositories.findFirstByDemoTrueAndGithubOwnerIgnoreCaseAndGithubRepoIgnoreCase("psf", "requests"))
                .thenReturn(Optional.of(demo));
        when(repositories.findByDemoTrueOrderByCreatedAtAsc()).thenReturn(List.of(demo));
        when(indexingService.indexDemoRepository(eq(demo.getId()), eq("v2.34.2"), any())).thenReturn(false);

        service(true, "http://127.0.0.1:9", "6963").refresh();

        verify(indexingService, times(3)).indexDemoRepository(eq(demo.getId()), eq("v2.34.2"), any());
        verifyNoInteractions(prReviewService);
    }

    @Test
    void aFailedDownloadIsReportedSoTheIndexJobRecordsWhy() throws Exception {
        String baseUrl = serve(404, "Not Found".getBytes(UTF_8), new AtomicReference<>());

        assertThatThrownBy(() -> service(true, baseUrl, "").downloadFiles())
                .hasMessageContaining("HTTP 404");
    }

    @Test
    void nothingHappensWhenTheDemoIsDisabled() {
        service(false, "http://127.0.0.1:9", "6963").onApplicationReady();

        verifyNoInteractions(repositories, indexingService, prReviewService);
    }

    @Test
    void aFailureNeverEscapesTheStartupHook() {
        when(repositories.findFirstByDemoTrueAndGithubOwnerIgnoreCaseAndGithubRepoIgnoreCase("psf", "requests"))
                .thenThrow(new IllegalStateException("database unavailable"));

        assertThatCode(() -> service(true, "http://127.0.0.1:9", "").onApplicationReady())
                .doesNotThrowAnyException();
    }
}

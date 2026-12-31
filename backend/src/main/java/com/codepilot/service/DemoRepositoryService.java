package com.codepilot.service;

import com.codepilot.dto.ai.AiFileContent;
import com.codepilot.entity.CodeRepository;
import com.codepilot.repository.CodeRepositoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Keeps one well-known open-source project indexed as a shared, read-only demo repository, so
 * anyone who signs in can try Q&A, code search, onboarding, architecture and PR review reports
 * straight away, without connecting a repository (or a GitHub account) of their own.
 *
 * <p>On startup, when {@code app.demo.enabled} is set, it makes sure the configured project exists
 * and is indexed at the configured tag. The files come from GitHub's public source archive: one
 * download, with no token and no API rate limit, filtered by the same rules as a connected
 * repository's files (RepositoryFiles). Then it reviews the configured pull requests, once each,
 * fetching them from GitHub's API without a user's token, since the project is public (GitHubClient
 * identifies as the app's OAuth app instead, when one is configured). Anything that fails is
 * retried on the next startup, and anything that succeeded is not redone.
 */
@Service
// Created at startup even with spring.main.lazy-initialization=true: nothing injects this bean,
// so a lazy one would never receive the startup event.
@Lazy(false)
public class DemoRepositoryService {

    private static final Logger log = LoggerFactory.getLogger(DemoRepositoryService.class);

    /** Far more than any project small enough to index whole (300 files at most) needs. */
    static final int MAX_ARCHIVE_BYTES = 25 * 1024 * 1024;

    /** The ai-service may still be waking up (free hosts sleep idle services), so indexing gets a
     * few tries, a while apart, before waiting for the next startup. */
    private static final int INDEX_ATTEMPTS = 3;

    private final CodeRepositoryRepository codeRepositoryRepository;
    private final IndexingService indexingService;
    private final PrReviewService prReviewService;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(30))
            .build();

    private final boolean enabled;
    private final String owner;
    private final String repo;
    private final String ref;
    private final String archiveUrl;
    private final List<Integer> reviewPullRequests;
    private final Duration retryDelay;

    public DemoRepositoryService(CodeRepositoryRepository codeRepositoryRepository,
                                 IndexingService indexingService,
                                 PrReviewService prReviewService,
                                 @Value("${app.demo.enabled:false}") boolean enabled,
                                 @Value("${app.demo.owner:}") String owner,
                                 @Value("${app.demo.repo:}") String repo,
                                 @Value("${app.demo.ref:}") String ref,
                                 @Value("${app.demo.archive-base-url:https://codeload.github.com}") String archiveBaseUrl,
                                 @Value("${app.demo.review-pull-requests:}") String reviewPullRequestsCsv,
                                 @Value("${app.demo.retry-delay-seconds:60}") long retryDelaySeconds) {
        this.codeRepositoryRepository = codeRepositoryRepository;
        this.indexingService = indexingService;
        this.prReviewService = prReviewService;
        this.enabled = enabled;
        this.owner = owner.trim();
        this.repo = repo.trim();
        this.ref = ref.trim();
        // GitHub serves a zip of any tag, branch or commit at <codeload>/<owner>/<repo>/zip/<ref>.
        this.archiveUrl = archiveBaseUrl.trim().replaceAll("/+$", "")
                + "/" + this.owner + "/" + this.repo + "/zip/" + this.ref;
        this.reviewPullRequests = Arrays.stream(reviewPullRequestsCsv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Integer::valueOf)
                .toList();
        this.retryDelay = Duration.ofSeconds(retryDelaySeconds);
    }

    @EventListener(ApplicationReadyEvent.class)
    @Async("indexingExecutor")
    public void onApplicationReady() {
        if (!enabled) {
            return;
        }
        if (owner.isEmpty() || repo.isEmpty() || ref.isEmpty()) {
            log.warn("Demo repository enabled but app.demo.owner, repo and ref are not all set; skipping");
            return;
        }
        try {
            refresh();
        } catch (Exception e) {
            // The demo must never affect the app itself; the next startup tries again.
            log.warn("Demo repository {}/{} could not be prepared: {}", owner, repo, e.toString());
        }
    }

    /** Brings the demo repository up to date with the configuration. Package-private for tests. */
    void refresh() throws InterruptedException {
        CodeRepository demo = findOrCreate();
        removeOtherDemos(demo);

        boolean upToDate = demo.getStatus() == CodeRepository.RepositoryStatus.INDEXED
                && ref.equals(demo.getDefaultBranch());
        if (!upToDate && !index(demo.getId())) {
            log.warn("Demo repository {}/{} could not be indexed; will retry on the next startup", owner, repo);
            return;
        }

        // One at a time: each review is several LLM calls, and free LLM tiers limit requests per minute.
        for (int prNumber : reviewPullRequests) {
            reviewOnce(demo.getId(), prNumber);
        }
    }

    private boolean index(UUID repositoryId) throws InterruptedException {
        for (int attempt = 1; attempt <= INDEX_ATTEMPTS; attempt++) {
            if (attempt > 1) {
                Thread.sleep(retryDelay.toMillis());
            }
            log.info("Indexing demo repository {}/{} at {} (attempt {})", owner, repo, ref, attempt);
            if (indexingService.indexDemoRepository(repositoryId, ref, this::downloadFiles)) {
                return true;
            }
        }
        return false;
    }

    private void reviewOnce(UUID repositoryId, int prNumber) {
        try {
            UUID pullRequestId = prReviewService.prepareDemoReview(repositoryId, prNumber);
            if (pullRequestId != null) {
                log.info("Reviewing demo pull request {}/{}#{}", owner, repo, prNumber);
                prReviewService.review(pullRequestId);
            }
        } catch (Exception e) {
            log.warn("Demo review of {}/{}#{} skipped until the next startup: {}", owner, repo, prNumber, e.toString());
        }
    }

    private CodeRepository findOrCreate() {
        return codeRepositoryRepository.findFirstByDemoTrueAndGithubOwnerIgnoreCaseAndGithubRepoIgnoreCase(owner, repo)
                .orElseGet(() -> {
                    try {
                        return codeRepositoryRepository.saveAndFlush(CodeRepository.builder()
                                .demo(true)
                                .githubOwner(owner)
                                .githubRepo(repo)
                                .status(CodeRepository.RepositoryStatus.PENDING)
                                .build());
                    } catch (DataIntegrityViolationException e) {
                        // Another instance created it a moment ago (deploys briefly overlap).
                        return codeRepositoryRepository
                                .findFirstByDemoTrueAndGithubOwnerIgnoreCaseAndGithubRepoIgnoreCase(owner, repo)
                                .orElseThrow(() -> e);
                    }
                });
    }

    /** A demo of a previously configured project would otherwise stay listed for everyone. Its
     * chunks, Q&A history and reviews go with it (the foreign keys cascade). */
    private void removeOtherDemos(CodeRepository current) {
        List<CodeRepository> stale = codeRepositoryRepository.findByDemoTrueOrderByCreatedAtAsc().stream()
                .filter(r -> !r.getId().equals(current.getId()))
                .toList();
        for (CodeRepository old : stale) {
            log.info("Removing demo repository {}/{}: no longer configured", old.getGithubOwner(), old.getGithubRepo());
            codeRepositoryRepository.delete(old);
        }
    }

    /** Downloads the project's source archive and returns the files to index. */
    List<AiFileContent> downloadFiles() {
        URI uri = URI.create(archiveUrl);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMinutes(5))
                .header("User-Agent", "CodePilot")
                .GET()
                .build();
        try {
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                    throw new IllegalStateException("Downloading " + uri + " failed with HTTP " + response.statusCode());
                }
                byte[] archive = body.readNBytes(MAX_ARCHIVE_BYTES + 1);
                if (archive.length > MAX_ARCHIVE_BYTES) {
                    throw new IllegalStateException(uri + " is larger than " + MAX_ARCHIVE_BYTES + " bytes");
                }
                List<AiFileContent> files = readArchive(new ByteArrayInputStream(archive));
                log.info("Demo repository {}/{} at {}: {} files to index", owner, repo, ref, files.size());
                return files;
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Downloading " + uri + " failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while downloading " + uri, e);
        }
    }

    /**
     * The indexable files in a GitHub source archive (a zip). GitHub puts every file under one
     * top-level folder, such as {@code requests-2.34.2/}; it is dropped so that paths are relative
     * to the project root, as they are for a connected repository.
     */
    static List<AiFileContent> readArchive(InputStream archive) throws IOException {
        List<AiFileContent> files = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(archive, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null && files.size() < RepositoryFiles.MAX_FILES) {
                int slash = entry.getName().indexOf('/');
                String path = slash < 0 ? "" : entry.getName().substring(slash + 1);
                if (entry.isDirectory() || path.isEmpty() || RepositoryFiles.shouldSkipPath(path)) {
                    continue;
                }
                byte[] content = zip.readNBytes((int) RepositoryFiles.MAX_FILE_SIZE_BYTES + 1);
                if (content.length > RepositoryFiles.MAX_FILE_SIZE_BYTES || RepositoryFiles.looksBinary(content)) {
                    continue;
                }
                files.add(new AiFileContent(path, RepositoryFiles.detectLanguage(path),
                        new String(content, StandardCharsets.UTF_8)));
            }
        }
        return files;
    }
}

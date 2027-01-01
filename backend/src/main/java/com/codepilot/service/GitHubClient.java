package com.codepilot.service;

import com.codepilot.dto.ai.AiFileContent;
import com.codepilot.dto.ai.AiReviewFile;
import com.codepilot.dto.github.GitHubBlob;
import com.codepilot.dto.github.GitHubEmail;
import com.codepilot.dto.github.GitHubPullRequestFile;
import com.codepilot.dto.github.GitHubPullRequestInfo;
import com.codepilot.dto.github.GitHubRepoInfo;
import com.codepilot.dto.github.GitHubRepoSummary;
import com.codepilot.dto.github.GitHubTreeEntry;
import com.codepilot.dto.github.GitHubTreeResponse;
import com.codepilot.dto.github.GitHubUser;
import com.codepilot.exception.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Real GitHub REST API client (https://api.github.com) used to fetch a repository's file tree,
 * file contents, and pull-request diffs for indexing and AI review.
 */
@Service
public class GitHubClient {

    private static final Logger log = LoggerFactory.getLogger(GitHubClient.class);

    private final WebClient gitHubWebClient;

    /**
     * Basic-auth credentials of this app's own GitHub OAuth app, sent on requests made without a
     * user's token (public data only: the demo repository's pull requests). GitHub then allows
     * 5,000 requests an hour for the app, instead of 60 an hour per IP address, and a free host's
     * shared IP address has usually used those 60 up already. Null when no OAuth app is configured.
     */
    private final String appCredentials;

    public GitHubClient(@Qualifier("gitHubWebClient") WebClient gitHubWebClient,
                        @Value("${app.github.oauth.client-id:}") String clientId,
                        @Value("${app.github.oauth.client-secret:}") String clientSecret) {
        this.gitHubWebClient = gitHubWebClient;
        this.appCredentials = clientId.isBlank() || clientSecret.isBlank() ? null
                : Base64.getEncoder().encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
    }

    public GitHubUser fetchAuthenticatedUser(String accessToken) {
        try {
            return gitHubWebClient.get()
                    .uri("/user")
                    .headers(h -> authHeaders(h, accessToken))
                    .retrieve()
                    .bodyToMono(GitHubUser.class)
                    .retryWhen(AiServiceClient.retrySpec())
                    .block();
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to fetch GitHub user profile: " + e.getMessage(), e);
        }
    }

    /** GitHub only returns a user's `email` on /user if they've made it public -- this is the
     * reliable way to get their real (possibly private) primary verified email. */
    public List<GitHubEmail> fetchUserEmails(String accessToken) {
        try {
            List<GitHubEmail> emails = gitHubWebClient.get()
                    .uri("/user/emails")
                    .headers(h -> authHeaders(h, accessToken))
                    .retrieve()
                    .bodyToFlux(GitHubEmail.class)
                    .collectList()
                    .retryWhen(AiServiceClient.retrySpec())
                    .block();
            return emails == null ? List.of() : emails;
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to fetch GitHub user emails: " + e.getMessage(), e);
        }
    }

    public List<GitHubRepoSummary> fetchUserRepositories(String accessToken) {
        try {
            List<GitHubRepoSummary> repos = gitHubWebClient.get()
                    .uri("/user/repos?per_page=100&sort=updated&affiliation=owner,collaborator")
                    .headers(h -> authHeaders(h, accessToken))
                    .retrieve()
                    .bodyToFlux(GitHubRepoSummary.class)
                    .collectList()
                    .retryWhen(AiServiceClient.retrySpec())
                    .block();
            return repos == null ? List.of() : repos;
        } catch (Exception e) {
            if (isUnauthorized(e)) {
                // The saved OAuth token was revoked or expired. Not a 401 to the browser: that
                // would sign the user out of CodePilot, when only their GitHub link needs renewing.
                throw new ApiException(HttpStatus.CONFLICT, GITHUB_REAUTH_MESSAGE, e);
            }
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to fetch GitHub repositories: " + e.getMessage(), e);
        }
    }

    /** Shown when GitHub rejects the user's saved OAuth token; the frontend offers to sign in again. */
    static final String GITHUB_REAUTH_MESSAGE =
            "GitHub no longer accepts your saved sign-in (it was revoked or expired). "
                    + "Sign in with GitHub again to reconnect.";

    private static boolean isUnauthorized(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof org.springframework.web.reactive.function.client.WebClientResponseException w
                    && w.getStatusCode().value() == 401) {
                return true;
            }
        }
        return false;
    }

    public GitHubRepoInfo fetchRepoInfo(String owner, String repo, String accessToken) {
        try {
            return gitHubWebClient.get()
                    .uri("/repos/{owner}/{repo}", owner, repo)
                    .headers(h -> authHeaders(h, accessToken))
                    .retrieve()
                    .bodyToMono(GitHubRepoInfo.class)
                    .retryWhen(AiServiceClient.retrySpec())
                    .block();
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to fetch repository info from GitHub: " + e.getMessage(), e);
        }
    }

    /** Recursively fetches the file tree, then downloads and decodes text-ish file contents. */
    public List<AiFileContent> fetchRepositoryFiles(String owner, String repo, String branch, String accessToken) {
        GitHubTreeResponse tree;
        try {
            tree = gitHubWebClient.get()
                    .uri("/repos/{owner}/{repo}/git/trees/{branch}?recursive=1", owner, repo, branch)
                    .headers(h -> authHeaders(h, accessToken))
                    .retrieve()
                    .bodyToMono(GitHubTreeResponse.class)
                    .retryWhen(AiServiceClient.retrySpec())
                    .block();
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to fetch file tree from GitHub: " + e.getMessage(), e);
        }

        if (tree == null || tree.tree() == null) {
            return List.of();
        }

        List<AiFileContent> files = new ArrayList<>();
        int consideredCount = 0;

        for (GitHubTreeEntry entry : tree.tree()) {
            if (files.size() >= RepositoryFiles.MAX_FILES) {
                log.info("Reached max file cap ({}) for {}/{}, skipping remaining entries", RepositoryFiles.MAX_FILES, owner, repo);
                break;
            }
            if (!"blob".equals(entry.type()) || entry.path() == null) {
                continue;
            }
            if (RepositoryFiles.shouldSkipPath(entry.path())) {
                continue;
            }
            if (entry.size() != null && entry.size() > RepositoryFiles.MAX_FILE_SIZE_BYTES) {
                log.debug("Skipping {} ({} bytes) - exceeds {}-byte cap", entry.path(), entry.size(), RepositoryFiles.MAX_FILE_SIZE_BYTES);
                continue;
            }

            consideredCount++;
            try {
                String content = fetchBlobContent(owner, repo, entry.sha(), accessToken);
                if (content == null) {
                    continue;
                }
                files.add(new AiFileContent(entry.path(), RepositoryFiles.detectLanguage(entry.path()), content));
            } catch (Exception e) {
                log.warn("Skipping file {} due to fetch error: {}", entry.path(), e.getMessage());
            }
        }

        log.info("Fetched {} files (considered {}) for {}/{}", files.size(), consideredCount, owner, repo);
        return files;
    }

    private String fetchBlobContent(String owner, String repo, String sha, String accessToken) {
        GitHubBlob blob;
        try {
            blob = gitHubWebClient.get()
                    .uri("/repos/{owner}/{repo}/git/blobs/{sha}", owner, repo, sha)
                    .headers(h -> authHeaders(h, accessToken))
                    .retrieve()
                    .bodyToMono(GitHubBlob.class)
                    .retryWhen(AiServiceClient.retrySpec())
                    .block();
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to fetch blob from GitHub: " + e.getMessage(), e);
        }

        if (blob == null || blob.content() == null) {
            return null;
        }
        if (!"base64".equalsIgnoreCase(blob.encoding())) {
            log.debug("Skipping blob {} with unsupported encoding {}", sha, blob.encoding());
            return null;
        }

        byte[] decoded;
        try {
            decoded = Base64.getMimeDecoder().decode(blob.content());
        } catch (IllegalArgumentException e) {
            return null;
        }

        if (RepositoryFiles.looksBinary(decoded)) {
            return null;
        }

        return new String(decoded, StandardCharsets.UTF_8);
    }

    /** Fetches a single pull request's metadata (title, author, head/base SHA) -- used to manually
     * trigger a review for a PR that hasn't (yet) arrived via webhook, since webhook registration
     * on GitHub's side isn't automated by this app. */
    public GitHubPullRequestInfo fetchPullRequestInfo(String owner, String repo, int prNumber, String accessToken) {
        try {
            return gitHubWebClient.get()
                    .uri("/repos/{owner}/{repo}/pulls/{pr}", owner, repo, prNumber)
                    .headers(h -> authHeaders(h, accessToken))
                    .retrieve()
                    .bodyToMono(GitHubPullRequestInfo.class)
                    .retryWhen(AiServiceClient.retrySpec())
                    .block();
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to fetch pull request from GitHub: " + e.getMessage(), e);
        }
    }

    /** Fetches the changed files (with unified diffs) for a pull request, plus their post-change full content. */
    public List<AiReviewFile> fetchPullRequestFiles(String owner, String repo, int prNumber, String headSha, String accessToken) {
        List<GitHubPullRequestFile> prFiles;
        try {
            prFiles = gitHubWebClient.get()
                    .uri("/repos/{owner}/{repo}/pulls/{pr}/files?per_page=100", owner, repo, prNumber)
                    .headers(h -> authHeaders(h, accessToken))
                    .retrieve()
                    .bodyToFlux(GitHubPullRequestFile.class)
                    .collectList()
                    .retryWhen(AiServiceClient.retrySpec())
                    .block();
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Failed to fetch PR files from GitHub: " + e.getMessage(), e);
        }

        if (prFiles == null) {
            return List.of();
        }

        List<AiReviewFile> result = new ArrayList<>();
        for (GitHubPullRequestFile f : prFiles) {
            // ai-service's request schema declares diff/fullContent as plain (non-optional)
            // strings defaulting to "" when the field is omitted -- but omission only helps if we
            // never send an explicit null, and GitHub genuinely gives us null patches for binary
            // files and null content for removed/unfetchable files. A single such file used to
            // 422 the whole review request; every path below now normalizes to "" instead.
            if (f.filename() == null || "removed".equals(f.status())) {
                result.add(new AiReviewFile(f.filename(), nullToEmpty(f.patch()), ""));
                continue;
            }
            String fullContent = null;
            try {
                fullContent = fetchFileContentAtRef(owner, repo, f.filename(), headSha, accessToken);
            } catch (Exception e) {
                log.warn("Could not fetch full content for {}: {}", f.filename(), e.getMessage());
            }
            result.add(new AiReviewFile(f.filename(), nullToEmpty(f.patch()), nullToEmpty(fullContent)));
        }
        return result;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private String fetchFileContentAtRef(String owner, String repo, String path, String ref, String accessToken) {
        try {
            Map<?, ?> response = gitHubWebClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/repos/{owner}/{repo}/contents/{path}")
                            .queryParam("ref", ref)
                            .build(owner, repo, path))
                    .headers(h -> authHeaders(h, accessToken))
                    .retrieve()
                    .bodyToMono(Map.class)
                    .retryWhen(AiServiceClient.retrySpec())
                    .block();

            if (response == null) {
                return null;
            }
            Object content = response.get("content");
            Object encoding = response.get("encoding");
            if (content == null || !"base64".equals(encoding)) {
                return null;
            }
            byte[] decoded = Base64.getMimeDecoder().decode((String) content);
            return new String(decoded, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private void authHeaders(org.springframework.http.HttpHeaders headers, String accessToken) {
        if (accessToken != null && !accessToken.isBlank()) {
            headers.set("Authorization", "Bearer " + accessToken);
        } else if (appCredentials != null) {
            headers.set("Authorization", "Basic " + appCredentials);
        }
        headers.set("Accept", MediaType.APPLICATION_JSON_VALUE);
    }
}

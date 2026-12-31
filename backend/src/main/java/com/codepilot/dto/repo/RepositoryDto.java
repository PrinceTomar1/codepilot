package com.codepilot.dto.repo;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

public record RepositoryDto(
        UUID id,
        String githubOwner,
        String githubRepo,
        String defaultBranch,
        String status,
        Instant indexedAt,
        Instant createdAt,
        String lastIndexError,
        // A shared, read-only demo repository rather than one of the user's own.
        boolean demo
) implements Serializable {
}

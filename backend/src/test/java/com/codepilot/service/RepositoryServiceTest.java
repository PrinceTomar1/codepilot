package com.codepilot.service;

import com.codepilot.dto.repo.RepositoryDto;
import com.codepilot.entity.CodeRepository;
import com.codepilot.entity.User;
import com.codepilot.exception.ApiException;
import com.codepilot.repository.CodeRepositoryRepository;
import com.codepilot.repository.IndexJobRepository;
import com.codepilot.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Who may see and use which repository, including the shared, read-only demo repository. */
class RepositoryServiceTest {

    private final CodeRepositoryRepository codeRepositoryRepository = mock(CodeRepositoryRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final RepositoryService service = new RepositoryService(codeRepositoryRepository, userRepository,
            mock(CacheService.class), mock(IndexingService.class), mock(EncryptionService.class),
            mock(GitHubClient.class), mock(IndexJobRepository.class));

    private final User alice = User.builder().id(UUID.randomUUID()).email("alice@example.com").build();
    private final User bob = User.builder().id(UUID.randomUUID()).email("bob@example.com").build();

    private CodeRepository stored(CodeRepository repo) {
        when(codeRepositoryRepository.findById(repo.getId())).thenReturn(Optional.of(repo));
        return repo;
    }

    private CodeRepository ownedBy(User owner, String name) {
        return stored(CodeRepository.builder().id(UUID.randomUUID()).user(owner)
                .githubOwner(owner.getEmail()).githubRepo(name)
                .status(CodeRepository.RepositoryStatus.INDEXED).createdAt(Instant.now()).build());
    }

    private CodeRepository demo() {
        return stored(CodeRepository.builder().id(UUID.randomUUID()).demo(true)
                .githubOwner("psf").githubRepo("requests").defaultBranch("v2.34.2")
                .status(CodeRepository.RepositoryStatus.INDEXED).createdAt(Instant.now()).build());
    }

    @Test
    void everyUserSeesTheirOwnRepositoriesFollowedByTheDemo() {
        CodeRepository alices = ownedBy(alice, "app");
        CodeRepository demo = demo();
        when(userRepository.findById(alice.getId())).thenReturn(Optional.of(alice));
        when(codeRepositoryRepository.findByUserOrderByCreatedAtDesc(alice)).thenReturn(List.of(alices));
        when(codeRepositoryRepository.findByDemoTrueOrderByCreatedAtAsc()).thenReturn(List.of(demo));

        List<RepositoryDto> repositories = service.listForUser(alice.getId());

        assertThat(repositories).extracting(RepositoryDto::githubRepo).containsExactly("app", "requests");
        assertThat(repositories).extracting(RepositoryDto::demo).containsExactly(false, true);
    }

    @Test
    void anyoneCanReadTheDemoButNotAnotherUsersRepository() {
        CodeRepository demo = demo();
        CodeRepository bobs = ownedBy(bob, "private-app");

        assertThat(service.findReadable(alice.getId(), demo.getId())).isSameAs(demo);
        assertThat(service.findReadable(bob.getId(), bobs.getId())).isSameAs(bobs);
        assertThatThrownBy(() -> service.findReadable(alice.getId(), bobs.getId()))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void theDemoIsReadOnlyForEveryone() {
        CodeRepository demo = demo();

        assertThatThrownBy(() -> service.findOwned(alice.getId(), demo.getId()))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.getMessage()).contains("read-only");
                });
    }

    @Test
    void onlyTheOwnerCanActOnTheirRepository() {
        CodeRepository alices = ownedBy(alice, "app");

        assertThat(service.findOwned(alice.getId(), alices.getId())).isSameAs(alices);
        assertThatThrownBy(() -> service.findOwned(bob.getId(), alices.getId()))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void anUnknownRepositoryIsNotFound() {
        UUID missing = UUID.randomUUID();
        when(codeRepositoryRepository.findById(missing)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findReadable(alice.getId(), missing))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }
}

package io.jobcopilot.resumeassistant.domain.user.repository;

import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.types.common.PageResult;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository {
    User save(User user);

    Optional<User> findById(UUID id);

    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    PageResult<User> findAll(int page, int size);

    long count();

    /**
     * Locks the named accounts and every active administrator until the transaction ends. All administrative
     * changes take this one lock set in the same order, so they are serialized and cannot deadlock.
     */
    void lockForAdminChange(Collection<UUID> accountIds);

    /** Reads without locking; call {@link #lockForAdminChange} first when the answer guards a change. */
    List<UUID> findActiveAdminIds();
}

package io.jobcopilot.resumeassistant.domain.user.repository;

import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.types.common.PageResult;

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

    /** Locks the rows of every active administrator until the transaction ends and returns their ids. */
    List<UUID> lockActiveAdminIds();
}

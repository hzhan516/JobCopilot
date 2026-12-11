package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.user;

import io.jobcopilot.resumeassistant.infrastructure.persistence.entity.user.UserJpaEntity;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import io.jobcopilot.resumeassistant.types.enums.UserStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface JpaUserRepository extends JpaRepository<UserJpaEntity, UUID> {

    Optional<UserJpaEntity> findByEmail(String email);

    boolean existsByEmail(String email);

    // Row locks serialize concurrent admin changes so two of them cannot each leave the other as the last admin.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u.id from UserJpaEntity u where u.role = :role and u.status = :status")
    List<UUID> lockIdsByRoleAndStatus(@Param("role") UserRole role, @Param("status") UserStatus status);
}

package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.user;

import io.jobcopilot.resumeassistant.infrastructure.persistence.entity.user.UserJpaEntity;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import io.jobcopilot.resumeassistant.types.enums.UserStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface JpaUserRepository extends JpaRepository<UserJpaEntity, UUID> {

    Optional<UserJpaEntity> findByEmail(String email);

    boolean existsByEmail(String email);

    // Native so that FOR UPDATE and the lock order are guaranteed for a plain id projection.
    @Query(value = "select id from users where id in (:ids) or (role = 'ADMIN' and status = 'ACTIVE') "
            + "order by id for update", nativeQuery = true)
    List<UUID> lockAccountsAndActiveAdmins(@Param("ids") Collection<UUID> ids);

    @Query("select u.id from UserJpaEntity u where u.role = :role and u.status = :status")
    List<UUID> findIdsByRoleAndStatus(@Param("role") UserRole role, @Param("status") UserStatus status);
}

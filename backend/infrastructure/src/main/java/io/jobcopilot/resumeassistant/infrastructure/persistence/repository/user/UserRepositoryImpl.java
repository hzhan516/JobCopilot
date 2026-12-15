package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.user;

import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.infrastructure.persistence.entity.user.UserJpaEntity;
import io.jobcopilot.resumeassistant.infrastructure.persistence.mapper.UserPersistenceMapper;
import io.jobcopilot.resumeassistant.types.common.PageResult;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import io.jobcopilot.resumeassistant.types.enums.UserStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 用户仓库实现 / User repository implementation
 */
@Repository
@RequiredArgsConstructor
public class UserRepositoryImpl implements UserRepository {

    private final JpaUserRepository jpaRepository;
    private final UserPersistenceMapper mapper;

    /**
     * 保存用户 / Save user
     */
    @Override
    public User save(User user) {
        UserJpaEntity entity = mapper.toJpaEntity(user);
        if (!jpaRepository.existsById(user.getId())) {
            entity.setVersion(null);
        }
        // Flushed so the returned aggregate carries the new version the next request has to present.
        return mapper.toDomain(jpaRepository.saveAndFlush(entity));
    }

    /**
     * 根据 ID 查询用户 / Find user by ID
     */
    @Override
    public Optional<User> findById(UUID id) {
        return jpaRepository.findById(id).map(mapper::toDomain);
    }

    /**
     * 根据邮箱查询用户 / Find user by email
     */
    @Override
    public Optional<User> findByEmail(String email) {
        return jpaRepository.findByEmail(email).map(mapper::toDomain);
    }

    /**
     * 检查邮箱是否已存在 / Check if email exists
     */
    @Override
    public boolean existsByEmail(String email) {
        return jpaRepository.existsByEmail(email);
    }

    @Override
    public PageResult<User> findAll(int page, int size) {
        var springPage = jpaRepository.findAll(PageRequest.of(page, size));
        return PageResult.of(
                springPage.map(mapper::toDomain).getContent(),
                page, size, springPage.getTotalElements());
    }

    @Override
    public long count() {
        return jpaRepository.count();
    }

    @Override
    public void lockForAdminChange(Collection<UUID> accountIds) {
        jpaRepository.lockAccountsAndActiveAdmins(accountIds);
    }

    @Override
    public List<UUID> findActiveAdminIds() {
        return jpaRepository.findIdsByRoleAndStatus(UserRole.ADMIN, UserStatus.ACTIVE);
    }
}

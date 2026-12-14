package io.jobcopilot.resumeassistant.api.admin.facade;

import io.jobcopilot.resumeassistant.api.admin.dto.AdminUserListRequest;
import io.jobcopilot.resumeassistant.api.admin.dto.AdminUserResponse;
import io.jobcopilot.resumeassistant.types.common.PageResult;

import java.util.UUID;

/**
 * Administrative account operations. Every change re-checks the acting administrator inside its transaction,
 * and a non-null {@code expectedVersion} that no longer matches the account is refused as a conflict.
 */
public interface AdminUserFacade {
    PageResult<AdminUserResponse> listUsers(AdminUserListRequest request);
    AdminUserResponse getUserDetail(UUID id);
    AdminUserResponse updateUserRole(UUID id, String role, UUID adminUserId, Long expectedVersion);

    /** Moves an account between ACTIVE and SUSPENDED; it can neither delete nor restore one. */
    AdminUserResponse updateUserStatus(UUID id, String status, UUID adminUserId, Long expectedVersion);

    /** Soft delete only. Repeating it on a deleted account changes nothing. */
    void deleteUser(UUID id, UUID adminUserId, String adminPassword, Long expectedVersion);

    /** Brings a deleted account back as SUSPENDED, so access returns only through an explicit activation. */
    AdminUserResponse restoreUser(UUID id, UUID adminUserId, String adminPassword, Long expectedVersion);

    /** Validates a permanent deletion request and then refuses it: permanent deletion is paused. */
    void purgeUser(UUID id, UUID adminUserId, String adminPassword, Long expectedVersion, String intent);
}

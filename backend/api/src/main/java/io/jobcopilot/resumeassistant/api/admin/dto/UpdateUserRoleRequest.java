package io.jobcopilot.resumeassistant.api.admin.dto;

import jakarta.validation.constraints.NotNull;

/** @param expectedVersion the account version the administrator saw; optional for older clients */
public record UpdateUserRoleRequest(@NotNull String role, Long expectedVersion) {}

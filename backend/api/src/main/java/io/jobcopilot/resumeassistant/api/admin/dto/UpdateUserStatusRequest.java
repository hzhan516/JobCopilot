package io.jobcopilot.resumeassistant.api.admin.dto;

import jakarta.validation.constraints.NotNull;

/** @param expectedVersion the account version the administrator saw; optional for older clients */
public record UpdateUserStatusRequest(@NotNull String status, Long expectedVersion) {}

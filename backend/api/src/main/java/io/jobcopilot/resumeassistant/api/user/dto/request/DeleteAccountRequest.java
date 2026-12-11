package io.jobcopilot.resumeassistant.api.user.dto.request;

/**
 * Confirms a permanent account deletion.
 *
 * @param email the caller's own email address, typed by hand
 */
public record DeleteAccountRequest(String email) {
}

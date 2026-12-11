package io.jobcopilot.resumeassistant.domain.admin.entity;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A committed business failure kept for administrators. It outlives later
 * retries, which overwrite the status of the job or conversation itself.
 *
 * @param attemptId identifies one real attempt and deduplicates re-deliveries
 */
public record OperationalError(
        UUID id,
        Source source,
        String errorCode,
        String correlationId,
        String attemptId,
        String summary,
        LocalDateTime occurredAt) {

    public enum Source { JOB, AI_REPLY }

    private static final int MAX_CODE_LENGTH = 64;
    private static final int MAX_SUMMARY_LENGTH = 200;
    private static final String MASK = "***";
    // Bounds regex backtracking; the summary keeps far less than this.
    private static final int MAX_SCANNED_LENGTH = 2_000;
    private static final Pattern URL_USER_INFO = Pattern.compile("(?<=://)[^\\s/@]+@");
    private static final Pattern URL_QUERY = Pattern.compile("(?<=\\?)[^\\s]+");
    private static final Pattern SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)\\b([\\w-]*?(?:authorization|api[_-]?key|token|password|secret|secret[_-]?key|access[_-]?key))([\"']?\\s*[=:]\\s*[\"']?)((bearer|basic)\\s+)?[^\\s,;&\"']+");
    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?i)(bearer|basic)\\s+[A-Za-z0-9+/=._-]{8,}|bearer\\s+\\S+|sk-[A-Za-z0-9_-]{8,}|AIza[A-Za-z0-9_-]{20,}|eyJ[A-Za-z0-9_.-]{20,}");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    /** Builds a new event, bounding and redacting everything that came from outside. */
    public static OperationalError of(Source source, String errorCode, String correlationId,
                                      String attemptId, String rawSummary, LocalDateTime occurredAt) {
        return new OperationalError(UUID.randomUUID(), source, sanitizeCode(errorCode), correlationId,
                attemptId, sanitizeSummary(rawSummary), occurredAt);
    }

    private static String sanitizeCode(String code) {
        if (code == null || code.isBlank()) {
            return "UNKNOWN";
        }
        return truncate(code.replaceAll("[^A-Za-z0-9_.-]", "_"), MAX_CODE_LENGTH);
    }

    private static String sanitizeSummary(String raw) {
        if (raw == null) {
            return "";
        }
        String text = truncate(raw, MAX_SCANNED_LENGTH).replaceAll("[\\p{Cntrl}]+", " ");
        text = URL_USER_INFO.matcher(text).replaceAll("");
        text = URL_QUERY.matcher(text).replaceAll(MASK);
        text = SECRET_ASSIGNMENT.matcher(text).replaceAll("$1$2" + MASK);
        text = SECRET_VALUE.matcher(text).replaceAll(MASK);
        text = EMAIL.matcher(text).replaceAll(MASK);
        return truncate(text, MAX_SUMMARY_LENGTH);
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}

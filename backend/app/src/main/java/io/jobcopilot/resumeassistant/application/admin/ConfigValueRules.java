package io.jobcopilot.resumeassistant.application.admin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jobcopilot.resumeassistant.domain.admin.exception.AdminOperationException;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What a dynamic configuration value may be, decided by the server-stored key and type.
 * Values arrive as strings from the console and are stored as JSONB strings.
 */
final class ConfigValueRules {

    record Range(long min, long max) {
    }

    private static final Map<String, Range> INTEGERS = Map.of(
            "chat.contextWindow", new Range(1, 100_000_000),
            "chat.compactThreshold", new Range(1, 100),
            "captcha.tolerance", new Range(0, 50),
            "captcha.maxAttempts", new Range(1, 100),
            "captcha.tokenExpiry", new Range(30, 86_400),
            "emailVerification.codeExpiry", new Range(30, 86_400),
            "rateLimit.api", new Range(1, 1_000_000),
            "rateLimit.auth", new Range(1, 1_000_000));

    private static final Map<String, List<String>> CHOICES = Map.of(
            "log.backendLevel", List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR"),
            // Python logging has no TRACE level.
            "log.aiServiceLevel", List.of("DEBUG", "INFO", "WARN", "ERROR"));

    private static final List<String> MODEL_KEYS =
            List.of("llm.textModel", "llm.visionModel", "llm.embeddingModel");

    private static final int MAX_MODEL_LENGTH = 200;
    private static final Pattern INTEGER = Pattern.compile("-?\\d{1,18}");
    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?([eE][+-]?\\d{1,3})?");
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private ConfigValueRules() {
    }

    static Range rangeOf(String key) {
        return INTEGERS.get(key);
    }

    static List<String> choicesOf(String key) {
        return CHOICES.get(key);
    }

    static boolean isValid(String key, String type, String value) {
        try {
            check(key, type, value);
            return true;
        } catch (AdminOperationException e) {
            return false;
        }
    }

    /** @throws AdminOperationException naming the rule broken; the value itself is never echoed */
    static void check(String key, String type, String value) {
        String text = value == null ? "" : value;
        Range range = INTEGERS.get(key);
        List<String> choices = CHOICES.get(key);
        if (range != null) {
            require(INTEGER.matcher(text).matches()
                            && Long.parseLong(text) >= range.min() && Long.parseLong(text) <= range.max(),
                    "integer", key, range.min(), range.max());
        } else if (choices != null) {
            require(choices.contains(text), "choice", key, String.join(", ", choices));
        } else if (MODEL_KEYS.contains(key)) {
            require(!text.isBlank() && text.equals(text.strip()) && text.length() <= MAX_MODEL_LENGTH,
                    "text", key, MAX_MODEL_LENGTH);
        } else {
            checkType(key, type, value);
        }
    }

    private static void checkType(String key, String type, String value) {
        String text = value == null ? "" : value;
        switch (type) {
            case "BOOLEAN" -> require(text.equals("true") || text.equals("false"), "boolean", key);
            case "NUMBER" -> require(NUMBER.matcher(text).matches()
                    && Double.isFinite(Double.parseDouble(text)), "number", key);
            case "STRING" -> require(value != null, "text", key, MAX_MODEL_LENGTH);
            case "JSON" -> require(isJsonContainer(text), "json", key);
            default -> require(false, "type", key);
        }
    }

    private static boolean isJsonContainer(String text) {
        try {
            JsonNode node = JSON.readTree(text);
            return node != null && node.isContainerNode();
        } catch (JsonProcessingException e) {
            return false;
        }
    }

    private static void require(boolean valid, String rule, Object... args) {
        if (!valid) {
            throw new AdminOperationException("admin.config.invalid." + rule, args);
        }
    }
}

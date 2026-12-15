package io.jobcopilot.resumeassistant.configuration.schema;

/**
 * A refusal to start: the message is safe to log because it names settings and catalog objects only.
 */
public class SchemaUpgradeException extends IllegalStateException {

    SchemaUpgradeException(String message) {
        super(message);
    }

    SchemaUpgradeException(String message, Throwable cause) {
        super(message, cause);
    }
}

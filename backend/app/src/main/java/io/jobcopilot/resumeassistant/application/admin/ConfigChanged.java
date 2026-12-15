package io.jobcopilot.resumeassistant.application.admin;

/** In-process event raised inside the transaction that changed a configuration value. */
record ConfigChanged(String key) {
}

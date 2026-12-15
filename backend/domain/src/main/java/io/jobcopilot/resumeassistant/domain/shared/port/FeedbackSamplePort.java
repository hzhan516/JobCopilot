package io.jobcopilot.resumeassistant.domain.shared.port;

import java.util.UUID;

/** Training samples the AI service buffers per user until the next training run. */
public interface FeedbackSamplePort {

    void removeSamples(UUID userId);
}

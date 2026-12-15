package io.jobcopilot.resumeassistant.api.user.facade;

import java.util.Optional;

/** Lets the AI service register work before it calls a model or produces a side effect. */
public interface WorkPermitFacade {

    /** @return the permit id, empty when the named account or entity may no longer be worked on */
    Optional<String> begin(String userId, String resumeVersionId, String jobId, String conversationId);

    boolean isActive(String workId);

    void finish(String workId);
}

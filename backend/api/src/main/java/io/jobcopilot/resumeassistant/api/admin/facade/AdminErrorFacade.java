package io.jobcopilot.resumeassistant.api.admin.facade;

import java.util.List;

public interface AdminErrorFacade {
    /** Newest first, formatted for the list-of-strings admin errors contract. */
    List<String> recentErrors();

    void purgeExpired();
}

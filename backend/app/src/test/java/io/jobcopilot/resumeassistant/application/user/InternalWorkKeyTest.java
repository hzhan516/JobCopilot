package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.api.user.facade.WorkPermitFacade;
import io.jobcopilot.resumeassistant.trigger.http.controller.internal.InternalWorkController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class InternalWorkKeyTest {

    @Test
    @DisplayName("Production refuses to start without the key the AI consumers need")
    void productionNeedsTheInternalKey() {
        MockEnvironment production = new MockEnvironment();
        production.setActiveProfiles("prod");

        assertThatThrownBy(() -> new InternalWorkController(mock(WorkPermitFacade.class), " ", production))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("INTERNAL_API_KEY");
        assertThatCode(() -> new InternalWorkController(mock(WorkPermitFacade.class), " ", new MockEnvironment()))
                .doesNotThrowAnyException();
    }
}

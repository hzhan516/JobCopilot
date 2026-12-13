package io.jobcopilot.resumeassistant.application.embedding;

import io.jobcopilot.resumeassistant.domain.embedding.port.VectorGenerationPort;
import io.jobcopilot.resumeassistant.domain.resume.service.VectorGenerationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Vector generation never fails the caller, so the log is the only trace of a missing vector. */
@ExtendWith(OutputCaptureExtension.class)
class VectorGenerationFailureLoggingTest {

    private static final VectorGenerationPort FAILING_PORT = (referenceId, entityType, text) -> {
        throw new IllegalStateException("embedding provider down");
    };

    private final VectorGenerationService service = new VectorGenerationService(FAILING_PORT);
    private final UUID id = UUID.randomUUID();

    @Test
    void logsAFailedResumeVector(CapturedOutput output) {
        service.generateForResume(id, "resume text");

        assertThat(output).contains("RESUME", id.toString(), "embedding provider down")
                .doesNotContain("resume text");
    }

    @Test
    void logsAFailedJobVector(CapturedOutput output) {
        service.generateForJob(id, "job text");

        assertThat(output).contains("JOB", id.toString(), "embedding provider down")
                .doesNotContain("job text");
    }
}

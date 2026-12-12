package io.jobcopilot.resumeassistant.configuration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** Collectors classify a line by its stream, so severity has to decide the stream. */
@ExtendWith(OutputCaptureExtension.class)
class LogStreamRoutingTest {

    @Configuration(proxyBeanMethods = false)
    static class NoBeans {
    }

    @Test
    @DisplayName("Only warnings and errors reach standard error")
    void routesBySeverity(CapturedOutput output) {
        try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(NoBeans.class)
                .web(WebApplicationType.NONE)
                // Console appenders only, so the test leaves no log files behind.
                .profiles("test")
                .run()) {
            var log = LoggerFactory.getLogger(LogStreamRoutingTest.class);
            log.info("routing-info");
            log.warn("routing-warn");
            log.error("routing-error");
        }

        assertThat(output.getOut()).containsOnlyOnce("routing-info")
                .doesNotContain("routing-warn", "routing-error");
        assertThat(output.getErr()).containsOnlyOnce("routing-warn").containsOnlyOnce("routing-error")
                .doesNotContain("routing-info");
    }
}

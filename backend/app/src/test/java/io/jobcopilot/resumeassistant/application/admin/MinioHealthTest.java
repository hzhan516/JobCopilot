package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.api.admin.dto.ComponentHealthResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("MinIO Health Tests")
class MinioHealthTest {

    private static final String PROBE_URL = "http://ai:8000/admin/minio-health";

    private final RestTemplate restTemplate = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate)
            .ignoreExpectOrder(true).build();
    private AdminSystemFacadeImpl facade;

    @BeforeEach
    void setUp() {
        facade = new AdminSystemFacadeImpl(null, null, null, null, null, null, null, null, null, restTemplate);
        ReflectionTestUtils.setField(facade, "aiServiceUrl", "http://ai:8000");
    }

    @Test
    @DisplayName("Ready probe result is reported as ready")
    void ready() {
        respondToProbe("{\"status\":\"ready\"}");

        ComponentHealthResponse health = facade.getHealth();

        assertThat(health.minioStatus()).isEqualTo("ready");
        assertThat(health.minio()).isTrue();
    }

    @Test
    @DisplayName("A failed MinIO check is reported as unavailable")
    void unavailable() {
        respondToProbe("{\"status\":\"unavailable\"}");

        ComponentHealthResponse health = facade.getHealth();

        assertThat(health.minioStatus()).isEqualTo("unavailable");
        assertThat(health.minio()).isFalse();
    }

    @Test
    @DisplayName("An unreachable probe or unexpected answer is unknown")
    void unknown() {
        server.expect(manyTimes(), requestTo(PROBE_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(manyTimes(), anything()).andRespond(withSuccess());

        ComponentHealthResponse health = facade.getHealth();

        assertThat(health.minioStatus()).isEqualTo("unknown");
        assertThat(health.minio()).isFalse();
    }

    private void respondToProbe(String body) {
        server.expect(manyTimes(), requestTo(PROBE_URL))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        server.expect(manyTimes(), anything()).andRespond(withSuccess());
    }
}

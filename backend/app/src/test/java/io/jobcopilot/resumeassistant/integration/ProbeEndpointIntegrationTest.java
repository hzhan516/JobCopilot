package io.jobcopilot.resumeassistant.integration;

import io.jobcopilot.resumeassistant.configuration.AiChatSchemaHealthIndicator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.actuate.health.Health;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;

@DisplayName("Orchestrator probe endpoints")
class ProbeEndpointIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    /** The test schema comes from Hibernate, not Flyway, so the real indicator would report DOWN. */
    @MockitoBean(name = "aiChatSchema")
    private AiChatSchemaHealthIndicator schema;

    @Test
    void livenessAndReadinessAreAnonymousAndIgnoreOptionalDependencies() {
        when(schema.getHealth(anyBoolean())).thenReturn(Health.up().build());
        when(schema.health()).thenReturn(Health.up().build());

        for (String probe : new String[] {"liveness", "readiness"}) {
            var response = restTemplate.getForEntity("/actuator/health/" + probe, String.class);

            assertThat(response.getStatusCode()).as(probe).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody()).contains("\"UP\"");
        }
        // No Redis or RabbitMQ runs here, so the aggregate view is what reports them.
        assertThat(restTemplate.getForEntity("/actuator/health", String.class).getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }
}

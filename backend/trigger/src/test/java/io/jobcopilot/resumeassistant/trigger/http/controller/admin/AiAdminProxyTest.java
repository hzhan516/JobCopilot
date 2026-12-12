package io.jobcopilot.resumeassistant.trigger.http.controller.admin;

import io.jobcopilot.resumeassistant.domain.admin.exception.AiAdminException;
import io.jobcopilot.resumeassistant.domain.admin.exception.AiAdminException.Reason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestTemplate;

import java.net.ConnectException;
import java.net.SocketTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("AI admin proxy")
class AiAdminProxyTest {

    private final RestTemplate restTemplate = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
    private final AiAdminProxy proxy = new AiAdminProxy(restTemplate, "http://ai:8000/", "internal-key");

    private void upstream(String path, ResponseCreator response) {
        server.expect(requestTo("http://ai:8000" + path))
                .andExpect(header("X-Internal-API-Key", "internal-key"))
                .andRespond(response);
    }

    private void assertReason(ResponseCreator response, Reason reason) {
        server.reset();
        upstream("/admin/status", response);
        assertThatThrownBy(() -> proxy.exchange(HttpMethod.GET, "/admin/status", null))
                .isInstanceOfSatisfying(AiAdminException.class,
                        failure -> assertThat(failure.getReason()).isEqualTo(reason));
    }

    @Test
    void returnsTheUpstreamBodyOnSuccess() {
        upstream("/admin/status", withSuccess().body("{\"a\":1}"));

        assertThat(proxy.exchange(HttpMethod.GET, "/admin/status", null).getBody()).isEqualTo("{\"a\":1}");
    }

    @Test
    void tellsRejectionsApartFromServiceFailures() {
        assertReason(withStatus(HttpStatus.UNAUTHORIZED), Reason.SERVICE_AUTH_FAILED);
        assertReason(withStatus(HttpStatus.FORBIDDEN), Reason.SERVICE_AUTH_FAILED);
        assertReason(withStatus(HttpStatus.BAD_REQUEST), Reason.REJECTED);
        assertReason(withStatus(HttpStatus.NOT_FOUND), Reason.NOT_FOUND);
        assertReason(withStatus(HttpStatus.CONFLICT), Reason.CONFLICT);
        assertReason(withStatus(HttpStatus.INTERNAL_SERVER_ERROR), Reason.UPSTREAM_ERROR);
        assertReason(withException(new ConnectException("refused")), Reason.UNAVAILABLE);
        assertReason(withException(new SocketTimeoutException("Read timed out")), Reason.TIMEOUT);
    }

    @Test
    void onlyARejectedQueueNameIsReportedAsUnknownQueue() {
        upstream("/admin/queue/purge/ai.queue.nope", withStatus(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> proxy.queueOperation("purge", "ai.queue.nope"))
                .isInstanceOfSatisfying(AiAdminException.class, failure -> {
                    assertThat(failure.getReason()).isEqualTo(Reason.UNKNOWN_QUEUE);
                    assertThat(failure.getArgs()).containsExactly("ai.queue.nope");
                });
    }

    @Test
    void refusesAQueueNameThatCouldRewriteTheUpstreamPath() {
        assertThatThrownBy(() -> proxy.queueOperation("purge", "a?x={y}"))
                .isInstanceOfSatisfying(AiAdminException.class,
                        failure -> assertThat(failure.getReason()).isEqualTo(Reason.UNKNOWN_QUEUE));
        server.verify();
    }
}

package io.jobcopilot.resumeassistant.trigger.http.controller.admin;

import io.jobcopilot.resumeassistant.domain.admin.exception.AiAdminException;
import io.jobcopilot.resumeassistant.domain.admin.exception.AiAdminException.Reason;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.net.SocketTimeoutException;
import java.util.regex.Pattern;

/**
 * The single path from the admin console to the AI service. Upstream bodies and addresses are
 * logged here at most by status, and never forwarded on failure.
 */
@Slf4j
@Component
public class AiAdminProxy {

    private static final Pattern QUEUE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    private final RestTemplate restTemplate;
    private final String baseUrl;
    private final String internalApiKey;

    public AiAdminProxy(RestTemplate restTemplate,
                        @Value("${ai.service.base-url}") String baseUrl,
                        @Value("${app.internal-api-key}") String internalApiKey) {
        this.restTemplate = restTemplate;
        this.baseUrl = baseUrl.replaceAll("/$", "");
        this.internalApiKey = internalApiKey;
    }

    public ResponseEntity<String> exchange(HttpMethod method, String path, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (internalApiKey != null && !internalApiKey.isBlank()) {
            headers.set("X-Internal-API-Key", internalApiKey);
        }
        log.debug("Proxying AI admin request: {} {}", method, path);
        try {
            return restTemplate.exchange(baseUrl + path, method, new HttpEntity<>(body, headers), String.class);
        } catch (HttpStatusCodeException e) {
            log.warn("AI admin request {} {} returned {}", method, path, e.getStatusCode().value());
            throw new AiAdminException(reasonFor(HttpStatus.resolve(e.getStatusCode().value())));
        } catch (ResourceAccessException e) {
            boolean timedOut = e.getCause() instanceof SocketTimeoutException;
            log.warn("AI admin request {} {} failed: {}", method, path, e.getMessage());
            throw new AiAdminException(timedOut ? Reason.TIMEOUT : Reason.UNAVAILABLE);
        } catch (RestClientException e) {
            log.warn("AI admin request {} {} returned an unreadable response", method, path, e);
            throw new AiAdminException(Reason.UPSTREAM_ERROR);
        }
    }

    /** Runs {@code purge} or {@code retry-dlq}; only here does a rejection mean the queue is unknown. */
    public ResponseEntity<String> queueOperation(String operation, String queue) {
        if (!QUEUE_NAME.matcher(queue).matches()) {
            throw new AiAdminException(Reason.UNKNOWN_QUEUE, queue);
        }
        try {
            return exchange(HttpMethod.POST, "/admin/queue/" + operation + "/" + queue, null);
        } catch (AiAdminException e) {
            if (e.getReason() == Reason.REJECTED) {
                throw new AiAdminException(Reason.UNKNOWN_QUEUE, queue);
            }
            throw e;
        }
    }

    private static Reason reasonFor(HttpStatus status) {
        if (status == null || status.is5xxServerError()) {
            return Reason.UPSTREAM_ERROR;
        }
        return switch (status) {
            // The browser must never see these: it would treat its own session as expired.
            case UNAUTHORIZED, FORBIDDEN -> Reason.SERVICE_AUTH_FAILED;
            case NOT_FOUND -> Reason.NOT_FOUND;
            case CONFLICT -> Reason.CONFLICT;
            default -> Reason.REJECTED;
        };
    }
}

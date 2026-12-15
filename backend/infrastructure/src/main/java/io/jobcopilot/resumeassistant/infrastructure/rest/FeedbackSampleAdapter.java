package io.jobcopilot.resumeassistant.infrastructure.rest;

import io.jobcopilot.resumeassistant.domain.shared.port.FeedbackSamplePort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.UUID;

/** Asks the AI service, which owns the training buffer, to drop a user's samples. */
@Component
public class FeedbackSampleAdapter implements FeedbackSamplePort {

    private final RestTemplate restTemplate;
    private final String baseUrl;

    public FeedbackSampleAdapter(RestTemplate restTemplate, @Value("${ai.service.base-url}") String baseUrl) {
        this.restTemplate = restTemplate;
        this.baseUrl = baseUrl;
    }

    @Override
    public void removeSamples(UUID userId) {
        restTemplate.delete(baseUrl + "/admin/feedback-samples/{userId}", userId);
    }
}

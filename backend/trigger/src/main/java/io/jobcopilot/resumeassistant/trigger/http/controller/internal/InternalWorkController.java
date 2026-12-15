package io.jobcopilot.resumeassistant.trigger.http.controller.internal;

import io.jobcopilot.resumeassistant.api.common.dto.ApiResponse;
import io.jobcopilot.resumeassistant.api.user.facade.WorkPermitFacade;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Service-to-service only: the AI service registers its work here, authenticated by the shared key. */
@RestController
@RequestMapping("/internal/ai/work")
public class InternalWorkController {

    private static final String KEY_HEADER = "X-Internal-API-Key";

    private final WorkPermitFacade permits;
    private final String apiKey;
    private final boolean production;

    public InternalWorkController(WorkPermitFacade permits, @Value("${app.internal-api-key:}") String apiKey,
                                  Environment environment) {
        this.permits = permits;
        this.apiKey = apiKey;
        this.production = environment.acceptsProfiles(Profiles.of("prod"));
        // Without it every consumer would be refused and all AI processing would silently stand still.
        if (production && apiKey.isBlank()) {
            throw new IllegalStateException("INTERNAL_API_KEY is required with the prod profile");
        }
    }

    @PostMapping
    public ApiResponse<WorkPermit> begin(@RequestHeader(name = KEY_HEADER, required = false) String key,
                                         @RequestBody WorkRequest request) {
        authenticate(key);
        return ApiResponse.success(permits
                .begin(request.userId(), request.resumeId(), request.jobId(), request.conversationId())
                .map(workId -> new WorkPermit(true, workId))
                .orElseGet(() -> new WorkPermit(false, null)));
    }

    @GetMapping("/{workId}")
    public ApiResponse<WorkState> state(@RequestHeader(name = KEY_HEADER, required = false) String key,
                                        @PathVariable String workId) {
        authenticate(key);
        return ApiResponse.success(new WorkState(permits.isActive(workId)));
    }

    @DeleteMapping("/{workId}")
    public ApiResponse<Void> finish(@RequestHeader(name = KEY_HEADER, required = false) String key,
                                    @PathVariable String workId) {
        authenticate(key);
        permits.finish(workId);
        return ApiResponse.success(null);
    }

    // The global handler would report it as a server error.
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Void> refused(ResponseStatusException refusal) {
        return ResponseEntity.status(refusal.getStatusCode()).build();
    }

    private void authenticate(String key) {
        // Without a configured key only local development is served, matching the AI service's ENV=dev rule.
        boolean accepted = apiKey.isBlank() ? !production : key != null && MessageDigest.isEqual(
                apiKey.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8));
        if (!accepted) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    public record WorkRequest(String userId, String resumeId, String jobId, String conversationId) {
    }

    public record WorkPermit(boolean granted, String workId) {
    }

    public record WorkState(boolean active) {
    }
}

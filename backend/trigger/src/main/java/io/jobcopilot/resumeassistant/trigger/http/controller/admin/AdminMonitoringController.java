package io.jobcopilot.resumeassistant.trigger.http.controller.admin;

import io.jobcopilot.resumeassistant.api.admin.facade.AdminErrorFacade;
import io.jobcopilot.resumeassistant.api.common.dto.ApiResponse;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 管理端监控 API / Admin monitoring API */
@RestController
@RequestMapping("/api/admin/v1/monitoring")
@RequiredArgsConstructor
public class AdminMonitoringController {

    private final MeterRegistry meterRegistry;
    private final AiAdminProxy aiProxy;
    private final AdminErrorFacade errorFacade;

    @GetMapping("/metrics")
    public ApiResponse<Map<String, Object>> getMetrics() {
        var regCounter = meterRegistry.find("jobcopilot.users.registrations").counter();
        var aiTimer = meterRegistry.find("jobcopilot.ai.parsing.duration").timer();
        var publishFailures = meterRegistry.find("jobcopilot.config.publish.failures").counter();
        return ApiResponse.success(Map.of(
                "configPublishFailures", publishFailures != null ? publishFailures.count() : 0,
                "registrations", regCounter != null ? regCounter.count() : 0,
                "aiParsingCount", aiTimer != null ? aiTimer.count() : 0
        ));
    }

    @GetMapping("/errors")
    public ApiResponse<java.util.List<String>> getErrors() {
        return ApiResponse.success(errorFacade.recentErrors());
    }

    @GetMapping("/queues")
    public ResponseEntity<String> getQueues() {
        return aiProxy.exchange(HttpMethod.GET, "/admin/queue-stats", null);
    }

    @PostMapping("/queues/{name}/purge")
    public ResponseEntity<String> purgeQueue(@PathVariable String name) {
        return aiProxy.queueOperation("purge", name);
    }

    @PostMapping("/queues/{name}/retry-dlq")
    public ResponseEntity<String> retryDlq(@PathVariable String name) {
        return aiProxy.queueOperation("retry-dlq", name);
    }
}

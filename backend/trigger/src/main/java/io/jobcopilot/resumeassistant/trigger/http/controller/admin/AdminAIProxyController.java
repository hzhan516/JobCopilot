package io.jobcopilot.resumeassistant.trigger.http.controller.admin;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 服务管理端点代理 / Proxy for AI service admin endpoints.
 * <p>
 * 前端统一访问后端 /api/admin/v1/ai/*，由后端转发到 AI 服务 /admin/*，
 * 并附加内部 API Key 进行服务间认证。
 */
@RestController
@RequestMapping("/api/admin/v1/ai")
@RequiredArgsConstructor
public class AdminAIProxyController {

    private final AiAdminProxy aiProxy;

    @GetMapping("/status")
    public ResponseEntity<String> aiStatus() {
        return aiProxy.exchange(HttpMethod.GET, "/admin/status", null);
    }

    @GetMapping("/model/info")
    public ResponseEntity<String> modelInfo() {
        return aiProxy.exchange(HttpMethod.GET, "/admin/model/info", null);
    }

    @GetMapping("/model/history")
    public ResponseEntity<String> modelHistory() {
        return aiProxy.exchange(HttpMethod.GET, "/admin/model/history", null);
    }

    @PostMapping("/model/retrain")
    public ResponseEntity<String> retrain() {
        return aiProxy.exchange(HttpMethod.POST, "/admin/model/retrain", null);
    }

    @PostMapping("/model/rollback")
    public ResponseEntity<String> rollback(@RequestBody String body) {
        return aiProxy.exchange(HttpMethod.POST, "/admin/model/rollback", body);
    }

    @PostMapping("/cache/flush")
    public ResponseEntity<String> flushCache() {
        return aiProxy.exchange(HttpMethod.POST, "/admin/cache/flush", null);
    }

    @GetMapping("/queues")
    public ResponseEntity<String> queueStats() {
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

package com.sentinel.demo.faulty;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Three groups of endpoints:
 * <ul>
 *   <li>{@code /ops/*}: read-only logs, deployments and state, for Sentinel's read-only tools;</li>
 *   <li>{@code /fault/*}: the demo's chaos control;</li>
 *   <li>{@code /admin/*}: state-changing operations, only with the admin token the action server holds.</li>
 * </ul>
 */
@RestController
public class Endpoints {

    private final CheckoutService checkout;
    private final LogBuffer logs;
    private final byte[] adminToken;

    public Endpoints(CheckoutService checkout, LogBuffer logs, @Value("${faulty.admin-token:}") String adminToken) {
        this.checkout = checkout;
        this.logs = logs;
        this.adminToken = adminToken.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/api/checkout")
    public Map<String, Object> checkout() {
        return Map.of("status", "ok", "latencyMs", checkout.checkout());
    }

    @GetMapping("/ops/logs")
    public List<LogBuffer.Line> logs(@RequestParam(defaultValue = "INFO") String level,
                                     @RequestParam(defaultValue = "1800") long sinceSeconds,
                                     @RequestParam(defaultValue = "50") int limit) {
        return logs.recent(level, Duration.ofSeconds(Math.min(sinceSeconds, 86_400)), Math.min(limit, 200));
    }

    @GetMapping("/ops/deployments")
    public List<CheckoutService.Deployment> deployments() {
        return checkout.deployments();
    }

    @GetMapping("/ops/state")
    public Map<String, Object> state() {
        return checkout.state();
    }

    @PostMapping("/fault/bad-release")
    public Map<String, Object> injectBadRelease() {
        checkout.deployBadRelease();
        return checkout.state();
    }

    @PostMapping("/admin/restart")
    public Map<String, Object> restart(@RequestHeader(value = "X-Admin-Token", required = false) String token,
                                       @RequestBody Map<String, Object> body) {
        requireAdmin(token);
        return checkout.restart(((Number) body.getOrDefault("instanceLimit", 1)).intValue());
    }

    @PostMapping("/admin/scale")
    public Map<String, Object> scale(@RequestHeader(value = "X-Admin-Token", required = false) String token,
                                     @RequestBody Map<String, Object> body) {
        requireAdmin(token);
        return checkout.scale(((Number) body.get("replicas")).intValue());
    }

    @PostMapping("/admin/rollback")
    public Map<String, Object> rollback(@RequestHeader(value = "X-Admin-Token", required = false) String token,
                                        @RequestBody Map<String, Object> body) {
        requireAdmin(token);
        return checkout.rollback(String.valueOf(body.get("version")));
    }

    @PostMapping("/admin/cache/clear")
    public Map<String, Object> clearCache(@RequestHeader(value = "X-Admin-Token", required = false) String token,
                                          @RequestBody Map<String, Object> body) {
        requireAdmin(token);
        return checkout.clearCache(String.valueOf(body.get("cacheKey")));
    }

    @PostMapping("/admin/flags/{flag}")
    public Map<String, Object> flag(@RequestHeader(value = "X-Admin-Token", required = false) String token,
                                    @PathVariable String flag, @RequestBody Map<String, Object> body) {
        requireAdmin(token);
        return checkout.toggleFlag(flag, Boolean.TRUE.equals(body.get("enabled")));
    }

    private void requireAdmin(String token) {
        if (adminToken.length == 0 || token == null
                || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), adminToken)) {
            throw new SecurityException("admin token required");
        }
    }

    @ExceptionHandler(SecurityException.class)
    ResponseEntity<Map<String, String>> forbidden(SecurityException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> unavailable(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", e.getMessage()));
    }
}

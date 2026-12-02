package com.platform.api.controller;

import org.springframework.security.access.prepost.PreAuthorize;
import com.platform.application.traffic.TrafficSplitService;
import com.platform.application.traffic.TrafficSplitSummary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * CRUD over an environment's percentage-based traffic-split rules. {@code envId} is always the
 * split's <em>source</em> environment — the one addressed by default — matching
 * {@link MergeController}'s convention for two-environment operations. The actual per-user routing
 * decision this config drives lives in {@code com.platform.application.traffic.TrafficSplitResolver}
 * (called from the Voiceflow-compatible interact endpoint on every request); this controller only
 * manages the rules themselves.
 */
@RestController
public class TrafficSplitController {

    private final TrafficSplitService trafficSplitService;

    public TrafficSplitController(TrafficSplitService trafficSplitService) {
        this.trafficSplitService = trafficSplitService;
    }

    @GetMapping("/api/v1/environments/{envId}/traffic-splits")
    public List<TrafficSplitSummary> list(@PathVariable UUID envId) {
        return trafficSplitService.listBySource(envId);
    }

    public record CreateTrafficSplitRequest(UUID targetEnvironmentId, int percentage, boolean enabled) {
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/environments/{envId}/traffic-splits")
    public ResponseEntity<TrafficSplitSummary> create(
            @PathVariable UUID envId, @RequestBody CreateTrafficSplitRequest request) {
        TrafficSplitSummary created = trafficSplitService.create(
                envId, request.targetEnvironmentId(), request.percentage(), request.enabled());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    public record UpdateTrafficSplitRequest(UUID targetEnvironmentId, int percentage, boolean enabled) {
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PutMapping("/api/v1/environments/{envId}/traffic-splits/{splitId}")
    public ResponseEntity<TrafficSplitSummary> update(
            @PathVariable UUID envId, @PathVariable UUID splitId, @RequestBody UpdateTrafficSplitRequest request) {
        TrafficSplitSummary updated = trafficSplitService.update(
                envId, splitId, request.targetEnvironmentId(), request.percentage(), request.enabled());
        return ResponseEntity.ok(updated);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @DeleteMapping("/api/v1/environments/{envId}/traffic-splits/{splitId}")
    public ResponseEntity<Void> delete(@PathVariable UUID envId, @PathVariable UUID splitId) {
        trafficSplitService.delete(envId, splitId);
        return ResponseEntity.noContent().build();
    }
}

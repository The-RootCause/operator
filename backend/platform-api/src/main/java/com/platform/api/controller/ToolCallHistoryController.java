package com.platform.api.controller;

import com.platform.application.conversation.ToolCallHistoryEntry;
import com.platform.application.conversation.ToolCallHistoryQueryService;
import com.platform.application.conversation.ToolCallHistoryQueryService.Filter;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Thin pass-through to {@link ToolCallHistoryQueryService}. Read-only: tool-call trace rows are
 * written internally by {@code ChatExecutionService}, never through this REST API. Same
 * plain-list-plus-{@code limit} shape as {@code AuditLogController} — this codebase's only other
 * "history table" endpoint, and the pattern to match rather than inventing a new one.
 */
@RestController
public class ToolCallHistoryController {

    private static final int MAX_LIMIT = 1000;

    private final ToolCallHistoryQueryService toolCallHistoryQueryService;

    public ToolCallHistoryController(ToolCallHistoryQueryService toolCallHistoryQueryService) {
        this.toolCallHistoryQueryService = toolCallHistoryQueryService;
    }

    @GetMapping("/api/v1/environments/{envId}/tool-call-history")
    public List<ToolCallHistoryEntry> list(
            @PathVariable UUID envId,
            @RequestParam(required = false) UUID agentId,
            @RequestParam(required = false) String toolName,
            @RequestParam(required = false) Boolean success,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) Integer limit) {
        int cappedLimit = limit == null || limit <= 0
                ? ToolCallHistoryQueryService.DEFAULT_LIMIT
                : Math.min(limit, MAX_LIMIT);
        Filter filter = new Filter(agentId, toolName, success, from, to);
        return toolCallHistoryQueryService.list(envId, filter, cappedLimit);
    }
}

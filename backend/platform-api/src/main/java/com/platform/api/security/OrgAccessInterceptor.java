package com.platform.api.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Central org-membership enforcement for every {@code /api/v1/**} handler, keyed by path variable:
 * {@code orgId}, {@code projectId}, {@code envId}, {@code kbId}, {@code conflictId}, {@code vectorDatabaseId}, {@code runId} (under {@code /api/v1/function-runs/}),
 * {@code rerankerId}, {@code modelConnectionId}, and {@code id}
 * under {@code /api/v1/conversations/}. Each present variable is resolved to its owning org; an
 * unknown id, ids from different orgs, or a caller who isn't a member → 404
 * ({@link OrgNotFoundException}). Routes with none of these variables (org list/create, auto-join,
 * provider catalog, ...) pass through; body-scoped ones check explicitly in their controller.
 */
public class OrgAccessInterceptor implements HandlerInterceptor {

    private final OrgAccess orgAccess;

    public OrgAccessInterceptor(OrgAccess orgAccess) {
        this.orgAccess = orgAccess;
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        Object raw = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        Map<String, String> vars = raw instanceof Map<?, ?> m ? (Map<String, String>) m : Map.of();
        String path = request.getRequestURI().substring(request.getContextPath().length());

        Set<UUID> orgs = new HashSet<>();
        boolean scoped = false;
        scoped |= resolve(vars.get("orgId"), orgAccess.resolver()::org, orgs);
        scoped |= resolve(vars.get("projectId"), orgAccess.resolver()::ofProject, orgs);
        scoped |= resolve(vars.get("envId"), orgAccess.resolver()::ofEnvironment, orgs);
        scoped |= resolve(vars.get("kbId"), orgAccess.resolver()::ofKnowledgeBase, orgs);
        scoped |= resolve(vars.get("conflictId"), orgAccess.resolver()::ofConflict, orgs);
        scoped |= resolve(vars.get("vectorDatabaseId"), orgAccess.resolver()::ofVectorDatabase, orgs);
        scoped |= resolve(vars.get("rerankerId"), orgAccess.resolver()::ofReranker, orgs);
        scoped |= resolve(vars.get("modelConnectionId"), orgAccess.resolver()::ofModelConnection, orgs);
        if (path.startsWith("/api/v1/function-runs/")) {
            scoped |= resolve(vars.get("runId"), orgAccess.resolver()::ofFunctionRun, orgs);
        }
        if (path.startsWith("/api/v1/conversations/")) {
            scoped |= resolve(vars.get("id"), orgAccess.resolver()::ofConversation, orgs);
        }
        if (!scoped) {
            return true;
        }
        if (orgs.size() != 1) {
            throw new OrgNotFoundException();
        }
        UUID orgId = orgs.iterator().next();
        orgAccess.requireMember(orgId);
        OrgAccess.bind(request, orgId);
        return true;
    }

    /** @return whether the variable was present; adds its org, or a sentinel that forces a 404. */
    private static boolean resolve(String value, Function<UUID, Optional<UUID>> resolver, Set<UUID> orgs) {
        if (value == null) {
            return false;
        }
        UUID id;
        try {
            id = UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new OrgNotFoundException();
        }
        orgs.add(resolver.apply(id).orElseThrow(OrgNotFoundException::new));
        return true;
    }
}

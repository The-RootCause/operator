package com.platform.api.security;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.OrgScopeResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.Optional;
import java.util.UUID;

/**
 * Org-level authorization. Two halves:
 * <ul>
 *   <li><b>Membership (404)</b>: {@link OrgAccessInterceptor} resolves the org from the request's
 *       path variables and calls {@link #requireMember}; the resolved org id is stashed on the
 *       request ({@link #ORG_ATTRIBUTE}). Body-scoped endpoints call {@link #requireMemberOfEnvironment}
 *       / {@link #requireMemberOfApiKeyOrg} directly.</li>
 *   <li><b>Role (403)</b>: {@code @PreAuthorize("@orgAccess.atLeast('ADMIN')")} on controller methods
 *       ({@code @EnableMethodSecurity}) checks the caller's role in that already-resolved org.</li>
 * </ul>
 * Roles are always read live from {@code organization_members}, never from session authorities.
 */
@Component("orgAccess")
public class OrgAccess {

    public static final String ORG_ATTRIBUTE = OrgAccess.class.getName() + ".orgId";

    private final MembershipService membershipService;
    private final OrgScopeResolver scopeResolver;

    public OrgAccess(MembershipService membershipService, OrgScopeResolver scopeResolver) {
        this.membershipService = membershipService;
        this.scopeResolver = scopeResolver;
    }

    public OrgScopeResolver resolver() {
        return scopeResolver;
    }

    /** @return the caller's role in {@code orgId}; throws {@link OrgNotFoundException} for non-members. */
    public OrgRole requireMember(UUID orgId) {
        return currentUserId().flatMap(uid -> membershipService.roleIn(uid, orgId))
                .orElseThrow(OrgNotFoundException::new);
    }

    public void requireMemberOfEnvironment(UUID envId) {
        UUID orgId = scopeResolver.ofEnvironment(envId).orElseThrow(OrgNotFoundException::new);
        requireMember(orgId);
    }

    public void requireMemberOfApiKeyOrg(UUID apiKeyId) {
        UUID orgId = scopeResolver.ofApiKey(apiKeyId).orElseThrow(OrgNotFoundException::new);
        requireMember(orgId);
    }

    /** SpEL entry point: caller has at least {@code role} in the request's resolved org. */
    public boolean atLeast(String role) {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        Object orgId = attrs == null ? null : attrs.getAttribute(ORG_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        if (!(orgId instanceof UUID id)) {
            return false;
        }
        OrgRole required = OrgRole.valueOf(role);
        return currentUserId().flatMap(uid -> membershipService.roleIn(uid, id))
                .map(r -> r.atLeast(required))
                .orElse(false);
    }

    static void bind(HttpServletRequest request, UUID orgId) {
        request.setAttribute(ORG_ATTRIBUTE, orgId);
    }

    private static Optional<UUID> currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return AuthenticatedPrincipals.userId(auth);
    }
}

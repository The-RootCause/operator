package com.platform.api.bff;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.identity.Membership;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.PlatformPrincipal;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The SPA's session probe: {@code 200 {user:{id,name,email}, orgs:[slug...], roles:[ROLE_ORG_<slug>_<ROLE>...]}}
 * or 401. {@code user.id} is the platform user id; orgs/roles are read live from
 * {@code organization_members} (not frozen into the session at login).
 */
@RestController
public class BffSessionController {

    private final MembershipService membershipService;

    public BffSessionController(MembershipService membershipService) {
        this.membershipService = membershipService;
    }

    @GetMapping("/bff/session")
    public ResponseEntity<Map<String, Object>> session(Authentication authentication) {
        Optional<PlatformPrincipal> principal = AuthenticatedPrincipals.platformPrincipal(authentication);
        if (principal.isEmpty()) {
            return ResponseEntity.status(401).build();
        }
        PlatformPrincipal p = principal.get();
        List<Membership> memberships = membershipService.memberships(p.userId());

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", p.userId().toString());
        user.put("name", p.displayName());
        user.put("email", p.email());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("user", user);
        body.put("orgs", memberships.stream().map(Membership::orgSlug).toList());
        body.put("roles", memberships.stream().map(m -> m.role().authority(m.orgSlug())).toList());
        return ResponseEntity.ok(body);
    }
}

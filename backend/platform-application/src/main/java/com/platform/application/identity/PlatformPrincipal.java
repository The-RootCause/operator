package com.platform.application.identity;

import java.io.Serializable;
import java.util.UUID;

/**
 * The one principal shape every login path produces (password form login, OIDC SSO, SAML SSO):
 * the platform's own {@code users.id} plus display attributes. Authorization never reads anything
 * else off the principal — org membership/roles are always looked up live from
 * {@code organization_members} (see {@link MembershipService}), so a stale session can't keep a
 * role that was revoked. Must stay {@link Serializable}: Spring Session JDBC persists the
 * SecurityContext with Java serialization.
 */
public interface PlatformPrincipal extends Serializable {

    UUID userId();

    String email();

    String displayName();
}

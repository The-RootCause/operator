package com.platform.application.identity;

/** Org-level role, ordered by privilege: {@code OWNER > ADMIN > MEMBER}. Stored as its name. */
public enum OrgRole {
    MEMBER,
    ADMIN,
    OWNER;

    public boolean atLeast(OrgRole required) {
        return ordinal() >= required.ordinal();
    }

    /** Authority string kept for {@code /bff/session}'s {@code roles}: {@code ROLE_ORG_<slug>_<ROLE>}. */
    public String authority(String orgSlug) {
        return "ROLE_ORG_" + orgSlug + "_" + name();
    }
}

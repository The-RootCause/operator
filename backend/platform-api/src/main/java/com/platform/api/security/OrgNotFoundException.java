package com.platform.api.security;

import java.util.NoSuchElementException;

/**
 * The org-scoped resource doesn't exist OR the caller isn't a member of its org — deliberately the
 * same 404 either way (via {@code GlobalExceptionHandler}'s NoSuchElementException mapping), so
 * resource ids can't be probed across orgs.
 */
public class OrgNotFoundException extends NoSuchElementException {

    public OrgNotFoundException() {
        super("Not found");
    }
}

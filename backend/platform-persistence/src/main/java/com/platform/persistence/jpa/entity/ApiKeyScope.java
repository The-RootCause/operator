package com.platform.persistence.jpa.entity;

/** Whether an API key is a platform-issued key (for calling this platform's own API) or a
 * customer-supplied provider credential (e.g. an OpenAI key). */
public enum ApiKeyScope {
    PLATFORM,
    PROVIDER
}

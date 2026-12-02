package com.platform.persistence.jpa.entity;

/** Whether a UI edit against an environment becomes a direct commit or a pull request. */
public enum WriteMode {
    DIRECT,
    PULL_REQUEST
}

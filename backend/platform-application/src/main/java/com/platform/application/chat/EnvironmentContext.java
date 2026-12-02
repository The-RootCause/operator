package com.platform.application.chat;

import com.platform.domain.EnvironmentScope;

/**
 * Bundles an {@link EnvironmentScope} with the environment's {@code branch_name} (needed as the
 * outbound webhook payload envelope's {@code environmentAlias}) so both are resolved from a single
 * {@code EnvironmentEntity} fetch (see {@link ChatContextLookup#environmentContextFor}).
 */
record EnvironmentContext(EnvironmentScope scope, String alias) {
}

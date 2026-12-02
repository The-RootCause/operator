package com.platform.sync.git;

import com.platform.domain.GitProvider;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Resolves the {@link GitProviderPort} implementation for a project's {@link GitProvider}. Built
 * from every {@link GitProviderPort} bean present on the classpath — {@code platform-application}
 * wires this as {@code new GitProviderRegistry(ports)} with Spring autowiring a
 * {@code List<GitProviderPort>} of whichever adapter modules (github-sync, gitlab-sync,
 * gitea-sync) are actually on the runtime classpath, so registering a new provider is purely a
 * matter of adding its adapter module as a dependency — no change needed here or in
 * {@code GitWriteService}.
 */
public class GitProviderRegistry {

    private final Map<GitProvider, GitProviderPort> ports;

    public GitProviderRegistry(List<GitProviderPort> ports) {
        this.ports = ports.stream().collect(Collectors.toMap(GitProviderPort::provider, Function.identity()));
    }

    public GitProviderPort forProvider(GitProvider provider) {
        GitProviderPort port = ports.get(provider);
        if (port == null) {
            throw new GitProviderException("No GitProviderPort registered for " + provider
                    + " — is its adapter module on the classpath and wired as a bean?");
        }
        return port;
    }
}

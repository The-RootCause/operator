package com.platform.application.gitprovider;

import com.platform.application.config.GitHubProperties;
import com.platform.application.config.GitLabProperties;
import com.platform.application.config.GiteaProperties;
import com.platform.domain.GitProvider;
import org.springframework.stereotype.Component;

/**
 * The browser-facing web root of each git host, so the API can tell clients where a project's
 * repository lives (and the UI can recognise links to a self-hosted GitLab / Gitea host).
 * Separate from the adapters' API base URLs: a containerized backend reaches Gitea at an internal
 * hostname ({@code GITEA_BASE_URL=http://gitea:3000}) that a browser can't open, so the web URL is
 * its own setting, defaulting to the API base URL.
 *
 * <ul>
 *   <li>{@code github.web-url} / {@code GITHUB_WEB_URL} — default {@code https://github.com}
 *       (set it for GitHub Enterprise Server)</li>
 *   <li>{@code gitlab.web-url} / {@code GITLAB_WEB_URL} — default {@code gitlab.base-url}</li>
 *   <li>{@code gitea.web-url} / {@code GITEA_WEB_URL} — default {@code gitea.base-url}</li>
 * </ul>
 */
@Component
public class GitHostUrls {

    private final String github;
    private final String gitlab;
    private final String gitea;

    public GitHostUrls(GitHubProperties github, GitLabProperties gitlab, GiteaProperties gitea) {
        this.github = trim(github.webUrl());
        this.gitlab = trim(gitlab.webUrl());
        this.gitea = trim(gitea.webUrl());
    }

    /** The host's web root (no trailing slash), or null for no provider. */
    public String hostBaseUrl(GitProvider provider) {
        if (provider == null) {
            return null;
        }
        return switch (provider) {
            case GITHUB -> github;
            case GITLAB -> gitlab;
            case GITEA -> gitea;
            case GITLESS -> null;
        };
    }

    /** {@code <host>/<owner>/<name>}, or null when the project has no repository (gitless). */
    public String repoUrl(GitProvider provider, String owner, String name) {
        String host = hostBaseUrl(provider);
        if (host == null || owner == null || owner.isBlank() || name == null || name.isBlank()) {
            return null;
        }
        return host + "/" + owner + "/" + name;
    }

    private static String trim(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String u = url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }
}

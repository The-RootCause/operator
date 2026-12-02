package com.platform.api.web;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a Postgres unique-violation message ({@code duplicate key value violates unique constraint
 * "projects_organization_id_slug_key"} plus its {@code Key (organization_id, slug)=(...)} detail)
 * into the request field the caller should fix and a readable message - so a race past a
 * service's own uniqueness pre-check still reaches the UI as an inline field error, not a generic
 * toast (a duplicate project slug used to surface as a 500).
 *
 * <p>Known constraints (from {@code V1__init.sql}/{@code V3__integrations.sql}) get a precise
 * message; any other unique constraint falls back to its last non-{@code _id} key column,
 * camelCased to match the JSON request field. Only the field name and our own message are ever
 * returned - never the constraint name, table, or the duplicated value.
 */
final class UniqueViolationFields {

    record Match(String field, String message) {
    }

    private static final Pattern CONSTRAINT = Pattern.compile("unique constraint \"([^\"]+)\"");
    private static final Pattern KEY_COLUMNS = Pattern.compile("Key \\(([^)]+)\\)=");

    private static final Map<String, Match> KNOWN = Map.ofEntries(
            Map.entry("projects_organization_id_slug_key",
                    new Match("slug", "A project with this slug already exists in this organization.")),
            Map.entry("environments_project_id_branch_name_key",
                    new Match("branchName", "An environment already uses this branch in this project.")),
            Map.entry("agents_environment_id_slug_key",
                    new Match("slug", "An agent with this slug already exists in this environment.")),
            Map.entry("tools_environment_id_slug_key",
                    new Match("slug", "A tool with this slug already exists in this environment.")),
            Map.entry("functions_environment_id_slug_key",
                    new Match("slug", "A function with this slug already exists in this environment.")),
            Map.entry("knowledge_bases_environment_id_slug_key",
                    new Match("slug", "A knowledge base with this slug already exists in this environment.")),
            Map.entry("organizations_slug_key",
                    new Match("slug", "An organization with this slug already exists.")),
            Map.entry("organizations_domain_key",
                    new Match("domain", "Another organization already uses this domain.")),
            Map.entry("environment_variables_environment_id_key_key",
                    new Match("key", "A variable with this key already exists in this environment.")),
            Map.entry("state_variable_declarations_environment_id_key_key",
                    new Match("key", "A state variable with this key already exists in this environment.")),
            Map.entry("uq_vector_database_connections_project_slug",
                    new Match("slug", "A vector database with this slug already exists in this project.")),
            Map.entry("uq_reranker_connections_project_slug",
                    new Match("slug", "A re-ranker with this slug already exists in this project.")));

    private UniqueViolationFields() {
    }

    /** @return the field + message for a unique violation, or {@code null} if {@code detail} isn't one. */
    static Match match(String detail) {
        if (detail == null) {
            return null;
        }
        Matcher constraint = CONSTRAINT.matcher(detail);
        if (!constraint.find()) {
            return null;
        }
        Match known = KNOWN.get(constraint.group(1).toLowerCase(Locale.ROOT));
        if (known != null) {
            return known;
        }
        Matcher keys = KEY_COLUMNS.matcher(detail);
        if (!keys.find()) {
            return null;
        }
        List<String> columns = Arrays.stream(keys.group(1).split(","))
                .map(String::trim)
                .filter(c -> !c.isEmpty())
                .toList();
        String column = columns.stream()
                .filter(c -> !c.equals("id") && !c.endsWith("_id"))
                .reduce((first, second) -> second)
                .orElse(null);
        if (column == null) {
            return null;
        }
        String field = camelCase(column);
        return new Match(field, "This " + humanize(column) + " is already in use.");
    }

    static String camelCase(String snake) {
        StringBuilder out = new StringBuilder();
        boolean upper = false;
        for (char ch : snake.toCharArray()) {
            if (ch == '_') {
                upper = true;
            } else {
                out.append(upper ? Character.toUpperCase(ch) : ch);
                upper = false;
            }
        }
        return out.toString();
    }

    private static String humanize(String snake) {
        return snake.replace('_', ' ');
    }
}

package com.platform.sync.definition;

import com.platform.sync.ParsedEntity;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The pure (persistence-free) half of a git-tracked definition type: where its files live in an
 * environment's repository, how one file's content becomes a {@link ParsedEntity}, and how a
 * parsed entity becomes the canonical document written back. One implementation per type
 * (agent, tool, knowledge base, function, skill), all registered in {@link DefinitionKinds} — the
 * single list every path/parse/serialize dispatch goes through (audit #10). The persistence half
 * (upsert, delete, fork copy, gitless snapshot/merge) lives in {@code platform-application}'s
 * {@code DefinitionType}.
 *
 * <p>A type's repository layout is {@code <directory>/<slug>/<fileName>} (its <em>primary</em>
 * file); a multi-file type (skills) also owns companion files below its slug folder, which
 * {@link #matches} covers and {@link #primaryPath} maps back to the primary file.
 */
public interface DefinitionKind {

    /** Stable key used in audit rows, sync conflicts and the API: {@code agent}, {@code tool}, {@code knowledgeBase}, {@code function}, {@code skill}. */
    String key();

    /** The gitless fork-snapshot type stored in {@code environment_fork_snapshots.entity_type}: {@code AGENT}, {@code TOOL}, … */
    String snapshotType();

    /** Top-level repository directory: {@code agents}, {@code tools}, {@code knowledge}, {@code functions}, {@code skills}. */
    String directory();

    /** The primary file inside {@code <directory>/<slug>/}: {@code agent.yaml}, … {@code SKILL.md}. */
    String fileName();

    String label();

    String pluralLabel();

    /** The concrete {@link ParsedEntity} record this kind parses to. */
    Class<? extends ParsedEntity> parsedType();

    /** Parses one primary file's content (already loaded as a YAML mapping for YAML kinds). */
    ParsedEntity parse(String filePath, Map<String, Object> raw, String blobSha);

    /** The canonical document (fixed key order, nested maps key-sorted) for a parsed entity of this kind. */
    Map<String, Object> toCanonicalMap(ParsedEntity entity);

    /**
     * Document fields that reference other definitions or connections by slug (model configs,
     * tools, knowledge bases, agents, rerankers…) — informational, for tooling and docs.
     */
    List<String> refFields();

    /**
     * {@code true} for an environment-level file (one per branch, e.g. {@code variables.yaml}) rather
     * than one folder per entity — see {@link SingletonDefinitionKind}.
     */
    default boolean singleton() {
        return false;
    }

    /** {@code true} when the primary file is YAML (parsed by the YAML loader into {@link #parse}'s map). */
    default boolean yaml() {
        return true;
    }

    /**
     * Regex matching every repository file of this kind (primary and companion files). It is served to
     * the browser by {@code GET /api/v1/definition-types}, so it must mean the same in Java and
     * JavaScript: literal parts are escaped per character ({@link #escapeRegex}), never with
     * {@code Pattern.quote}'s {@code \Q…\E}, which JavaScript does not support.
     */
    default String pathPattern() {
        return "^" + escapeRegex(directory()) + "/[^/]+/" + escapeRegex(fileName()) + "$";
    }

    /** Backslash-escapes regex metacharacters; the result is valid in Java and JavaScript alike. */
    static String escapeRegex(String literal) {
        StringBuilder out = new StringBuilder(literal.length() + 8);
        for (char c : literal.toCharArray()) {
            if ("\\^$.|?*+()[]{}".indexOf(c) >= 0) {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }

    default boolean matches(String path) {
        return path != null && Pattern.compile(pathPattern()).matcher(path).matches();
    }

    /** The primary file a matching path belongs to (the path itself for single-file kinds). */
    default String primaryPath(String path) {
        return filePath(slugOf(path));
    }

    default String slugOf(String path) {
        String[] parts = path.split("/");
        return parts.length > 1 ? parts[1] : null;
    }

    default String filePath(String slug) {
        return directory() + "/" + slug + "/" + fileName();
    }

    /** Warnings for values that look like literal secrets (they belong in environment secrets). */
    default List<String> secretLint(Map<String, Object> raw) {
        return SecretLint.scan(raw);
    }
}

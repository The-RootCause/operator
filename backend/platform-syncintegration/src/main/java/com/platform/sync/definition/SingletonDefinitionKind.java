package com.platform.sync.definition;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A definition kind that is one file per environment (branch) rather than one folder per entity:
 * {@code state/variables.yaml}, {@code variables.yaml}, {@code project.yaml}. Its "slug" is the kind
 * key and its id is derived from the path, so the file needs no {@code id:} field.
 *
 * <p>An absent file means "not declared": a sync never deletes environment state because the file
 * is missing (the persistence half reports no stored file paths for these kinds).
 */
public abstract class SingletonDefinitionKind implements DefinitionKind {

    /** The file's repository path, relative to the branch root. */
    public abstract String path();

    @Override
    public String directory() {
        int i = path().lastIndexOf('/');
        return i < 0 ? "" : path().substring(0, i);
    }

    @Override
    public String fileName() {
        return path().substring(path().lastIndexOf('/') + 1);
    }

    @Override
    public String pathPattern() {
        return "^" + DefinitionKind.escapeRegex(path()) + "$";
    }

    @Override
    public boolean singleton() {
        return true;
    }

    @Override
    public String primaryPath(String path) {
        return path();
    }

    /** The fixed slug: the kind key (one file per environment). */
    @Override
    public String slugOf(String path) {
        return key();
    }

    @Override
    public String filePath(String slug) {
        return path();
    }

    /** A stable id for the file (the same in every environment). */
    public String documentId() {
        return UUID.nameUUIDFromBytes(("singleton:" + path()).getBytes(StandardCharsets.UTF_8)).toString();
    }

    @Override
    public List<String> secretLint(Map<String, Object> raw) {
        return SecretLint.scan(raw);
    }
}

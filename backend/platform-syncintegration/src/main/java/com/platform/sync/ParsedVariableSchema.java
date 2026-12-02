package com.platform.sync;

import java.util.Map;

/**
 * {@code variables.yaml}: the environment variable <em>schema</em> ({@code {{vars.*}}}), key →
 * declaration. Never values: values (and secret ciphertext) stay in Postgres per environment.
 */
public record ParsedVariableSchema(
        String id,
        String filePath,
        String blobSha,
        Map<String, Declaration> variables
) implements ParsedEntity {

    /** @param type {@code string}, {@code number}, {@code boolean} or {@code json} (a hint for editors; values are text) */
    public record Declaration(String type, boolean secret, String description) {
    }
}

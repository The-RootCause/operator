package com.platform.api.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression guard: a controller returning {@code ResponseEntity.notFound().build()}
 * (or {@code status(NOT_FOUND).build()}) sends a 404 with an EMPTY body, bypassing
 * {@link GlobalExceptionHandler}. Every 404 must carry the standard {@code {errorCode, message}}
 * JSON, so controllers throw {@link NotFound#of} instead. Scans this module's own sources (Gradle
 * runs tests with the module directory as the working directory).
 */
class ControllerNotFoundBodyTest {

    private static final Pattern EMPTY_404 = Pattern.compile(
            "ResponseEntity\\s*\\.\\s*notFound\\s*\\(\\s*\\)|status\\s*\\(\\s*(HttpStatus\\.NOT_FOUND|404)\\s*\\)\\s*\\.\\s*build\\s*\\(");

    /** Controllers exempt from the check (none: github-app-config answers 200). */
    private static final Set<String> PENDING = Set.of();

    @Test
    void noControllerReturnsABodiless404() throws IOException {
        Path root = Path.of("src/main/java");
        assertTrue(Files.isDirectory(root), "expected to run from the platform-api module directory");
        List<String> offenders;
        try (Stream<Path> files = Files.walk(root)) {
            offenders = files
                    .filter(p -> p.getFileName().toString().endsWith("Controller.java"))
                    .filter(p -> !PENDING.contains(p.getFileName().toString()))
                    .filter(p -> {
                        try {
                            return EMPTY_404.matcher(Files.readString(p)).find();
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    })
                    .map(Path::toString)
                    .toList();
        }
        assertTrue(offenders.isEmpty(),
                "Bodiless 404s found (throw NotFound.of(...) instead): " + offenders);
    }
}

package com.platform.langchain4j.variables;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.OptionalInt;

/** The parsed form of a {@code {{...}}} template ({@link TemplateParser} builds it; see {@link VariableResolver} for the grammar). */
final class TemplateAst {

    private TemplateAst() {
    }

    sealed interface Node {
        record Text(String value) implements Node {
        }

        record Placeholder(Path path, Filter filter) implements Node {
        }

        record Section(Path path, boolean inverted, List<Node> body) implements Node {
        }
    }

    enum Namespace {
        INPUT, STATE, VARS, SYSTEM, CONTEXT
    }

    record Segment(String name, OptionalInt index, boolean projection) {
    }

    record Path(Namespace namespace, List<Segment> segments) {
    }

    record Filter(String name, JsonNode literal) {
    }
}

package com.platform.langchain4j.variables;

import com.platform.langchain4j.variables.TemplateAst.Namespace;
import com.platform.langchain4j.variables.TemplateAst.Path;
import com.platform.langchain4j.variables.TemplateAst.Segment;
import com.platform.langchain4j.variables.VariableResolver.ValidationIssue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Save-time diagnostics for {@link VariableResolver#validate(String)}. */
final class TemplateValidator {

    private TemplateValidator() {
    }

    /**
     * Pure, side-effect-free save-time diagnostics: unclosed {@code {{}, unclosed/mismatched
     * sections, an unknown filter name, or a malformed {@code [...]} index. Returns an empty list
     * for a well-formed (or plain-text, template-free) string. Intended to be surfaced as a
     * non-blocking warning at save time — render-time behavior is unaffected either way (see class
     * javadoc: malformed syntax always fails open at render time, regardless of what this reports).
     */
    static List<ValidationIssue> validate(String template) {
        List<ValidationIssue> issues = new ArrayList<>();
        if (template == null || template.isEmpty()) {
            return issues;
        }
        Deque<SectionMarker> openSections = new ArrayDeque<>();
        TemplateParser parser = new TemplateParser(template);
        int cursor = 0;
        while (cursor < template.length()) {
            int braceIdx = template.indexOf("{{", cursor);
            if (braceIdx < 0) {
                break;
            }
            parser.pos = braceIdx;
            TemplateParser.TagResult tag = parser.tryParseTag();
            if (tag == null) {
                int closeIdx = template.indexOf("}}", braceIdx);
                if (closeIdx < 0) {
                    issues.add(new ValidationIssue("Unclosed '{{' starting at position " + braceIdx, braceIdx));
                    break;
                }
                issues.addAll(diagnoseMalformedTag(template.substring(braceIdx, closeIdx + 2), braceIdx));
                cursor = closeIdx + 2;
                continue;
            }
            switch (tag.kind()) {
                case SECTION_OPEN, SECTION_INVERTED -> openSections.push(new SectionMarker(pathText(tag.path()), braceIdx));
                case SECTION_CLOSE -> {
                    String closedName = pathText(tag.path());
                    if (openSections.isEmpty()) {
                        issues.add(new ValidationIssue(
                                "Unmatched section close '{{/" + closedName + "}}' at position " + braceIdx, braceIdx));
                    } else {
                        SectionMarker top = openSections.pop();
                        if (!top.pathText().equals(closedName)) {
                            issues.add(new ValidationIssue(
                                    "Mismatched section close: expected '{{/" + top.pathText() + "}}' but found '{{/"
                                            + closedName + "}}' at position " + braceIdx, braceIdx));
                        }
                    }
                }
                case PLACEHOLDER -> {
                    // well-formed, nothing to report
                }
            }
            cursor = parser.pos;
        }
        while (!openSections.isEmpty()) {
            SectionMarker unclosed = openSections.removeLast();
            issues.add(new ValidationIssue(
                    "Unclosed section '{{#" + unclosed.pathText() + "}}' opened at position " + unclosed.position(),
                    unclosed.position()));
        }
        return issues;
    }

    private record SectionMarker(String pathText, int position) {
    }

    private static List<ValidationIssue> diagnoseMalformedTag(String tagText, int position) {
        List<ValidationIssue> issues = new ArrayList<>();
        if (tagText.contains("|")) {
            String afterPipe = tagText.substring(tagText.indexOf('|') + 1);
            afterPipe = afterPipe.replace("}}", "").trim();
            String filterName = afterPipe.split("[:\\s]", 2)[0];
            if (!filterName.isBlank() && !filterName.equals("default")) {
                issues.add(new ValidationIssue("Unknown filter '" + filterName + "' at position " + position, position));
                return issues;
            }
        }
        if (hasMalformedIndex(tagText)) {
            issues.add(new ValidationIssue("Malformed index in '" + tagText + "' at position " + position, position));
            return issues;
        }
        issues.add(new ValidationIssue("Malformed template syntax near '" + tagText + "' at position " + position, position));
        return issues;
    }

    private static final Pattern BRACKET_CONTENT = Pattern.compile("\\[([^\\]]*)]");

    private static boolean hasMalformedIndex(String tagText) {
        long open = tagText.chars().filter(c -> c == '[').count();
        long close = tagText.chars().filter(c -> c == ']').count();
        if (open != close) {
            return true;
        }
        Matcher matcher = BRACKET_CONTENT.matcher(tagText);
        while (matcher.find()) {
            String inner = matcher.group(1);
            if (!inner.isEmpty() && !inner.matches("\\d+")) {
                return true;
            }
        }
        return false;
    }

    private static String pathText(Path path) {
        boolean context = path.namespace() == Namespace.CONTEXT;
        StringBuilder sb = new StringBuilder(context ? "." : path.namespace().name().toLowerCase());
        boolean first = true;
        for (Segment segment : path.segments()) {
            if (!(context && first)) {
                sb.append('.');
            }
            sb.append(segment.name());
            if (segment.index().isPresent()) {
                sb.append('[').append(segment.index().getAsInt()).append(']');
            }
            if (segment.projection()) {
                sb.append("[]");
            }
            first = false;
        }
        return sb.toString();
    }
}

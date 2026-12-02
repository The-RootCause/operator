package com.platform.langchain4j.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.LongNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.langchain4j.variables.TemplateAst.Filter;
import com.platform.langchain4j.variables.TemplateAst.Namespace;
import com.platform.langchain4j.variables.TemplateAst.Node;
import com.platform.langchain4j.variables.TemplateAst.Path;
import com.platform.langchain4j.variables.TemplateAst.Segment;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/**
 * Parser of the {@code {{...}}} template grammar (see {@link VariableResolver}) — single-pass
 * recursive-descent, hand-rolled (see the {@link VariableResolver} javadoc for why no dependency
 * was adopted). Never throws: any parse failure returns null from the failing sub-parse, and the
 * caller falls back to treating the offending "{" as literal text.
 */
final class TemplateParser {

    private final String src;
    /** Read and repositioned by {@link TemplateValidator}, which scans tag by tag. */
    int pos;

    TemplateParser(String src) {
        this.src = src;
        this.pos = 0;
    }

    List<Node> parseTemplate() {
        return parseNodes();
    }

    /**
     * Parses nodes until EOF or until a "{{/...}}" close tag is consumed — which ends this call
     * regardless of whether it was actually opened by a matching "{{#"/"{{^" in this recursion
     * (see class javadoc: malformed/mismatched section nesting degrades gracefully at render
     * time; {@link VariableResolver#validate} is where mismatches are actually reported).
     */
    private List<Node> parseNodes() {
        List<Node> nodes = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        while (pos < src.length()) {
            if (!regionIs("{{", pos)) {
                text.append(src.charAt(pos));
                pos++;
                continue;
            }
            TagResult tag = tryParseTag();
            if (tag == null) {
                // Not a well-formed tag here — treat "{" as literal, retry one char later.
                // Guarantees forward progress; never throws.
                text.append(src.charAt(pos));
                pos++;
                continue;
            }
            if (text.length() > 0) {
                nodes.add(new Node.Text(text.toString()));
                text.setLength(0);
            }
            switch (tag.kind()) {
                case PLACEHOLDER -> nodes.add(new Node.Placeholder(tag.path(), tag.filter()));
                case SECTION_OPEN, SECTION_INVERTED -> {
                    List<Node> body = parseNodes();
                    nodes.add(new Node.Section(tag.path(), tag.kind() == TagKind.SECTION_INVERTED, body));
                }
                case SECTION_CLOSE -> {
                    return nodes;
                }
            }
        }
        if (text.length() > 0) {
            nodes.add(new Node.Text(text.toString()));
        }
        return nodes;
    }

    enum TagKind {
        PLACEHOLDER, SECTION_OPEN, SECTION_INVERTED, SECTION_CLOSE
    }

    record TagResult(TagKind kind, Path path, Filter filter) {
    }

    /** Attempts to parse a full {@code {{...}}} tag starting at {@code pos}. On success, advances
     * {@code pos} past the closing {@code }}} and returns the parsed tag; on any failure, leaves
     * {@code pos} untouched and returns {@code null}. */
    TagResult tryParseTag() {
        int p = pos + 2;
        TagKind kind = TagKind.PLACEHOLDER;
        if (p < src.length()) {
            char c = src.charAt(p);
            if (c == '#') {
                kind = TagKind.SECTION_OPEN;
                p++;
            } else if (c == '^') {
                kind = TagKind.SECTION_INVERTED;
                p++;
            } else if (c == '/') {
                kind = TagKind.SECTION_CLOSE;
                p++;
            }
        }
        p = skipWs(p);
        ParsedPath parsedPath = parsePath(p);
        if (parsedPath == null) {
            return null;
        }
        p = skipWs(parsedPath.newPos());
        Filter filter = null;
        if (kind == TagKind.PLACEHOLDER && p < src.length() && src.charAt(p) == '|') {
            ParsedFilter parsedFilter = parseFilter(p);
            if (parsedFilter == null) {
                return null;
            }
            filter = parsedFilter.filter();
            p = skipWs(parsedFilter.newPos());
        }
        if (!regionIs("}}", p)) {
            return null;
        }
        p += 2;
        pos = p;
        return new TagResult(kind, parsedPath.path(), filter);
    }

    private record ParsedPath(Path path, int newPos) {
    }

    private ParsedPath parsePath(int start) {
        if (start >= src.length()) {
            return null;
        }
        int p = start;
        char c = src.charAt(p);
        if (c == '.') {
            p++;
            List<Segment> segments = new ArrayList<>();
            if (isIdentifierStart(p)) {
                p = readSegmentChain(p, segments, true);
                if (p < 0) {
                    return null;
                }
            }
            return new ParsedPath(new Path(Namespace.CONTEXT, segments), p);
        }
        if (matchesKeyword(p, "this")) {
            p += 4;
            List<Segment> segments = new ArrayList<>();
            p = readSegmentChain(p, segments, false);
            if (p < 0) {
                return null;
            }
            return new ParsedPath(new Path(Namespace.CONTEXT, segments), p);
        }
        int idStart = p;
        while (p < src.length() && isIdentifierChar(src.charAt(p))) {
            p++;
        }
        if (p == idStart) {
            return null;
        }
        String name = src.substring(idStart, p);
        Namespace namespace = switch (name) {
            case "input" -> Namespace.INPUT;
            case "state" -> Namespace.STATE;
            case "vars" -> Namespace.VARS;
            case "system" -> Namespace.SYSTEM;
            default -> null;
        };
        if (namespace == null) {
            return null;
        }
        List<Segment> segments = new ArrayList<>();
        p = readSegmentChain(p, segments, false);
        if (p < 0) {
            return null;
        }
        return new ParsedPath(new Path(namespace, segments), p);
    }

    /**
     * Consumes zero or more {@code .segment} pairs starting at {@code p}. When
     * {@code firstIsBare} is {@code true}, the very first segment (if any) is expected to
     * follow immediately with no leading separator dot (the {@code "." identifier} case,
     * e.g. {@code .name} — the leading dot itself is the sigil, not a separator); the caller
     * only invokes that path when it has already confirmed a segment follows. Returns the new
     * position, or {@code -1} on a malformed trailing segment (e.g. {@code "input."} with
     * nothing valid after the dot).
     */
    private int readSegmentChain(int p, List<Segment> segments, boolean firstIsBare) {
        if (firstIsBare) {
            ParsedSegment seg = parseSegment(p);
            if (seg == null) {
                return -1;
            }
            segments.add(seg.segment());
            p = seg.newPos();
        }
        while (p < src.length() && src.charAt(p) == '.') {
            ParsedSegment seg = parseSegment(p + 1);
            if (seg == null) {
                return -1;
            }
            segments.add(seg.segment());
            p = seg.newPos();
        }
        return p;
    }

    private record ParsedSegment(Segment segment, int newPos) {
    }

    private ParsedSegment parseSegment(int p) {
        if (!isIdentifierStart(p)) {
            return null;
        }
        int idStart = p;
        while (p < src.length() && isIdentifierChar(src.charAt(p))) {
            p++;
        }
        String name = src.substring(idStart, p);
        if (p < src.length() && src.charAt(p) == '?') {
            p++; // "?." safe-navigation no-op — stripped and discarded.
        }
        OptionalInt index = OptionalInt.empty();
        boolean projection = false;
        if (p < src.length() && src.charAt(p) == '[') {
            int digitsStart = p + 1;
            int q = digitsStart;
            while (q < src.length() && Character.isDigit(src.charAt(q))) {
                q++;
            }
            if (q > digitsStart) {
                if (q >= src.length() || src.charAt(q) != ']') {
                    return null;
                }
                index = OptionalInt.of(Integer.parseInt(src.substring(digitsStart, q)));
                p = q + 1;
            } else {
                if (q >= src.length() || src.charAt(q) != ']') {
                    return null;
                }
                projection = true;
                p = q + 1;
            }
        }
        return new ParsedSegment(new Segment(name, index, projection), p);
    }

    private record ParsedFilter(Filter filter, int newPos) {
    }

    private ParsedFilter parseFilter(int p) {
        p++; // consume '|'
        p = skipWs(p);
        int idStart = p;
        while (p < src.length() && isIdentifierChar(src.charAt(p))) {
            p++;
        }
        if (p == idStart) {
            return null;
        }
        String filterName = src.substring(idStart, p);
        if (!filterName.equals("default")) {
            return null; // v1 supports exactly one filter name
        }
        p = skipWs(p);
        if (p >= src.length() || src.charAt(p) != ':') {
            return null;
        }
        p = skipWs(p + 1);
        ParsedLiteral literal = parseLiteral(p);
        if (literal == null) {
            return null;
        }
        return new ParsedFilter(new Filter(filterName, literal.value()), literal.newPos());
    }

    private record ParsedLiteral(JsonNode value, int newPos) {
    }

    private ParsedLiteral parseLiteral(int p) {
        if (p >= src.length()) {
            return null;
        }
        char c = src.charAt(p);
        if (c == '"' || c == '\'') {
            char quote = c;
            p++;
            StringBuilder sb = new StringBuilder();
            while (p < src.length() && src.charAt(p) != quote) {
                char ch = src.charAt(p);
                if (ch == '\\' && p + 1 < src.length()) {
                    sb.append(src.charAt(p + 1));
                    p += 2;
                } else {
                    sb.append(ch);
                    p++;
                }
            }
            if (p >= src.length()) {
                return null; // unterminated string literal
            }
            p++; // consume closing quote
            return new ParsedLiteral(TextNode.valueOf(sb.toString()), p);
        }
        if (matchesKeyword(p, "true")) {
            return new ParsedLiteral(BooleanNode.TRUE, p + 4);
        }
        if (matchesKeyword(p, "false")) {
            return new ParsedLiteral(BooleanNode.FALSE, p + 5);
        }
        if (matchesKeyword(p, "null")) {
            return new ParsedLiteral(NullNode.getInstance(), p + 4);
        }
        int start = p;
        if (p < src.length() && src.charAt(p) == '-') {
            p++;
        }
        int digitsStart = p;
        while (p < src.length() && Character.isDigit(src.charAt(p))) {
            p++;
        }
        if (p == digitsStart) {
            return null; // no digits — not a recognized literal
        }
        boolean decimal = false;
        if (p < src.length() && src.charAt(p) == '.') {
            int afterDot = p + 1;
            if (afterDot < src.length() && Character.isDigit(src.charAt(afterDot))) {
                decimal = true;
                p = afterDot;
                while (p < src.length() && Character.isDigit(src.charAt(p))) {
                    p++;
                }
            }
        }
        if (p < src.length() && (src.charAt(p) == 'e' || src.charAt(p) == 'E')) {
            int expPos = p + 1;
            if (expPos < src.length() && (src.charAt(expPos) == '+' || src.charAt(expPos) == '-')) {
                expPos++;
            }
            int expDigitsStart = expPos;
            while (expPos < src.length() && Character.isDigit(src.charAt(expPos))) {
                expPos++;
            }
            if (expPos > expDigitsStart) {
                decimal = true;
                p = expPos;
            }
        }
        String numText = src.substring(start, p);
        JsonNode numNode;
        if (decimal) {
            numNode = new DoubleNode(Double.parseDouble(numText));
        } else {
            try {
                long l = Long.parseLong(numText);
                numNode = (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) ? new IntNode((int) l) : new LongNode(l);
            } catch (NumberFormatException e) {
                numNode = new DoubleNode(Double.parseDouble(numText));
            }
        }
        return new ParsedLiteral(numNode, p);
    }

    private boolean regionIs(String token, int at) {
        return src.regionMatches(at, token, 0, token.length());
    }

    private boolean matchesKeyword(int p, String keyword) {
        if (!regionIs(keyword, p)) {
            return false;
        }
        int after = p + keyword.length();
        return after >= src.length() || !isIdentifierChar(src.charAt(after));
    }

    private boolean isIdentifierStart(int p) {
        return p < src.length() && isIdentifierStartChar(src.charAt(p));
    }

    private static boolean isIdentifierStartChar(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private int skipWs(int p) {
        while (p < src.length() && Character.isWhitespace(src.charAt(p))) {
            p++;
        }
        return p;
    }
}

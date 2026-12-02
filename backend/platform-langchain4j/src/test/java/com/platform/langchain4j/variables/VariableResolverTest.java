package com.platform.langchain4j.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Full coverage of the "advanced mustache" semantics table from the implementation plan
 * (sections/iteration, indexed access, {@code ?.} safe-navigation no-op, {@code | default:}
 * fallback, save-time {@link VariableResolver#validate}), plus a backward-compatibility block
 * verifying every pre-rewrite test case still produces byte-identical output.
 */
class VariableResolverTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    // ============================================================================================
    // Backward compatibility — every pre-existing test case, unchanged, run against the new parser.
    // ============================================================================================

    @Test
    void rendersPlaceholdersFromAllThreeNamespaces() throws Exception {
        JsonNode input = objectMapper.readTree("{\"id\":\"42\"}");
        JsonNode state = objectMapper.readTree("{\"sessionId\":\"sess-1\"}");
        JsonNode vars = objectMapper.readTree("{\"apiKey\":\"secret123\"}");

        String rendered = VariableResolver.render(
                "https://api.example.com/items/{{input.id}}?session={{state.sessionId}}",
                input, state, vars);

        assertEquals("https://api.example.com/items/42?session=sess-1", rendered);

        String header = VariableResolver.render("Bearer {{vars.apiKey}}", input, state, vars);
        assertEquals("Bearer secret123", header);
    }

    @Test
    void missingPathRendersAsEmptyString() throws Exception {
        JsonNode empty = objectMapper.readTree("{}");
        String rendered = VariableResolver.render("[{{vars.missing}}]", empty, empty, empty);
        assertEquals("[]", rendered);
    }

    @Test
    void resolvesNestedDottedPaths() throws Exception {
        JsonNode input = objectMapper.readTree("{\"user\":{\"name\":\"Ada\"}}");
        JsonNode empty = objectMapper.createObjectNode();
        String rendered = VariableResolver.render("Hello {{input.user.name}}", input, empty, empty);
        assertEquals("Hello Ada", rendered);
    }

    @Test
    void renderJsonPreservesTypeForSolePlaceholder() throws Exception {
        JsonNode input = objectMapper.readTree("{\"count\":3,\"active\":true}");
        JsonNode empty = objectMapper.createObjectNode();
        JsonNode template = objectMapper.readTree("{\"n\":\"{{input.count}}\",\"a\":\"{{input.active}}\"}");

        JsonNode rendered = VariableResolver.renderJson(template, input, empty, empty);

        assertTrue(rendered.get("n").isInt());
        assertEquals(3, rendered.get("n").asInt());
        assertTrue(rendered.get("a").isBoolean());
        assertEquals(true, rendered.get("a").asBoolean());
    }

    @Test
    void renderJsonInterpolatesWithinLargerStrings() throws Exception {
        JsonNode input = objectMapper.readTree("{\"name\":\"Ada\"}");
        JsonNode empty = objectMapper.createObjectNode();
        JsonNode template = objectMapper.readTree("{\"greeting\":\"Hello, {{input.name}}!\"}");

        JsonNode rendered = VariableResolver.renderJson(template, input, empty, empty);

        assertTrue(rendered.get("greeting").isTextual());
        assertEquals("Hello, Ada!", rendered.get("greeting").asText());
    }

    // ============================================================================================
    // Semantics table — missing namespace root / missing intermediate segment
    // ============================================================================================

    @Test
    void missingNamespaceRootRendersEmptyAndJsonNull() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("", VariableResolver.render("{{state.anything}}", null, null, null));
        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.anything}}"), empty, null, empty);
        assertTrue(rendered.isNull());
    }

    @Test
    void missingIntermediateSegmentRendersEmptyAndJsonNull() throws Exception {
        JsonNode state = objectMapper.readTree("{\"booking\":{}}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("", VariableResolver.render("{{state.booking.name}}", empty, state, empty));
        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.booking.name}}"), empty, state, empty);
        assertTrue(rendered.isNull());
    }

    // ============================================================================================
    // Semantics table — array index out of bounds / indexing into non-array
    // ============================================================================================

    @Test
    void indexedAccessResolvesArrayElement() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"},{\"name\":\"Bob\"}]}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("Bob", VariableResolver.render("{{state.bookings[1].name}}", empty, state, empty));
    }

    @Test
    void outOfBoundsIndexRendersEmptyAndJsonNull() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"}]}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("", VariableResolver.render("{{state.bookings[5].name}}", empty, state, empty));
        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.bookings[5].name}}"), empty, state, empty);
        assertTrue(rendered.isNull());
    }

    @Test
    void indexingIntoNonArrayRendersEmptyAndJsonNull() throws Exception {
        JsonNode state = objectMapper.readTree("{\"booking\":{\"name\":\"Ada\"}}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("", VariableResolver.render("{{state.booking[0].name}}", empty, state, empty));
    }

    @Test
    void outOfBoundsIndexUsesDefaultFilterLiteral() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[]}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("none", VariableResolver.render("{{state.bookings[0].name | default:\"none\"}}", empty, state, empty));
    }

    // ============================================================================================
    // Semantics table — bare unindexed projection outside a section
    // ============================================================================================

    @Test
    void bareProjectionOutsideSectionRendersEmptyAndJsonNull() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"},{\"name\":\"Bob\"}]}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("", VariableResolver.render("{{state.bookings[].name}}", empty, state, empty));
        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.bookings[].name}}"), empty, state, empty);
        assertTrue(rendered.isNull());
    }

    @Test
    void bareProjectionOutsideSectionHonorsDefaultFilter() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"}]}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("N/A", VariableResolver.render("{{state.bookings[].name | default:\"N/A\"}}", empty, state, empty));
    }

    // ============================================================================================
    // Semantics table — sections over array / object / truthy scalar, falsy/missing/empty, inverted
    // ============================================================================================

    @Test
    void sectionOverArrayIteratesWithElementAsContext() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"},{\"name\":\"Bob\"}]}");
        JsonNode empty = objectMapper.createObjectNode();
        String rendered = VariableResolver.render(
                "{{#state.bookings}}{{.name}},{{/state.bookings}}", empty, state, empty);
        assertEquals("Ada,Bob,", rendered);
    }

    @Test
    void sectionSugarBareBracketsOnSectionOpenerIsDecorative() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"},{\"name\":\"Bob\"}]}");
        JsonNode empty = objectMapper.createObjectNode();
        String rendered = VariableResolver.render(
                "{{#state.bookings[]}}{{.name}},{{/state.bookings[]}}", empty, state, empty);
        assertEquals("Ada,Bob,", rendered);
    }

    @Test
    void sectionOverObjectRebindsContextToThatObject() throws Exception {
        JsonNode state = objectMapper.readTree("{\"booking\":{\"name\":\"Ada\",\"id\":\"1\"}}");
        JsonNode empty = objectMapper.createObjectNode();
        String rendered = VariableResolver.render(
                "{{#state.booking}}{{.name}} (#{{.id}}){{/state.booking}}", empty, state, empty);
        assertEquals("Ada (#1)", rendered);
    }

    @Test
    void sectionOverTruthyScalarRendersOnceWithContextUnchanged() throws Exception {
        JsonNode state = objectMapper.readTree("{\"flag\":true,\"other\":\"hi\"}");
        JsonNode empty = objectMapper.createObjectNode();
        // Context stays the outer (missing/root) context, so {{state.other}} inside still resolves
        // against the top-level state namespace, not against the section's own boolean value.
        String rendered = VariableResolver.render(
                "{{#state.flag}}[{{state.other}}]{{/state.flag}}", empty, state, empty);
        assertEquals("[hi]", rendered);
    }

    @Test
    void sectionOverFalsyMissingOrEmptyArrayIsSkipped() throws Exception {
        JsonNode state = objectMapper.readTree("{\"flag\":false,\"bookings\":[]}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("", VariableResolver.render("{{#state.flag}}shown{{/state.flag}}", empty, state, empty));
        assertEquals("", VariableResolver.render("{{#state.bookings}}shown{{/state.bookings}}", empty, state, empty));
        assertEquals("", VariableResolver.render("{{#state.missing}}shown{{/state.missing}}", empty, state, empty));
    }

    @Test
    void invertedSectionIsExactComplement() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[]}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("No bookings.",
                VariableResolver.render("{{^state.bookings}}No bookings.{{/state.bookings}}", empty, state, empty));

        JsonNode nonEmptyState = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"}]}");
        assertEquals("",
                VariableResolver.render("{{^state.bookings}}No bookings.{{/state.bookings}}", empty, nonEmptyState, empty));
    }

    @Test
    void tableRenderingWithBracketsAndSectionsMatchesFeatureRequestExamples() throws Exception {
        JsonNode state = objectMapper.readTree(
                "{\"bookings\":[{\"name\":\"Ada\",\"room\":\"101\"},{\"name\":\"Bob\",\"room\":\"202\"}]}");
        JsonNode empty = objectMapper.createObjectNode();
        String rendered = VariableResolver.render(
                "{{#state.bookings}}{{.name}}: {{.room}}\n{{/state.bookings}}", empty, state, empty);
        assertEquals("Ada: 101\nBob: 202\n", rendered);
    }

    // ============================================================================================
    // Semantics table — | default: filter, present vs. missing (both render() and renderJson())
    // ============================================================================================

    @Test
    void defaultFilterIsNoOpWhenValuePresent() throws Exception {
        JsonNode state = objectMapper.readTree("{\"name\":\"Ada\"}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("Ada", VariableResolver.render("{{state.name | default:\"nobody\"}}", empty, state, empty));

        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.name | default:\"nobody\"}}"), empty, state, empty);
        assertTrue(rendered.isTextual());
        assertEquals("Ada", rendered.asText());
    }

    @Test
    void defaultFilterStringLiteralUsedWhenMissing() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("nobody", VariableResolver.render("{{state.name | default:\"nobody\"}}", empty, empty, empty));

        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.name | default:\"nobody\"}}"), empty, empty, empty);
        assertTrue(rendered.isTextual());
        assertEquals("nobody", rendered.asText());
    }

    @Test
    void defaultFilterNumberLiteralPreservesJsonNumberType() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("0", VariableResolver.render("{{state.count | default:0}}", empty, empty, empty));

        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.count | default:0}}"), empty, empty, empty);
        assertTrue(rendered.isInt(), "expected a real JSON number, got: " + rendered.getNodeType());
        assertEquals(0, rendered.asInt());
    }

    @Test
    void defaultFilterBooleanLiteralPreservesJsonBooleanType() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.active | default:false}}"), empty, empty, empty);
        assertTrue(rendered.isBoolean());
        assertFalse(rendered.asBoolean());
        assertEquals("false", VariableResolver.render("{{state.active | default:false}}", empty, empty, empty));
    }

    @Test
    void defaultFilterNullLiteralPreservesJsonNullType() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.thing | default:null}}"), empty, empty, empty);
        assertTrue(rendered.isNull());
        assertEquals("", VariableResolver.render("{{state.thing | default:null}}", empty, empty, empty));
    }

    @Test
    void defaultFilterInJsonBodyLeafInsideLargerObjectStaysTyped() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        JsonNode template = objectMapper.readTree("{\"count\":\"{{state.count | default:5}}\",\"name\":\"{{state.name | default:'x'}}\"}");
        JsonNode rendered = VariableResolver.renderJson(template, empty, empty, empty);
        assertTrue(rendered.get("count").isInt());
        assertEquals(5, rendered.get("count").asInt());
        assertTrue(rendered.get("name").isTextual());
        assertEquals("x", rendered.get("name").asText());
    }

    // ============================================================================================
    // Semantics table — unparseable/malformed template: fail-open, literal text, never throws
    // ============================================================================================

    @Test
    void unclosedPlaceholderRendersLiterally() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("prefix {{state.oops and more", VariableResolver.render("prefix {{state.oops and more", empty, empty, empty));
    }

    @Test
    void unknownNamespaceRendersLiterally() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("{{bogus.thing}}", VariableResolver.render("{{bogus.thing}}", empty, empty, empty));
    }

    @Test
    void malformedIndexRendersLiterally() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("{{state.bookings[abc]}}", VariableResolver.render("{{state.bookings[abc]}}", empty, empty, empty));
    }

    @Test
    void unclosedSectionRendersItsBodyToEndOfTemplate() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"}]}");
        JsonNode empty = objectMapper.createObjectNode();
        // No closing {{/state.bookings}} at all — never throws, the whole remainder becomes the
        // section body and the section itself still executes per its own truthiness.
        String rendered = VariableResolver.render("{{#state.bookings}}{{.name}}", empty, state, empty);
        assertEquals("Ada", rendered);
    }

    @Test
    void renderJsonNeverThrowsOnMalformedTemplate() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        JsonNode rendered = VariableResolver.renderJson(TextNode("{{state.oops"), empty, empty, empty);
        assertTrue(rendered.isTextual());
        assertEquals("{{state.oops", rendered.asText());
    }

    // ============================================================================================
    // ?. safe-navigation no-op at every legal position
    // ============================================================================================

    @Test
    void safeNavigationIsNoOpOnIntermediateSegment() throws Exception {
        JsonNode state = objectMapper.readTree("{\"booking\":{\"name\":\"Ada\"}}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("Ada", VariableResolver.render("{{state.booking?.name}}", empty, state, empty));
        // Identical behavior with or without '?.' — the no-op claim.
        assertEquals(
                VariableResolver.render("{{state.booking.name}}", empty, state, empty),
                VariableResolver.render("{{state.booking?.name}}", empty, state, empty));
    }

    @Test
    void safeNavigationIsNoOpOnFinalSegment() throws Exception {
        JsonNode state = objectMapper.readTree("{\"name\":\"Ada\"}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("Ada", VariableResolver.render("{{state.name?}}", empty, state, empty));
    }

    @Test
    void safeNavigationIsNoOpInsideSectionBody() throws Exception {
        JsonNode state = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"}]}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("Ada", VariableResolver.render("{{#state.bookings}}{{.name?}}{{/state.bookings}}", empty, state, empty));
    }

    @Test
    void safeNavigationIsNoOpOnSectionPath() throws Exception {
        JsonNode state = objectMapper.readTree("{\"booking\":{\"bookings\":[{\"name\":\"Ada\"}]}}");
        JsonNode empty = objectMapper.createObjectNode();
        assertEquals("Ada",
                VariableResolver.render("{{#state.booking?.bookings}}{{.name}}{{/state.booking?.bookings}}", empty, state, empty));
    }

    // ============================================================================================
    // save-time validation — pure, side-effect-free, non-blocking
    // ============================================================================================

    @Test
    void validateReturnsNoIssuesForWellFormedTemplate() {
        List<VariableResolver.ValidationIssue> issues = VariableResolver.validate(
                "{{#state.bookings}}{{.name | default:\"?\"}}{{/state.bookings}} {{vars.apiKey?.token}}");
        assertTrue(issues.isEmpty(), "unexpected issues: " + issues);
    }

    @Test
    void validateReturnsEmptyForPlainTextWithNoTemplateSyntax() {
        assertTrue(VariableResolver.validate("just plain text, no braces at all").isEmpty());
        assertTrue(VariableResolver.validate(null).isEmpty());
        assertTrue(VariableResolver.validate("").isEmpty());
    }

    @Test
    void validateFlagsUnclosedPlaceholder() {
        List<VariableResolver.ValidationIssue> issues = VariableResolver.validate("prefix {{state.oops and more");
        assertFalse(issues.isEmpty());
        assertTrue(issues.get(0).message().contains("Unclosed"));
    }

    @Test
    void validateFlagsUnclosedSection() {
        List<VariableResolver.ValidationIssue> issues = VariableResolver.validate("{{#state.bookings}}{{.name}}");
        assertFalse(issues.isEmpty());
        assertTrue(issues.stream().anyMatch(i -> i.message().contains("Unclosed section")));
    }

    @Test
    void validateFlagsMismatchedSectionClose() {
        List<VariableResolver.ValidationIssue> issues =
                VariableResolver.validate("{{#state.bookings}}{{.name}}{{/state.other}}");
        assertFalse(issues.isEmpty());
        assertTrue(issues.stream().anyMatch(i -> i.message().contains("Mismatched section close")));
    }

    @Test
    void validateFlagsUnknownFilterName() {
        List<VariableResolver.ValidationIssue> issues = VariableResolver.validate("{{state.name | upper}}");
        assertFalse(issues.isEmpty());
        assertTrue(issues.stream().anyMatch(i -> i.message().contains("Unknown filter")));
    }

    @Test
    void validateFlagsMalformedIndex() {
        List<VariableResolver.ValidationIssue> issues = VariableResolver.validate("{{state.bookings[abc]}}");
        assertFalse(issues.isEmpty());
        assertTrue(issues.stream().anyMatch(i -> i.message().contains("Malformed index")));
    }

    @Test
    void referencedInputKeysCollectsTopLevelInputNamesOnly() {
        assertEquals(java.util.Set.of("orderId", "order", "items", "flag"), VariableResolver.referencedInputKeys(
                "{{vars.BASE}}/orders/{{input.orderId}}/{{ input.order.id | default:\"x\" }}"
                        + "{{#input.items}}{{.name}}{{/input.items}}{{^input.flag}}no{{/input.flag}}{{state.s}}"));
        assertTrue(VariableResolver.referencedInputKeys("https://plain.example.com/x").isEmpty());
        assertTrue(VariableResolver.referencedInputKeys(null).isEmpty());
    }

    private JsonNode TextNode(String text) {
        return objectMapper.getNodeFactory().textNode(text);
    }
}

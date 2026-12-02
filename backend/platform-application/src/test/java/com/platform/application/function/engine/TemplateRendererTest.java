package com.platform.application.function.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class TemplateRendererTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final TemplateRenderer templates = new TemplateRenderer(new JsonataEvaluator(Duration.ofSeconds(2), 200));
    private final JsonNode ctx;

    TemplateRendererTest() throws Exception {
        ctx = mapper.readTree("{\"params\":{\"n\":3,\"f\":1.5,\"flag\":true,\"obj\":{\"a\":1},\"list\":[1,\"x\"],\"name\":\"Ada\"},"
                + "\"state\":{\"tier\":null}}");
    }

    private JsonNode render(String s) {
        return templates.render(TextNode.valueOf(s), ctx);
    }

    @Test
    void singleExpressionKeepsType() throws Exception {
        assertThat(render("{{ params.n }}").isInt()).isTrue();
        assertThat(render("{{params.n}}").intValue()).isEqualTo(3);
        assertThat(render("  {{ params.f }} ").doubleValue()).isEqualTo(1.5);
        assertThat(render("{{ params.flag }}").isBoolean()).isTrue();
        assertThat(render("{{ params.obj }}")).isEqualTo(mapper.readTree("{\"a\":1}"));
        assertThat(render("{{ params.list }}").isArray()).isTrue();
        assertThat(render("{{ params.missing }}").isNull()).isTrue();
        assertThat(render("{{ {'k': params.n, 'nested': {'z': 1}} }}")).isEqualTo(mapper.readTree("{\"k\":3,\"nested\":{\"z\":1}}"));
    }

    @Test
    void mixedStringsConcatenate() {
        assertThat(render("Hi {{ params.name }}, n={{ params.n }}").textValue()).isEqualTo("Hi Ada, n=3");
        assertThat(render("obj={{ params.obj }} list={{ params.list }}").textValue())
                .isEqualTo("obj={\"a\":1} list=[1,\"x\"]");
        assertThat(render("[{{ params.missing }}][{{ state.tier }}]").textValue()).isEqualTo("[][]");
        assertThat(render("{{ params.flag }}!").textValue()).isEqualTo("true!");
        assertThat(render("no templates").textValue()).isEqualTo("no templates");
        assertThat(render("{{ '}}' }} ok").textValue()).isEqualTo("}} ok");
    }

    @Test
    void recursesIntoObjectsAndArraysButNotKeys() throws Exception {
        JsonNode tpl = mapper.readTree("{\"{{ params.name }}\":\"{{ params.n }}\",\"list\":[\"{{ params.flag }}\",\"a{{ params.n }}\",7],"
                + "\"deep\":{\"x\":{\"y\":\"{{ params.obj.a }}\"}}}");
        JsonNode out = templates.render(tpl, ctx);
        assertThat(out).isEqualTo(mapper.readTree(
                "{\"{{ params.name }}\":3,\"list\":[true,\"a3\",7],\"deep\":{\"x\":{\"y\":1}}}"));
    }

    @Test
    void compileErrors() throws Exception {
        assertThatThrownBy(() -> templates.compile(TextNode.valueOf("Hello {{ params.n ")))
                .isInstanceOf(FunctionExpressionException.class);
        assertThatThrownBy(() -> templates.compile(TextNode.valueOf("{{ }}")))
                .isInstanceOf(FunctionExpressionException.class);
        assertThatThrownBy(() -> templates.compile(mapper.readTree("{\"a\":[\"{{ $count( }}\"]}")))
                .isInstanceOf(FunctionExpressionException.class);
        templates.compile(mapper.readTree("{\"a\":[\"{{ params.n }}\", 1, null]}"));
    }

    @Test
    void referencedRoots() throws Exception {
        assertThat(TemplateRenderer.referencedRoots(mapper.readTree(
                "{\"a\":\"{{ params.x }} and {{ steps.classify.reason & 'state' }}\",\"b\":\"{{ $count(transcript.messages) }}\"}")))
                .containsExactlyInAnyOrder("params", "steps", "transcript");
    }
}

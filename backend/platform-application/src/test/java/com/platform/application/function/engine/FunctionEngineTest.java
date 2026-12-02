package com.platform.application.function.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FunctionEngineTest {

    private static final UUID ENV = UUID.fromString("00000000-0000-4000-8000-0000000000e1");
    private static final UUID CONV = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
    private static final String TOKEN = "fake-token-123";

    private final ObjectMapper mapper = new ObjectMapper();
    private final JsonataEvaluator jsonata = new JsonataEvaluator(Duration.ofSeconds(2), 200);
    private final TemplateRenderer templates = new TemplateRenderer(jsonata);
    private final FunctionEngine engine = new FunctionEngine(jsonata, templates, FunctionLimits.defaults(), mapper);

    // ------------------------------------------------------------------ fakes

    static final class FakeLlm implements FunctionLlmPort {
        final Deque<Response> scripted = new ArrayDeque<>();
        final List<Request> requests = new ArrayList<>();
        long sleepMs;

        FakeLlm reply(String text) {
            scripted.add(new Response(text, 10, 5, "fake-model"));
            return this;
        }

        @Override
        public Response complete(Request request) {
            requests.add(request);
            if (sleepMs > 0) {
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            Response r = scripted.poll();
            return r != null ? r : new Response("default reply", 1, 1, "fake-model");
        }
    }

    static final class FakeTools implements FunctionToolPort {
        final List<JsonNode> calls = new ArrayList<>();

        @Override
        public JsonNode call(UUID environmentId, UUID conversationId, String toolSlug, JsonNode args) {
            calls.add(args);
            return new ObjectMapper().createObjectNode().put("tool", toolSlug).put("ok", true);
        }
    }

    static final class FakeWebhooks implements FunctionWebhookPort {
        final List<Map<String, String>> headers = new ArrayList<>();
        final List<JsonNode> bodies = new ArrayList<>();
        int status = 200;

        @Override
        public Response send(String method, String url, Map<String, String> h, JsonNode body) {
            headers.add(h);
            bodies.add(body);
            return new Response(status, new ObjectMapper().createObjectNode().put("received", true));
        }
    }

    static final class FakeState implements FunctionStatePort {
        final List<JsonNode> merges = new ArrayList<>();

        @Override
        public JsonNode merge(UUID conversationId, UUID environmentId, JsonNode values, String actor) {
            merges.add(values);
            ObjectNode merged = new ObjectMapper().createObjectNode().put("tier", "gold");
            merged.setAll((ObjectNode) values);
            return merged;
        }
    }

    private final FakeLlm llm = new FakeLlm();
    private final FakeTools tools = new FakeTools();
    private final FakeWebhooks webhooks = new FakeWebhooks();
    private final FakeState state = new FakeState();
    private final Map<String, String> secrets = new java.util.HashMap<>(Map.of("FOLLOWUP_TOKEN", TOKEN));
    private final FunctionPorts ports = new FunctionPorts(llm, tools, webhooks, state,
            (env, key) -> Optional.ofNullable(secrets.get(key)));

    private JsonNode json(String s) {
        try {
            return mapper.readTree(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode transcript() {
        return json("{\"id\":\"t-1\",\"environmentId\":\"" + ENV + "\",\"status\":\"ENDED\",\"startedAt\":\"2026-01-01T00:00:00Z\","
                + "\"messages\":[{\"role\":\"user\",\"content\":\"hi\"},{\"role\":\"assistant\",\"content\":\"hello\"},"
                + "{\"role\":\"user\",\"content\":\"bye\"}],\"text\":\"User: hi\\nAssistant: hello\\nUser: bye\"}");
    }

    private FunctionRunInput input(JsonNode def, JsonNode params, boolean dry, boolean sideEffects) {
        return new FunctionRunInput(def, ENV, CONV, transcript(), json("{\"tier\":\"gold\"}"), params,
                "transcript.ended", "end", dry, sideEffects, "function:test");
    }

    private FunctionRunOutcome run(String def) {
        return engine.run(input(json(def), null, false, false), ports);
    }

    private static String fn(String steps) {
        return "{\"slug\":\"f\",\"steps\":" + steps + "}";
    }

    private static final String LLM = "\"type\":\"llm\",\"modelConfig\":\"" + FunctionDefinitionFixtures.MODEL + "\"";

    // ------------------------------------------------------------------ tests

    @Test
    void linearRunWithoutNextEndsWithOwnOutput() {
        llm.reply("summary text");
        FunctionRunOutcome out = run(fn("[{\"id\":\"a\"," + LLM + ",\"system\":\"Be brief.\",\"prompt\":\"Summarize {{ transcript.text }}\",\"next\":\"b\"},"
                + "{\"id\":\"b\",\"type\":\"transform\",\"expression\":\"$uppercase(steps.a)\"}]"));
        assertThat(out.succeeded()).as(out.error()).isTrue();
        assertThat(out.output().textValue()).isEqualTo("SUMMARY TEXT");
        assertThat(out.steps()).extracting(StepTrace::stepId).containsExactly("a", "b");
        assertThat(out.steps().get(0).usage()).isEqualTo(new StepUsage(10, 5));
        assertThat(out.steps().get(1).usage()).isNull();
        assertThat(out.steps().get(0).input().get("model").textValue()).isEqualTo(FunctionDefinitionFixtures.MODEL);
        FunctionLlmPort.Request req = llm.requests.get(0);
        assertThat(req.messages()).extracting(FunctionLlmPort.Message::role).containsExactly("system", "user");
        assertThat(req.messages().get(1).text()).isEqualTo("Summarize User: hi\nAssistant: hello\nUser: bye");
        assertThat(req.jsonSchema()).isNull();
        assertThat(req.stepId()).isEqualTo("a");
    }

    @Test
    void ifBranching() {
        String def = fn("[{\"id\":\"check\",\"type\":\"if\",\"when\":\"state.tier = 'gold'\",\"then\":\"gold\",\"else\":\"other\"},"
                + "{\"id\":\"gold\",\"type\":\"transform\",\"expression\":\"'G'\"},"
                + "{\"id\":\"other\",\"type\":\"transform\",\"expression\":\"'O'\"}]");
        FunctionRunOutcome out = run(def);
        assertThat(out.output().textValue()).isEqualTo("G");
        assertThat(out.steps().get(0).output()).isEqualTo(json("{\"matched\":true}"));

        FunctionRunOutcome silver = engine.run(new FunctionRunInput(json(def), ENV, CONV, null, json("{\"tier\":\"silver\"}"),
                null, "manual", null, false, false, "u"), ports);
        assertThat(silver.output().textValue()).isEqualTo("O");
    }

    @Test
    void ifWithoutElseEndsRunWithLastNonBranchOutput() {
        FunctionRunOutcome out = run(fn("[{\"id\":\"a\",\"type\":\"transform\",\"expression\":\"42\",\"next\":\"check\"},"
                + "{\"id\":\"check\",\"type\":\"if\",\"when\":\"false\",\"then\":\"b\"},"
                + "{\"id\":\"b\",\"type\":\"transform\",\"expression\":\"'never'\"}]"));
        assertThat(out.succeeded()).isTrue();
        assertThat(out.output().intValue()).isEqualTo(42);
        assertThat(out.steps()).hasSize(2);
    }

    @Test
    void switchBranching() {
        String def = fn("[{\"id\":\"route\",\"type\":\"switch\",\"cases\":["
                + "{\"when\":\"params.n = 1\",\"next\":\"one\"},{\"when\":\"params.n = 2\",\"next\":\"two\"}],\"default\":\"other\"},"
                + "{\"id\":\"one\",\"type\":\"end\",\"output\":\"one\"},"
                + "{\"id\":\"two\",\"type\":\"end\",\"output\":\"two\"},"
                + "{\"id\":\"other\",\"type\":\"end\",\"output\":\"{{ steps.route }}\"}]");
        ObjectNode withParams = (ObjectNode) json(def);
        withParams.putObject("params").putObject("n").put("type", "integer").put("default", 9);
        FunctionRunOutcome two = engine.run(input(withParams, json("{\"n\":2}"), false, false), ports);
        assertThat(two.output().textValue()).isEqualTo("two");
        assertThat(two.steps().get(0).output()).isEqualTo(json("{\"matched\":\"1\"}"));
        FunctionRunOutcome other = engine.run(input(withParams, null, false, false), ports);
        assertThat(other.output()).isEqualTo(json("{\"matched\":\"default\"}"));
    }

    @Test
    void transformSeesContext() {
        FunctionRunOutcome out = run(fn("[{\"id\":\"shape\",\"type\":\"transform\","
                + "\"expression\":\"{ 'turns': $count(transcript.messages), 'trigger': trigger.type, 'tier': state.tier }\"}]"));
        assertThat(out.output()).isEqualTo(json("{\"turns\":3,\"trigger\":\"transcript.ended\",\"tier\":\"gold\"}"));
    }

    @Test
    void endOutputDefaultVersusTemplate() {
        FunctionRunOutcome dflt = run(fn("[{\"id\":\"a\",\"type\":\"transform\",\"expression\":\"{'x': 1}\",\"next\":\"done\"},"
                + "{\"id\":\"done\",\"type\":\"end\"}]"));
        assertThat(dflt.output()).isEqualTo(json("{\"x\":1}"));
        FunctionRunOutcome tpl = run(fn("[{\"id\":\"a\",\"type\":\"transform\",\"expression\":\"{'x': 1}\",\"next\":\"done\"},"
                + "{\"id\":\"done\",\"type\":\"end\",\"output\":{\"value\":\"{{ steps.a.x }}\",\"label\":\"x={{ steps.a.x }}\"}}]"));
        assertThat(tpl.output()).isEqualTo(json("{\"value\":1,\"label\":\"x=1\"}"));
        assertThat(tpl.steps().get(1).input().isNull()).isTrue();
    }

    @Test
    void stepLimitWithLoop() {
        FunctionRunOutcome out = run(fn("[{\"id\":\"a\",\"type\":\"transform\",\"expression\":\"1\",\"next\":\"b\"},"
                + "{\"id\":\"b\",\"type\":\"if\",\"when\":\"true\",\"then\":\"a\"}]"));
        assertThat(out.succeeded()).isFalse();
        assertThat(out.error()).isEqualTo("step limit exceeded (50)");
        assertThat(out.steps()).hasSize(50);
    }

    @Test
    void runTimeout() {
        FunctionEngine tiny = new FunctionEngine(jsonata, templates, new FunctionLimits(50, Duration.ofMillis(30), 1000), mapper);
        llm.sleepMs = 80;
        FunctionRunOutcome out = tiny.run(input(json(fn("[{\"id\":\"a\"," + LLM + ",\"prompt\":\"p\",\"next\":\"b\"},"
                + "{\"id\":\"b\",\"type\":\"transform\",\"expression\":\"1\"}]")), null, false, false), ports);
        assertThat(out.succeeded()).isFalse();
        assertThat(out.error()).isEqualTo("run timed out");
        assertThat(out.steps()).hasSize(1);
    }

    private static final String SCHEMA_STEP = "[{\"id\":\"c\"," + LLM + ",\"prompt\":\"classify\",\"output\":{\"retries\":%d,\"schema\":"
            + "{\"type\":\"object\",\"required\":[\"resolved\"],\"properties\":{\"resolved\":{\"type\":\"boolean\"}}}}}]";

    @Test
    void schemaRetrySucceedsOnSecondAttempt() {
        llm.reply("{\"resolved\": \"maybe\"}").reply("{\"resolved\": true}");
        FunctionRunOutcome out = run(fn(SCHEMA_STEP.formatted(1)));
        assertThat(out.succeeded()).as(out.error()).isTrue();
        assertThat(out.output()).isEqualTo(json("{\"resolved\":true}"));
        assertThat(out.steps().get(0).usage()).isEqualTo(new StepUsage(20, 10));
        assertThat(llm.requests).hasSize(2);
        FunctionLlmPort.Request first = llm.requests.get(0);
        assertThat(first.jsonSchema()).isNotNull();
        assertThat(first.messages().get(0).role()).isEqualTo("system");
        assertThat(first.messages().get(0).text()).contains("JSON Schema");
        List<FunctionLlmPort.Message> retry = llm.requests.get(1).messages();
        assertThat(retry).extracting(FunctionLlmPort.Message::role).containsExactly("system", "user", "assistant", "user");
        assertThat(retry.get(3).text()).contains("did not match");
    }

    @Test
    void schemaAlwaysInvalidFailsAfterRetries() {
        llm.reply("nope").reply("still nope").reply("{\"resolved\": 1}");
        FunctionRunOutcome out = run(fn(SCHEMA_STEP.formatted(2)));
        assertThat(out.succeeded()).isFalse();
        assertThat(llm.requests).hasSize(3);
        assertThat(out.error()).startsWith("step c: model output did not match output.schema:");
        assertThat(out.steps().get(0).status()).isEqualTo(StepStatus.FAILED);
        assertThat(out.steps().get(0).usage()).isEqualTo(new StepUsage(30, 15));
        assertThat(out.output()).isNull();
    }

    @Test
    void fencedJsonExtraction() {
        llm.reply("Sure! Here you go:\n```json\n{\"resolved\": false}\n```\nAnything else?");
        FunctionRunOutcome out = run(fn(SCHEMA_STEP.formatted(0)));
        assertThat(out.succeeded()).as(out.error()).isTrue();
        assertThat(out.output()).isEqualTo(json("{\"resolved\":false}"));
        assertThat(engine.extractJson("The answer is {\"resolved\": true, \"note\": \"a } b\"} ok"))
                .isEqualTo(json("{\"resolved\":true,\"note\":\"a } b\"}"));
    }

    private static final String SIDE_EFFECTS = fn("[{\"id\":\"s\",\"type\":\"set_state\",\"values\":{\"needs_followup\":true,"
            + "\"reason\":\"r-{{ params.x }}\"},\"next\":\"t\"},"
            + "{\"id\":\"t\",\"type\":\"call_tool\",\"tool\":\"order-lookup\",\"args\":{\"followup\":\"{{ state.needs_followup }}\"},\"next\":\"w\"},"
            + "{\"id\":\"w\",\"type\":\"webhook\",\"url\":\"https://example.com/hook\",\"headers\":{\"Authorization\":\"Bearer {{ secrets.FOLLOWUP_TOKEN }}\","
            + "\"X-Trace\":\"plain\"},\"body\":{\"t\":\"{{ secrets.FOLLOWUP_TOKEN }}\",\"tier\":\"{{ state.tier }}\"},\"next\":\"done\"},"
            + "{\"id\":\"done\",\"type\":\"end\",\"output\":{\"state\":\"{{ state }}\",\"hook\":\"{{ steps.w }}\"}}]")
            .replace("{\"slug\":\"f\",", "{\"slug\":\"f\",\"params\":{\"x\":{\"type\":\"string\",\"default\":\"dflt\"}},");

    @Test
    void dryRunDoesNotCallSideEffectPorts() {
        FunctionRunOutcome out = engine.run(input(json(SIDE_EFFECTS), null, true, false), ports);
        assertThat(out.succeeded()).as(out.error()).isTrue();
        assertThat(state.merges).isEmpty();
        assertThat(tools.calls).isEmpty();
        assertThat(webhooks.bodies).isEmpty();
        assertThat(out.steps()).extracting(StepTrace::status)
                .containsExactly(StepStatus.DRY, StepStatus.DRY, StepStatus.DRY, StepStatus.SUCCEEDED);
        assertThat(out.steps().get(0).output()).isEqualTo(json("{\"needs_followup\":true,\"reason\":\"r-dflt\"}"));
        // later steps see the locally merged state
        assertThat(out.steps().get(1).input()).isEqualTo(json("{\"tool\":\"order-lookup\",\"args\":{\"followup\":true}}"));
        assertThat(out.output().get("state")).isEqualTo(json("{\"tier\":\"gold\",\"needs_followup\":true,\"reason\":\"r-dflt\"}"));
        assertThat(out.output().toString()).doesNotContain(TOKEN);
        assertThat(out.steps().toString()).doesNotContain(TOKEN);
    }

    @Test
    void sideEffectsTrueCallsPortsInTestMode() {
        FunctionRunOutcome out = engine.run(input(json(SIDE_EFFECTS), json("{\"x\":\"given\"}"), true, true), ports);
        assertThat(out.succeeded()).as(out.error()).isTrue();
        assertThat(state.merges).hasSize(1);
        assertThat(tools.calls).hasSize(1);
        assertThat(webhooks.bodies).hasSize(1);
        assertThat(out.steps()).extracting(StepTrace::status).containsOnly(StepStatus.SUCCEEDED);
        assertThat(out.params()).isEqualTo(json("{\"x\":\"given\"}"));
        assertThat(out.output().get("hook")).isEqualTo(json("{\"status\":200,\"body\":{\"received\":true}}"));
    }

    @Test
    void secretsAreResolvedAndRedacted() {
        FunctionRunOutcome out = engine.run(input(json(SIDE_EFFECTS), null, false, false), ports);
        assertThat(out.succeeded()).as(out.error()).isTrue();
        // the real port got the real value
        assertThat(webhooks.headers.get(0)).containsEntry("Authorization", "Bearer " + TOKEN).containsEntry("X-Trace", "plain");
        assertThat(webhooks.bodies.get(0).get("t").textValue()).isEqualTo(TOKEN);
        // the trace did not
        JsonNode hookInput = out.steps().get(2).input();
        assertThat(hookInput.get("headers").get("Authorization").textValue()).isEqualTo("[redacted]");
        assertThat(hookInput.get("headers").get("X-Trace").textValue()).isEqualTo("plain");
        assertThat(hookInput.get("body").get("t").textValue()).isEqualTo("[redacted]");
        assertThat(hookInput.get("method").textValue()).isEqualTo("POST");
        assertThat(out.steps().toString()).doesNotContain(TOKEN);
        assertThat(out.output().toString()).doesNotContain(TOKEN);
    }

    @Test
    void secretEchoedByWebhookIsRedactedFromLaterSteps() {
        FunctionWebhookPort echo = (m, u, h, body) -> new FunctionWebhookPort.Response(200, body);
        FunctionPorts p = new FunctionPorts(llm, tools, echo, state, (env, key) -> Optional.of(TOKEN));
        FunctionRunOutcome out = engine.run(input(json(fn("[{\"id\":\"w\",\"type\":\"webhook\",\"url\":\"https://example.com\","
                + "\"body\":{\"k\":\"x{{ secrets.K }}x\"},\"next\":\"t\"},"
                + "{\"id\":\"t\",\"type\":\"transform\",\"expression\":\"steps.w.body.k\"}]")), null, false, false), p);
        assertThat(out.succeeded()).isTrue();
        assertThat(out.output().textValue()).isEqualTo("x[redacted]x");
    }

    @Test
    void missingSecretFailsTheStep() {
        secrets.clear();
        FunctionRunOutcome out = engine.run(input(json(SIDE_EFFECTS), null, false, false), ports);
        assertThat(out.succeeded()).isFalse();
        assertThat(out.error()).isEqualTo("step w: secret 'FOLLOWUP_TOKEN' is not defined");
        assertThat(webhooks.bodies).isEmpty();
        assertThat(out.steps().get(2).status()).isEqualTo(StepStatus.FAILED);
    }

    @Test
    void webhookErrorStatusFailsTheRun() {
        webhooks.status = 500;
        FunctionRunOutcome out = engine.run(input(json(SIDE_EFFECTS), null, false, false), ports);
        assertThat(out.succeeded()).isFalse();
        assertThat(out.error()).isEqualTo("step w: webhook returned 500");
        assertThat(out.steps()).hasSize(3);
        assertThat(out.steps().get(2).output().get("status").intValue()).isEqualTo(500);
    }

    @Test
    void portExceptionsAreSanitized() {
        FunctionLlmPort boom = r -> {
            throw new IllegalStateException("connect to 10.0.0.5:5432 failed, password=fake-pw");
        };
        FunctionRunOutcome out = engine.run(input(json(fn("[{\"id\":\"a\"," + LLM + ",\"prompt\":\"p\"}]")), null, false, false),
                new FunctionPorts(boom, tools, webhooks, state, (e, k) -> Optional.empty()));
        assertThat(out.error()).isEqualTo("step a: llm step failed (IllegalStateException)");

        FunctionStatePort invalid = (c, e, v, a) -> {
            throw new IllegalArgumentException("state.x: must be a number");
        };
        FunctionRunOutcome out2 = engine.run(input(json(fn("[{\"id\":\"s\",\"type\":\"set_state\",\"values\":{\"x\":\"a\"}}]")),
                null, false, false), new FunctionPorts(llm, tools, webhooks, invalid, (e, k) -> Optional.empty()));
        assertThat(out2.error()).isEqualTo("step s: state.x: must be a number");
    }

    @Test
    void params() {
        JsonNode def = json("{\"slug\":\"f\",\"params\":{\"lang\":{\"type\":\"string\",\"default\":\"en\"},"
                + "\"n\":{\"type\":\"integer\",\"required\":true},\"opt\":{\"type\":\"boolean\"}},"
                + "\"steps\":[{\"id\":\"a\",\"type\":\"transform\",\"expression\":\"params\"}]}");
        FunctionRunOutcome ok = engine.run(input(def, json("{\"n\":3.0}"), false, false), ports);
        assertThat(ok.succeeded()).as(ok.error()).isTrue();
        assertThat(ok.params()).isEqualTo(json("{\"lang\":\"en\",\"n\":3}"));
        assertThat(ok.output()).isEqualTo(json("{\"lang\":\"en\",\"n\":3}"));

        FunctionRunOutcome missing = engine.run(input(def, null, false, false), ports);
        assertThat(missing.succeeded()).isFalse();
        assertThat(missing.error()).isEqualTo("params.n: is required");
        assertThat(missing.steps()).isEmpty();

        FunctionRunOutcome wrongType = engine.run(input(def, json("{\"n\":\"three\"}"), false, false), ports);
        assertThat(wrongType.error()).isEqualTo("params.n: must be of type integer");
        assertThat(engine.run(input(def, json("{\"n\":1.5}"), false, false), ports).error())
                .isEqualTo("params.n: must be of type integer");
        assertThat(engine.run(input(def, json("{\"n\":1,\"zzz\":1}"), false, false), ports).error())
                .isEqualTo("params.zzz: unknown parameter");
        assertThatThrownBy(() -> engine.applyParams(def, json("[1]"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void invalidDefinitionFailsWithoutSteps() {
        FunctionRunOutcome out = run(fn("[{\"id\":\"a\",\"type\":\"transform\",\"expression\":\"1\",\"next\":\"nope\"}]"));
        assertThat(out.succeeded()).isFalse();
        assertThat(out.error()).startsWith("invalid definition: steps[0].next");
        assertThat(out.steps()).isEmpty();
    }

    @Test
    void setStateWithoutTranscriptFails() {
        FunctionRunOutcome out = engine.run(new FunctionRunInput(json(fn("[{\"id\":\"s\",\"type\":\"set_state\",\"values\":{\"a\":1}}]")),
                ENV, null, null, null, null, "manual", null, false, false, "u"), ports);
        assertThat(out.error()).isEqualTo("step s: set_state needs a transcript");
    }

    @Test
    void systemVariablesAreAReadOnlyContextField_usableInTemplatesAndGuards() {
        JsonNode system = json("{\"vf_now\":\"2030-01-02T03:04:05Z\",\"vf_date\":\"2030-01-02\",\"turn\":3}");
        JsonNode def = json(fn("[{\"id\":\"a\",\"type\":\"transform\",\"expression\":\"system.vf_date & '/' & $string(system.turn)\","
                + "\"next\":\"b\"},{\"id\":\"b\",\"type\":\"end\",\"output\":\"at {{ system.vf_now }}: {{ steps.a }}\"}]"));
        FunctionRunOutcome out = engine.run(input(def, null, false, false).withSystem(system), ports);
        assertThat(out.succeeded()).as(String.valueOf(out.error())).isTrue();
        assertThat(out.output().asText()).isEqualTo("at 2030-01-02T03:04:05Z: 2030-01-02/3");

        JsonNode ctx = engine.buildContext(input(def, null, false, false).withSystem(system), json("{}"));
        assertThat(ctx.get("system")).isEqualTo(system);
        assertThat(engine.evaluateTriggerGuard("system.turn > 2", ctx)).isTrue();
        // A copy: the run cannot mutate the caller's node, and state never contains system values.
        assertThat(ctx.get("system")).isNotSameAs(system);
        assertThat(ctx.get("state").has("vf_now")).isFalse();
        // Without system variables the field is an empty object.
        assertThat(engine.buildContext(input(def, null, false, false), json("{}")).get("system")).isEqualTo(json("{}"));
    }

    @Test
    void contextTruncatesTranscriptFromStartAndGuardsTriggers() {
        FunctionEngine small = new FunctionEngine(jsonata, templates, new FunctionLimits(50, Duration.ofMinutes(1), 5), mapper);
        JsonNode ctx = small.buildContext(input(json(fn("[{\"id\":\"a\",\"type\":\"end\"}]")), null, false, false), json("{}"));
        assertThat(ctx.get("transcript").get("text").textValue()).isEqualTo(": bye");
        assertThat(ctx.get("trigger")).isEqualTo(json("{\"type\":\"transcript.ended\",\"reason\":\"end\"}"));
        assertThat(ctx.get("steps")).isEqualTo(json("{}"));
        assertThat(small.evaluateTriggerGuard("$count(transcript.messages) > 2", ctx)).isTrue();
        assertThat(small.evaluateTriggerGuard("$count(transcript.messages) > 5", ctx)).isFalse();
        assertThat(small.evaluateTriggerGuard(null, ctx)).isTrue();
        // the caller's transcript is not mutated
        assertThat(transcript().get("text").textValue()).hasSize(35);
    }

    @Test
    void specExampleRunsEndToEndDry() {
        llm.reply("```json\n{\"resolved\": false, \"reason\": \"customer unhappy\"}\n```");
        FunctionRunOutcome out = engine.run(input(FunctionDefinitionFixtures.specExample(mapper), null, true, false), ports);
        assertThat(out.succeeded()).as(out.error()).isTrue();
        assertThat(out.steps()).extracting(StepTrace::stepId).containsExactly("classify", "route", "escalate", "notify", "done");
        assertThat(out.output()).isEqualTo(json("{\"resolved\":false,\"reason\":\"customer unhappy\"}"));
        assertThat(llm.requests.get(0).messages().get(1).text()).contains("Language: en").contains("Customer tier: gold");
        assertThat(llm.requests.get(0).temperature()).isEqualTo(0.0);
        assertThat(llm.requests.get(0).maxTokens()).isEqualTo(800);
    }
}

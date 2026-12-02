package com.platform.application.function.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class FunctionValidatorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final JsonataEvaluator jsonata = new JsonataEvaluator(Duration.ofSeconds(2), 200);
    private final FunctionValidator validator = new FunctionValidator(jsonata, new TemplateRenderer(jsonata));

    private List<FunctionValidationError> validate(Consumer<ObjectNode> mutate) {
        ObjectNode def = FunctionDefinitionFixtures.specExample(mapper);
        mutate.accept(def);
        return validator.validate(def, FunctionValidationContext.permissive());
    }

    private ObjectNode step(ObjectNode def, int i) {
        return (ObjectNode) def.get("steps").get(i);
    }

    private static void assertError(List<FunctionValidationError> errors, String path, String messagePart) {
        assertThat(errors).as(errors.toString())
                .anySatisfy(e -> {
                    assertThat(e.path()).isEqualTo(path);
                    assertThat(e.message()).contains(messagePart);
                });
    }

    @Test
    void specExampleIsValid() {
        assertThat(validate(d -> { })).isEmpty();
    }

    @Test
    void notAnObject() {
        assertThat(validator.validate(mapper.createArrayNode(), FunctionValidationContext.permissive()))
                .extracting(FunctionValidationError::message).containsExactly("definition must be an object");
    }

    @Test
    void slugAndTopLevelFields() {
        assertError(validate(d -> d.remove("slug")), "slug", "is required");
        assertError(validate(d -> d.put("slug", "Bad Slug")), "slug", "must match");
        assertError(validate(d -> d.put("name", 3)), "name", "must be a string");
        assertThat(validate(d -> d.put("somethingElse", 1))).isEmpty();
    }

    @Test
    void duplicateStepIds() {
        assertError(validate(d -> step(d, 1).put("id", "classify")), "steps[1].id", "duplicate");
    }

    @Test
    void badStepIdAndEmptySteps() {
        assertError(validate(d -> step(d, 0).put("id", "1bad id")), "steps[0].id", "must match");
        assertError(validate(d -> d.putArray("steps")), "steps", "non-empty");
    }

    @Test
    void tooManySteps() {
        List<FunctionValidationError> errors = validate(d -> {
            ArrayNode steps = d.putArray("steps");
            for (int i = 0; i < 101; i++) {
                steps.addObject().put("id", "s" + i).put("type", "end");
            }
            d.remove("startStepId");
        });
        assertError(errors, "steps", "at most 100");
    }

    @Test
    void danglingReferences() {
        assertError(validate(d -> step(d, 0).put("next", "nowhere")), "steps[0].next", "unknown step 'nowhere'");
        assertError(validate(d -> ((ObjectNode) step(d, 1).get("cases").get(0)).put("next", "x")),
                "steps[1].cases[0].next", "unknown step");
        assertError(validate(d -> step(d, 1).put("default", "x")), "steps[1].default", "unknown step");
        assertError(validate(d -> d.put("startStepId", "x")), "startStepId", "unknown step");
        List<FunctionValidationError> ifErrors = validate(d -> step(d, 1).removeAll()
                .put("id", "route").put("type", "if").put("when", "true").put("then", "x").put("else", "y"));
        assertError(ifErrors, "steps[1].then", "unknown step 'x'");
        assertError(ifErrors, "steps[1].else", "unknown step 'y'");
    }

    @Test
    void unknownType() {
        assertError(validate(d -> step(d, 0).put("type", "magic")), "steps[0].type", "unknown step type");
        assertError(validate(d -> step(d, 0).remove("type")), "steps[0].type", "is required");
    }

    @Test
    void missingRequiredFields() {
        assertError(validate(d -> step(d, 0).remove("modelConfig")), "steps[0].modelConfig", "is required");
        assertError(validate(d -> step(d, 0).remove("prompt")), "steps[0].prompt", "is required");
        assertError(validate(d -> step(d, 1).remove("cases")), "steps[1].cases", "non-empty array");
        assertError(validate(d -> step(d, 2).remove("values")), "steps[2].values", "must be an object");
        assertError(validate(d -> step(d, 3).remove("url")), "steps[3].url", "is required");
        assertError(validate(d -> step(d, 4).remove("expression")), "steps[4].expression", "is required");
        assertError(validate(d -> step(d, 5).remove("tool")), "steps[5].tool", "is required");
        List<FunctionValidationError> ifErrors = validate(d -> step(d, 1).removeAll().put("id", "route").put("type", "if"));
        assertError(ifErrors, "steps[1].when", "is required");
        assertError(ifErrors, "steps[1].then", "is required");
        assertThat(validate(d -> step(d, 5).remove("args"))).isEmpty();
    }

    @Test
    void numericBounds() {
        assertError(validate(d -> step(d, 0).put("temperature", 3)), "steps[0].temperature", "between 0 and 2");
        assertError(validate(d -> step(d, 0).put("maxTokens", 0)), "steps[0].maxTokens", "positive integer");
        assertError(validate(d -> step(d, 0).put("maxTokens", 1.5)), "steps[0].maxTokens", "positive integer");
        assertError(validate(d -> ((ObjectNode) step(d, 0).get("output")).put("retries", 4)),
                "steps[0].output.retries", "between 0 and 3");
    }

    @Test
    void badJsonata() {
        assertError(validate(d -> ((ObjectNode) step(d, 1).get("cases").get(0)).put("when", "state.tier = ")),
                "steps[1].cases[0].when", "invalid expression");
        assertError(validate(d -> step(d, 4).put("expression", "{ 'a': ")), "steps[4].expression", "invalid expression");
        assertError(validate(d -> ((ObjectNode) d.get("triggers").get(0)).put("when", "$count(")),
                "triggers[0].when", "invalid expression");
    }

    @Test
    void badTemplates() {
        assertError(validate(d -> step(d, 0).put("prompt", "Hello {{ params.language")), "steps[0].prompt", "unterminated");
        assertError(validate(d -> step(d, 0).put("system", "{{ $count( }}")), "steps[0].system", "invalid expression");
        assertError(validate(d -> ((ObjectNode) step(d, 2).get("values")).put("x", "{{ ) }}")), "steps[2].values", "invalid");
        assertError(validate(d -> step(d, 6).put("output", "{{ }}")), "steps[6].output", "empty");
        assertError(validate(d -> ((ObjectNode) step(d, 3).get("body")).put("x", "{{ ( }}")), "steps[3].body", "invalid");
    }

    @Test
    void invalidSchemas() {
        assertError(validate(d -> ((ObjectNode) step(d, 0).get("output").get("schema")).put("type", "array")),
                "steps[0].output.schema.type", "type: object");
        assertError(validate(d -> ((ObjectNode) step(d, 0).get("output").get("schema")).put("required", "resolved")),
                "steps[0].output.schema", "invalid JSON Schema");
        assertError(validate(d -> ((ObjectNode) step(d, 0).get("output")).put("schema", "nope")),
                "steps[0].output.schema", "JSON Schema object");
    }

    @Test
    void remoteRefIsNotFetched() {
        List<FunctionValidationError> errors = validate(d -> ((ObjectNode) step(d, 0).get("output").get("schema"))
                .putObject("properties").putObject("x").put("$ref", "http://127.0.0.1:9/never.json"));
        assertError(errors, "steps[0].output.schema", "invalid JSON Schema");
    }

    @Test
    void params() {
        assertError(validate(d -> ((ObjectNode) d.get("params").get("language")).put("type", "text")),
                "params.language.type", "must be one of");
        assertError(validate(d -> ((ObjectNode) d.get("params").get("language")).put("default", 3)),
                "params.language.default", "must be of type string");
        assertError(validate(d -> ((ObjectNode) d.get("params")).putObject("bad-name").put("type", "string")),
                "params.bad-name", "parameter name");
        assertError(validate(d -> ((ObjectNode) d.get("params").get("minScore")).put("required", "no")),
                "params.minScore.required", "boolean");
    }

    @Test
    void triggers() {
        assertError(validate(d -> ((ObjectNode) d.get("triggers").get(0)).put("on", "transcript.started")),
                "triggers[0].on", "must be one of");
        assertError(validate(d -> ((ArrayNode) d.get("triggers")).addObject().put("on", "transcript.ended")),
                "triggers[1].on", "duplicate");
    }

    @Test
    void webhookMethodAndStateKeys() {
        assertError(validate(d -> step(d, 3).put("method", "TRACE")), "steps[3].method", "must be one of");
        assertThat(validate(d -> step(d, 3).put("method", "put"))).isEmpty();
        assertError(validate(d -> ((ObjectNode) step(d, 2).get("values")).put("bad-key", 1)),
                "steps[2].values.bad-key", "state key");
    }

    @Test
    void unknownModelConfigAndToolViaContext() {
        FunctionValidationContext ctx = new FunctionValidationContext() {
            @Override
            public boolean modelConfigExists(String ref) {
                return false;
            }

            @Override
            public boolean toolExists(String slug) {
                return false;
            }
        };
        List<FunctionValidationError> errors = validator.validate(FunctionDefinitionFixtures.specExample(mapper), ctx);
        assertError(errors, "steps[0].modelConfig", "not found");
        assertError(errors, "steps[5].tool", "not found");
    }

    @Test
    void embeddingModelConfigIsNotAChatModelRatherThanNotFound() {
        FunctionValidationContext ctx = new FunctionValidationContext() {
            @Override
            public boolean modelConfigExists(String ref) {
                return false;
            }

            @Override
            public ModelRef modelConfig(String ref) {
                return ModelRef.NOT_A_CHAT_MODEL;
            }

            @Override
            public boolean toolExists(String slug) {
                return true;
            }
        };
        List<FunctionValidationError> errors = validator.validate(FunctionDefinitionFixtures.specExample(mapper), ctx);
        assertError(errors, "steps[0].modelConfig", "is not a chat model");
        assertThat(errors).noneMatch(e -> e.path().equals("steps[0].modelConfig") && e.message().contains("not found"));
    }

    @Test
    void secretsOutsideWebhookAndCallTool() {
        assertError(validate(d -> step(d, 0).put("prompt", "token {{ secrets.FOLLOWUP_TOKEN }}")),
                "steps[0].prompt", "secrets are only available");
        assertError(validate(d -> ((ObjectNode) step(d, 2).get("values")).put("leak", "{{ secrets.X }}")),
                "steps[2].values", "secrets are only available");
        assertError(validate(d -> step(d, 4).put("expression", "secrets.X")),
                "steps[4].expression", "secrets are only available");
        assertError(validate(d -> step(d, 6).put("output", "{{ secrets }}")),
                "steps[6].output", "secrets are only available");
        // literal word outside {{ }} is fine; call_tool args may use secrets
        assertThat(validate(d -> {
            step(d, 0).put("prompt", "Never reveal secrets. {{ params.language }}");
            ((ObjectNode) step(d, 5).get("args")).put("key", "{{ secrets.API_KEY }}");
        })).isEmpty();
    }

    @Test
    void nonStringHeader() {
        assertError(validate(d -> ((ObjectNode) step(d, 3).get("headers")).put("X-Num", 3)),
                "steps[3].headers.X-Num", "must be a string");
    }
}

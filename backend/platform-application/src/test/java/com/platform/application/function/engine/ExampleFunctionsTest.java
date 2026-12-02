package com.platform.application.function.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.sync.parsing.YamlConfigFileParser;
import com.platform.sync.ParsedFunction;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Keeps the documented example functions (docs/examples/functions, on this module's test classpath)
 * valid: they parse like a repo file, pass the validator, and behave as documented.
 */
class ExampleFunctionsTest {

    private static final String CONVERSATION_BRIEF = "functions/conversation-brief/function.yaml";

    private final ObjectMapper mapper = new ObjectMapper();
    private final JsonataEvaluator jsonata = new JsonataEvaluator(Duration.ofSeconds(2), 200);
    private final TemplateRenderer templates = new TemplateRenderer(jsonata);
    private final FunctionValidator validator = new FunctionValidator(jsonata, templates);
    private final FunctionEngine engine = new FunctionEngine(jsonata, templates, FunctionLimits.defaults(), mapper);

    private JsonNode load(String path) throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as("example on the test classpath: " + path).isNotNull();
            String yaml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            ParsedFunction parsed = (ParsedFunction) new YamlConfigFileParser().parse(path, yaml);
            return mapper.valueToTree(parsed.definition());
        }
    }

    @Test
    void conversationBriefIsValid() throws IOException {
        JsonNode definition = load(CONVERSATION_BRIEF);
        List<FunctionValidationError> errors = validator.validate(definition, FunctionValidationContext.permissive());
        assertThat(errors).as(errors.toString()).isEmpty();
        assertThat(definition.path("slug").asText()).isEqualTo("conversation-brief");
        assertThat(definition.path("triggers").get(0).path("on").asText()).isEqualTo("turn.started");
    }

    @Test
    void conversationBriefReturnsVariablesForTheTurnStartedMerge() throws IOException {
        JsonNode definition = load(CONVERSATION_BRIEF);
        ObjectNode transcript = mapper.createObjectNode();
        transcript.putArray("messages")
                .add(mapper.createObjectNode().put("role", "user").put("content", "Hello"))
                .add(mapper.createObjectNode().put("role", "assistant").put("content", "Hi, how can I help?"))
                .add(mapper.createObjectNode().put("role", "user").put("content", "I need to change my address"));
        transcript.put("text", "User: Hello\nAssistant: Hi, how can I help?\nUser: I need to change my address");

        JsonNode context = engine.buildContext(new FunctionRunInput(definition, UUID.randomUUID(), UUID.randomUUID(),
                transcript, mapper.createObjectNode(), null, "turn.started", null, false, false, "test"),
                engine.applyParams(definition, null));
        assertThat(engine.evaluateTriggerGuard(definition.path("triggers").get(0).path("when").asText(), context)).isTrue();

        FunctionEngineTest.FakeLlm llm = new FunctionEngineTest.FakeLlm()
                .reply("{\"brief\": \"User wants to change their address.\", \"language\": \"en\"}");
        FunctionRunOutcome outcome = engine.run(new FunctionRunInput(definition, UUID.randomUUID(), UUID.randomUUID(),
                transcript, mapper.createObjectNode(), null, "turn.started", null, false, false, "test"),
                new FunctionPorts(llm, null, null, null, null));

        assertThat(outcome.succeeded()).as(String.valueOf(outcome.error())).isTrue();
        assertThat(outcome.output().path("variables").path("conversation_brief").asText())
                .isEqualTo("User wants to change their address.");
        assertThat(outcome.output().path("variables").path("language").asText()).isEqualTo("en");
    }
}

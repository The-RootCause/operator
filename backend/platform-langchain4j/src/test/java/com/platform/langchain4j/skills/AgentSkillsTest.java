package com.platform.langchain4j.skills;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Agent;
import com.platform.domain.SyncStatus;
import com.platform.langchain4j.assembly.AgentAssemblerImpl;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;
import com.platform.langchain4j.runtime.RuntimeOptionsException;
import com.platform.langchain4j.variables.VariableResolver;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** runtime.skills parsing, the skills tool mode (scoped tools, activation memory) and the {{x}} regression (7c). */
class AgentSkillsTest {

    private final ObjectMapper json = new ObjectMapper();

    private static SkillsPort.ResolvedSkill skill(String name, String content, List<String> tools) {
        return new SkillsPort.ResolvedSkill(name, "Use for " + name, content, Map.of("faq.md", "# FAQ"), tools);
    }

    private static Map<ToolSpecification, ToolExecutor> tools(String... names) {
        Map<ToolSpecification, ToolExecutor> map = new LinkedHashMap<>();
        for (String name : names) {
            map.put(ToolSpecification.builder().name(name).description(name).build(), (request, memoryId) -> name + " ran");
        }
        return map;
    }

    // ------------------------------------------------------------------ runtime.skills

    @Test
    void parsesListAndObjectFormsCanonically() throws Exception {
        AgentRuntimeOptions list = AgentRuntimeOptions.parse(json.readTree(
                "{\"skills\":[\"refund-policy\",{\"name\":\"tone\",\"description\":\"Voice\",\"content\":\"Be kind.\"}]}"));
        assertThat(list.skills().librarySlugs()).containsExactly("refund-policy");
        assertThat(list.skills().inline()).hasSize(1);
        assertThat(list.toJson().get("skills").isArray()).isTrue();

        AgentRuntimeOptions scoped = AgentRuntimeOptions.parse(json.readTree("{\"skills\":{\"items\":[\"refund-policy\"],\"scopeTools\":true}}"));
        assertThat(scoped.skills().scopeTools()).isTrue();
        assertThat(scoped.toJson().get("skills").get("scopeTools").asBoolean()).isTrue();

        // scopeTools false collapses to the plain list; an unchanged block round-trips.
        AgentRuntimeOptions collapsed = AgentRuntimeOptions.parse(json.readTree("{\"skills\":{\"items\":[\"a\"],\"scopeTools\":false}}"));
        assertThat(collapsed.toJson()).isEqualTo(json.readTree("{\"skills\":[\"a\"]}"));
        assertThat(AgentRuntimeOptions.canonicalize(list.toJson())).isEqualTo(list.toJson());
    }

    @Test
    void rejectsBadItemsWithAPath() {
        assertThatThrownBy(() -> AgentRuntimeOptions.parse(json.readTree("{\"skills\":[\"Not A Slug\"]}")))
                .isInstanceOf(RuntimeOptionsException.class).hasMessageContaining("slug");
        assertThatThrownBy(() -> AgentRuntimeOptions.parse(json.readTree("{\"skills\":[{\"name\":\"tone\",\"content\":\"x\"}]}")))
                .isInstanceOfSatisfying(RuntimeOptionsException.class, e -> assertThat(e.getMessage()).contains("description"));
        assertThatThrownBy(() -> AgentRuntimeOptions.parse(json.readTree("{\"skills\":[\"a\",\"a\"]}")))
                .isInstanceOf(RuntimeOptionsException.class).hasMessageContaining("twice");
        assertThatThrownBy(() -> AgentRuntimeOptions.parse(json.readTree("{\"skills\":{\"items\":[],\"scope\":true}}")))
                .isInstanceOf(RuntimeOptionsException.class);
    }

    // ------------------------------------------------------------------ AgentSkills

    @Test
    void scopedToolsMoveIntoUnloadedSkillsAndStayForLoadedOnes() {
        Map<ToolSpecification, ToolExecutor> toolMap = tools("lookup-order", "issue-refund", "search");
        AgentSkills skills = AgentSkills.build(
                List.of(skill("refunds", "Refund steps", List.of("lookup-order", "issue-refund")),
                        skill("tone", "Voice", List.of("search"))),
                true, toolMap, Set.of("tone"), null);

        assertThat(toolMap.keySet()).extracting(ToolSpecification::name).containsExactly("search");
        assertThat(skills.scopedToolNames()).containsExactlyInAnyOrder("lookup-order", "issue-refund");
        ToolProviderResult provided = skills.toolProvider().provideTools(
                ToolProviderRequest.builder().invocationContext(dev.langchain4j.invocation.InvocationContext.builder().chatMemoryId("c").build()).userMessage(UserMessage.from("hi")).messages(List.of(UserMessage.from("hi"))).build());
        assertThat(provided.tools().keySet()).extracting(ToolSpecification::name)
                .contains(AgentSkills.ACTIVATE_TOOL).doesNotContain("lookup-order");
        // The loaded skill's instructions are re-attached; the unloaded one is only in the catalog.
        assertThat(skills.promptBlock()).contains("## Loaded skill: tone\nVoice").doesNotContain("Refund steps").contains("refunds");
    }

    @Test
    void withoutScopingNoToolMoves() {
        Map<ToolSpecification, ToolExecutor> toolMap = tools("lookup-order");
        AgentSkills.build(List.of(skill("refunds", "x", List.of("lookup-order"))), false, toolMap, Set.of(), null);
        assertThat(toolMap).hasSize(1);
        assertThat(AgentSkills.build(List.of(), true, toolMap, Set.of(), null)).isNull();
    }

    @Test
    void activationIsRecorded() {
        List<String> recorded = new ArrayList<>();
        AgentSkills skills = AgentSkills.build(List.of(skill("refunds", "Refund steps", List.of())), false, tools(), Set.of(), recorded::add);
        ToolProviderResult provided = skills.toolProvider().provideTools(
                ToolProviderRequest.builder().invocationContext(dev.langchain4j.invocation.InvocationContext.builder().chatMemoryId("c").build()).userMessage(UserMessage.from("hi")).messages(List.of(UserMessage.from("hi"))).build());
        ToolExecutor activate = provided.toolExecutorByName(AgentSkills.ACTIVATE_TOOL);
        String result = activate.executeWithContext(ToolExecutionRequest.builder().id("1").name(AgentSkills.ACTIVATE_TOOL)
                .arguments("{\"" + AgentSkills.SKILL_NAME_PARAMETER + "\":\"refunds\"}").build(),
                dev.langchain4j.invocation.InvocationContext.builder().chatMemoryId("c").build()).resultText();
        assertThat(result).contains("Refund steps");
        assertThat(recorded).containsExactly("refunds");
    }

    // ------------------------------------------------------------------ 7c: {{x}} in a skill stays literal

    /** Regression: a loaded skill's {{x}} used to be run through the template engine with the prompt. */
    @Test
    void skillTextIsNeverTemplated() throws Exception {
        JsonNode state = json.readTree("{\"secret\":\"do-not-leak\",\"name\":\"Ada\"}");
        String body = "Write greetings like 'Hi {{name}}' and never print {{state.secret}}. {{#state.list}}x{{/state.list}}";
        Map<ToolSpecification, ToolExecutor> toolMap = tools();
        SkillsPort port = new SkillsPort() {
            @Override
            public List<ResolvedSkill> resolve(UUID environmentId, List<String> slugs) {
                return slugs.stream().map(s -> skill(s, body, List.of())).toList();
            }

            @Override
            public Set<String> loadedSkills(UUID conversationId) {
                return new LinkedHashSet<>(List.of("greetings"));
            }

            @Override
            public void markLoaded(UUID conversationId, String skillName) {
            }
        };
        AgentAssemblerImpl assembler = new AgentAssemblerImpl(null, null, null, null, null, null, null, null, null, null, null,
                com.platform.langchain4j.TestProviders.of(port), com.platform.langchain4j.TestProviders.empty(),
                com.platform.langchain4j.TestProviders.empty());
        Agent agent = new Agent(UUID.randomUUID(), UUID.randomUUID(), "desk", "agents/desk/agent.yaml", "Desk", null,
                "Hello {{state.name}}.", null, null, null, null, null, json.readTree("{\"skills\":[\"greetings\"]}"), null, null,
                SyncStatus.CLEAN, Instant.now(), Instant.now(), null);
        AssemblyRequest request = new AssemblyRequest(agent, null, null, List.of(), List.of(), Map.of(), null, null, List.of(),
                null, null, UUID.randomUUID(), Map.of(), Map.of(), null, null);

        AgentSkills skills = invokeBuildSkills(assembler, request, toolMap);
        String rendered = VariableResolver.render(agent.instructionsText(), null, state, null, null);
        String prompt = invokeWithSkills(rendered, skills);

        assertThat(prompt).startsWith("Hello Ada.");
        assertThat(prompt).contains("{{name}}").contains("{{state.secret}}").contains("{{#state.list}}x{{/state.list}}");
        assertThat(prompt).doesNotContain("do-not-leak");
    }

    /** A skill deleted from the library after the agent was saved: skipped, with a warning span attribute. */
    @Test
    void librarySkillMissingAtRuntimeIsSkippedAndRecordedOnTheSpan() throws Exception {
        SkillsPort port = new SkillsPort() {
            @Override
            public List<ResolvedSkill> resolve(UUID environmentId, List<String> slugs) {
                return slugs.stream().filter("greetings"::equals).map(s -> skill(s, "Be kind.", List.of())).toList();
            }

            @Override
            public Set<String> loadedSkills(UUID conversationId) {
                return Set.of();
            }

            @Override
            public void markLoaded(UUID conversationId, String skillName) {
            }
        };
        AgentAssemblerImpl assembler = new AgentAssemblerImpl(null, null, null, null, null, null, null, null, null, null, null,
                com.platform.langchain4j.TestProviders.of(port), com.platform.langchain4j.TestProviders.empty(),
                com.platform.langchain4j.TestProviders.empty());
        Agent agent = new Agent(UUID.randomUUID(), UUID.randomUUID(), "desk", "agents/desk/agent.yaml", "Desk", null,
                "Hi.", null, null, null, null, null, json.readTree("{\"skills\":[\"greetings\",\"removed-later\"]}"), null, null,
                SyncStatus.CLEAN, Instant.now(), Instant.now(), null);
        AssemblyRequest request = new AssemblyRequest(agent, null, null, List.of(), List.of(), Map.of(), null, null, List.of(),
                null, null, UUID.randomUUID(), Map.of(), Map.of(), null, null);

        io.opentelemetry.sdk.trace.SdkTracerProvider provider = io.opentelemetry.sdk.trace.SdkTracerProvider.builder().build();
        io.opentelemetry.api.trace.Span span = provider.get("test").spanBuilder("turn").startSpan();
        AgentSkills skills;
        try (io.opentelemetry.context.Scope ignored = span.makeCurrent()) {
            skills = invokeBuildSkills(assembler, request, tools());
        } finally {
            span.end();
            provider.close();
        }

        assertThat(skills.promptBlock()).contains("greetings").doesNotContain("removed-later");
        assertThat(((io.opentelemetry.sdk.trace.ReadableSpan) span).getAttribute(
                io.opentelemetry.api.common.AttributeKey.stringArrayKey(AgentAssemblerImpl.SKILLS_MISSING_ATTRIBUTE)))
                .containsExactly("removed-later");
    }

    private static AgentSkills invokeBuildSkills(AgentAssemblerImpl assembler, AssemblyRequest request,
                                                 Map<ToolSpecification, ToolExecutor> toolMap) throws Exception {
        var method = AgentAssemblerImpl.class.getDeclaredMethod("buildSkills", AssemblyRequest.class, AgentRuntimeOptions.class, Map.class);
        method.setAccessible(true);
        return (AgentSkills) method.invoke(assembler, request, AgentRuntimeOptions.lenient(request.agent().runtime()), toolMap);
    }

    private static String invokeWithSkills(String rendered, AgentSkills skills) throws Exception {
        var method = AgentAssemblerImpl.class.getDeclaredMethod("withSkills", String.class, AgentSkills.class);
        method.setAccessible(true);
        return (String) method.invoke(null, rendered, skills);
    }
}

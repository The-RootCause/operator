package com.platform.langchain4j.skills;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.AiServiceTool;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import dev.langchain4j.skills.ActivateSkillToolConfig;
import dev.langchain4j.skills.ReadResourceToolConfig;
import dev.langchain4j.skills.Skill;
import dev.langchain4j.skills.SkillResource;
import dev.langchain4j.skills.Skills;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * An agent's skills for one turn, on LangChain4j's skills tool mode ({@code langchain4j-skills}):
 * the model sees a catalog of skills (name + description) in its system prompt and loads one with
 * {@value #ACTIVATE_TOOL} (the skill's instructions come back as the tool result) and reads a
 * reference with {@value #READ_RESOURCE_TOOL}.
 *
 * <p>Two platform additions on top of the library:
 * <ul>
 *   <li><b>Loaded skills survive turns.</b> Chat memory keeps only user/assistant text, so an
 *       activation is recorded ({@link SkillsPort#markLoaded}) and a loaded skill's instructions are
 *       re-attached to later turns' system prompt ({@link #promptBlock()}).</li>
 *   <li><b>Scoped tools</b> ({@code runtime.skills.scopeTools}): a granted tool named in an unloaded
 *       skill's {@code allowed-tools} is offered only after that skill is activated (it becomes the
 *       skill's own tool); a loaded skill's tools stay available.</li>
 * </ul>
 *
 * <p>{@link #promptBlock()} is appended to the system prompt <b>after</b> template rendering, so a
 * skill's text is never run through the {@code {{...}}} engine: a literal {@code {{x}}} in a skill
 * (common in prompt-writing guidance) reaches the model verbatim instead of being resolved — or
 * blanked — as a variable.
 */
public final class AgentSkills {

    public static final String ACTIVATE_TOOL = "activate_skill";
    public static final String READ_RESOURCE_TOOL = "read_skill_resource";
    public static final String SKILL_NAME_PARAMETER = "skill_name";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ToolProvider toolProvider;
    private final String promptBlock;
    private final Set<String> scopedToolNames;

    private AgentSkills(ToolProvider toolProvider, String promptBlock, Set<String> scopedToolNames) {
        this.toolProvider = toolProvider;
        this.promptBlock = promptBlock;
        this.scopedToolNames = scopedToolNames;
    }

    /**
     * @param skills      the agent's resolved skills (library and inline), in configured order
     * @param scopeTools  move each unloaded skill's allowed tools out of {@code toolMap} into the skill
     * @param toolMap     the turn's static tools; tools are removed from it when scoped
     * @param loaded      names of skills this conversation already loaded
     * @param onActivated called with a skill's name after a successful activation
     * @return null when {@code skills} is empty
     */
    public static AgentSkills build(List<SkillsPort.ResolvedSkill> skills, boolean scopeTools,
                                    Map<ToolSpecification, ToolExecutor> toolMap, Set<String> loaded,
                                    Consumer<String> onActivated) {
        if (skills == null || skills.isEmpty()) {
            return null;
        }
        Set<String> loadedNames = loaded == null ? Set.of() : loaded;
        Set<String> keepStatic = new HashSet<>();
        Set<String> scoped = new HashSet<>();
        if (scopeTools) {
            for (SkillsPort.ResolvedSkill skill : skills) {
                (loadedNames.contains(skill.name()) ? keepStatic : scoped).addAll(skill.allowedTools());
            }
            scoped.removeAll(keepStatic);
        }
        Map<String, Map.Entry<ToolSpecification, ToolExecutor>> movable = new LinkedHashMap<>();
        if (!scoped.isEmpty()) {
            toolMap.entrySet().removeIf(entry -> {
                if (scoped.contains(entry.getKey().name())) {
                    movable.put(entry.getKey().name(), Map.entry(entry.getKey(), entry.getValue()));
                    return true;
                }
                return false;
            });
        }

        List<Skill> libraryForm = new ArrayList<>();
        for (SkillsPort.ResolvedSkill skill : skills) {
            List<SkillResource> resources = new ArrayList<>();
            skill.references().forEach((name, content) -> resources.add(
                    SkillResource.builder().relativePath("references/" + name).content(content).build()));
            var builder = Skill.builder()
                    .name(skill.name())
                    .description(skill.description())
                    .content(skill.content())
                    .resources(resources);
            Map<ToolSpecification, ToolExecutor> own = new LinkedHashMap<>();
            if (!loadedNames.contains(skill.name())) {
                skill.allowedTools().forEach(tool -> {
                    Map.Entry<ToolSpecification, ToolExecutor> entry = movable.get(tool);
                    if (entry != null) {
                        own.put(entry.getKey(), entry.getValue());
                    }
                });
            }
            if (!own.isEmpty()) {
                builder.tools(own);
            }
            libraryForm.add(builder.build());
        }
        Skills library = Skills.builder()
                .skills(libraryForm)
                .activateSkillToolConfig(ActivateSkillToolConfig.builder()
                        .name(ACTIVATE_TOOL).parameterName(SKILL_NAME_PARAMETER).build())
                .readResourceToolConfig(ReadResourceToolConfig.builder().name(READ_RESOURCE_TOOL).build())
                .build();

        StringBuilder prompt = new StringBuilder();
        prompt.append("## Skills\n")
                .append("Load a skill with ").append(ACTIVATE_TOOL)
                .append(" before you follow it; read its references with ").append(READ_RESOURCE_TOOL).append(".\n")
                .append(library.formatAvailableSkills());
        for (SkillsPort.ResolvedSkill skill : skills) {
            if (loadedNames.contains(skill.name())) {
                prompt.append("\n\n## Loaded skill: ").append(skill.name()).append('\n').append(skill.content());
            }
        }
        return new AgentSkills(recording(library.toolProvider(), onActivated), prompt.toString(), Set.copyOf(movable.keySet()));
    }

    public ToolProvider toolProvider() {
        return toolProvider;
    }

    /** The catalog plus already-loaded skills' instructions — appended after the rendered system prompt. */
    public String promptBlock() {
        return promptBlock;
    }

    /** Tools moved out of the static tool list into a skill (offered once that skill is activated). */
    public Set<String> scopedToolNames() {
        return scopedToolNames;
    }

    /** The library's provider, with the activation tool reporting each successful activation. */
    private static ToolProvider recording(ToolProvider delegate, Consumer<String> onActivated) {
        return new ToolProvider() {
            @Override
            public ToolProviderResult provideTools(ToolProviderRequest request) {
                ToolProviderResult result = delegate.provideTools(request);
                if (onActivated == null) {
                    return result;
                }
                ToolProviderResult.Builder out = ToolProviderResult.builder();
                for (AiServiceTool tool : result.aiServiceTools()) {
                    out.add(ACTIVATE_TOOL.equals(tool.name())
                            ? tool.toBuilder().toolExecutor(recordingExecutor(tool.toolExecutor(), onActivated)).build()
                            : tool);
                }
                return out.immediateReturnToolNames(result.immediateReturnToolNames()).build();
            }

            @Override
            public boolean isDynamic() {
                return delegate.isDynamic();
            }
        };
    }

    private static ToolExecutor recordingExecutor(ToolExecutor delegate, Consumer<String> onActivated) {
        return new ToolExecutor() {
            @Override
            public String execute(ToolExecutionRequest request, Object memoryId) {
                String result = delegate.execute(request, memoryId);
                record(request, onActivated);
                return result;
            }

            @Override
            public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext context) {
                ToolExecutionResult result = delegate.executeWithContext(request, context);
                if (result != null && !result.isError()) {
                    record(request, onActivated);
                }
                return result;
            }
        };
    }

    static void record(ToolExecutionRequest request, Consumer<String> onActivated) {
        try {
            JsonNode args = JSON.readTree(request.arguments() == null ? "{}" : request.arguments());
            JsonNode name = args.get(SKILL_NAME_PARAMETER);
            if (name != null && name.isTextual() && !name.asText().isBlank()) {
                onActivated.accept(name.asText());
            }
        } catch (Exception e) {
            // Recording is best effort: an unrecorded activation only means the next turn re-offers the catalog.
        }
    }
}

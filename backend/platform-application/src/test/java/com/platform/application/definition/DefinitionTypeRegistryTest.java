package com.platform.application.definition;

import com.platform.sync.definition.DefinitionKind;
import com.platform.sync.definition.DefinitionKinds;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Audit #10 coverage: every definition kind has a persistence type, every type implements every
 * hook itself (no silent interface default), and the registry/kind lookups agree.
 */
class DefinitionTypeRegistryTest {

    private final DefinitionTypeRegistry registry = DefinitionTypesFixture.registry(
            DefinitionTypesFixture.repos(null, null, null, null, null, null, null, null, null, null, null, null));

    @Test
    void everyKindHasATypeInKindOrder() {
        assertThat(registry.all()).extracting(DefinitionType::kind).containsExactlyElementsOf(DefinitionKinds.all());
        assertThat(registry.all().get(registry.all().size() - 1).key()).isEqualTo("project");
    }

    @Test
    void everyTypeImplementsEveryHook() {
        Set<String> optionalHooks = Set.of("afterGitlessMerge", "key", "snapshotType");
        List<Method> hooks = Arrays.stream(DefinitionType.class.getMethods())
                .filter(m -> !Modifier.isStatic(m.getModifiers()))
                .filter(m -> !optionalHooks.contains(m.getName()))
                .toList();
        for (DefinitionType type : registry.all()) {
            Set<String> declared = Arrays.stream(type.getClass().getDeclaredMethods())
                    .filter(m -> !m.isSynthetic() && !m.isBridge())
                    .map(Method::getName).collect(Collectors.toSet());
            Arrays.stream(type.getClass().getSuperclass().getDeclaredMethods()).map(Method::getName).forEach(declared::add);
            for (Method hook : hooks) {
                assertThat(declared).as(type.key() + " implements " + hook.getName()).contains(hook.getName());
            }
        }
    }

    @Test
    void pathPatternsArePortableToJavaScript() {
        // GET /definition-types hands these to the browser (new RegExp(...)): no \Q…\E quoting.
        for (DefinitionKind kind : DefinitionKinds.all()) {
            assertThat(kind.pathPattern()).doesNotContain("\\Q").doesNotContain("\\E");
            assertThat(kind.matches(kind.filePath("sample"))).isTrue();
            assertThat(kind.matches("x" + kind.filePath("sample"))).isFalse();
        }
        assertThat(DefinitionKinds.all().stream().filter(k -> k.key().equals("knowledgeBase")).findFirst().orElseThrow()
                .pathPattern()).isEqualTo("^knowledge/[^/]+/kb\\.yaml$");
    }

    @Test
    void lookupsAgreeWithTheKinds() {
        for (DefinitionKind kind : DefinitionKinds.all()) {
            String path = kind.filePath("sample");
            assertThat(kind.matches(path)).as(path).isTrue();
            assertThat(kind.primaryPath(path)).isEqualTo(path);
            assertThat(kind.slugOf(path)).isEqualTo(kind.singleton() ? kind.key() : "sample");
            assertThat(registry.forPath(path)).map(DefinitionType::kind).contains(kind);
            assertThat(registry.forKey(kind.key())).map(DefinitionType::kind).contains(kind);
            assertThat(registry.forSnapshotType(kind.snapshotType()).kind()).isEqualTo(kind);
            assertThat(DefinitionKinds.forSnapshotType(kind.snapshotType())).contains(kind);
        }
        assertThat(registry.forPath("playbooks/old/playbook.yaml")).isEmpty();
        assertThat(registry.forPath("README.md")).isEmpty();
        assertThat(registry.views()).extracting(DefinitionTypeView::key)
                .containsExactlyElementsOf(DefinitionKinds.all().stream().map(DefinitionKind::key).toList());
    }

    @Test
    void secretLintFlagsLiteralSecretsOnly() {
        var raw = new java.util.LinkedHashMap<String, Object>();
        raw.put("implementation", java.util.Map.of("headers", java.util.Map.of(
                "Authorization", "{{secrets.API_TOKEN}}", "X-Api-Key", "abcd1234efgh5678")));
        List<String> warnings = DefinitionKinds.TOOL.secretLint(raw);
        assertThat(warnings).hasSize(1).first().asString().contains("X-Api-Key");
    }
}

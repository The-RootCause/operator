package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.sync.definition.DefinitionKinds;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ahead/behind/diverged of a gitless merge preview, with git's meaning counted in definitions:
 * {@code aheadBy} = definitions the source changed since the merge base, {@code behindBy} =
 * definitions the target changed since it, {@code diverged} = both non-zero. It used to be counted
 * from the reverse diff's non-conflict entries, so a target change to the same definition as the
 * source (a conflict, or one the source already holds) was reported as {@code behindBy: 0}.
 */
class GitlessDivergenceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String A = "agents/a/agent.yaml";
    private static final String B = "agents/b/agent.yaml";

    private static JsonNode agent(String instructions, String description) {
        return JSON.createObjectNode().put("name", "Agent").put("instructions", instructions).put("description", description);
    }

    private static Map<String, JsonNode> docs(Object... pathsAndDocs) {
        Map<String, JsonNode> out = new HashMap<>();
        for (int i = 0; i < pathsAndDocs.length; i += 2) {
            out.put((String) pathsAndDocs[i], (JsonNode) pathsAndDocs[i + 1]);
        }
        return out;
    }

    private static GitlessDiffService.Divergence divergence(Map<String, JsonNode> base, Map<String, JsonNode> source,
                                                           Map<String, JsonNode> target) {
        return GitlessDiffService.divergence(base, source, target);
    }

    @Test
    void sourceChangedOneAgentTargetAnotherIsDiverged() {
        Map<String, JsonNode> base = docs(A, agent("a0", "d"), B, agent("b0", "d"));
        Map<String, JsonNode> source = docs(A, agent("a1", "d"), B, agent("b0", "d"));
        Map<String, JsonNode> target = docs(A, agent("a0", "d"), B, agent("b1", "d"));

        GitlessDiffService.Divergence d = divergence(base, source, target);

        assertThat(d.aheadBy()).isEqualTo(1);
        assertThat(d.behindBy()).isEqualTo(1);
        assertThat(d.diverged()).isTrue();
    }

    @Test
    void bothChangedTheSameFieldCountsOnBothSides() {
        Map<String, JsonNode> base = docs(A, agent("a0", "d"));
        Map<String, JsonNode> source = docs(A, agent("source wording", "d"));
        Map<String, JsonNode> target = docs(A, agent("target wording", "d"));

        // The reverse diff (what behindBy used to count) only has a CONFLICT for it.
        assertThat(GitlessDiffService.entry(DefinitionKinds.forPath(A).orElseThrow(), "a",
                base.get(A), target.get(A), source.get(A), null, null).action()).isEqualTo(GitlessDiffAction.CONFLICT);

        GitlessDiffService.Divergence d = divergence(base, source, target);

        assertThat(d.aheadBy()).isEqualTo(1);
        assertThat(d.behindBy()).isEqualTo(1);
        assertThat(d.diverged()).isTrue();
    }

    @Test
    void bothChangedDifferentFieldsOfTheSameAgentOrIdenticallyCountOnBothSides() {
        Map<String, JsonNode> base = docs(A, agent("a0", "d0"), B, agent("b0", "d"));
        Map<String, JsonNode> source = docs(A, agent("a1", "d0"), B, agent("same", "d"));
        Map<String, JsonNode> target = docs(A, agent("a0", "d1"), B, agent("same", "d"));

        GitlessDiffService.Divergence d = divergence(base, source, target);

        assertThat(d.aheadBy()).isEqualTo(2);
        assertThat(d.behindBy()).isEqualTo(2);
        assertThat(d.diverged()).isTrue();
    }

    @Test
    void onlyOneSideChangedIsNotDiverged() {
        Map<String, JsonNode> base = docs(A, agent("a0", "d"), B, agent("b0", "d"));
        Map<String, JsonNode> unchanged = docs(A, agent("a0", "d"), B, agent("b0", "d"));
        // Source: modified A, deleted B, added C.
        Map<String, JsonNode> source = docs(A, agent("a1", "d"), "tools/c/tool.yaml", JSON.createObjectNode().put("description", "c"));

        GitlessDiffService.Divergence ahead = divergence(base, source, unchanged);
        assertThat(ahead.aheadBy()).isEqualTo(3);
        assertThat(ahead.behindBy()).isZero();
        assertThat(ahead.diverged()).isFalse();

        GitlessDiffService.Divergence behind = divergence(base, unchanged, source);
        assertThat(behind.aheadBy()).isZero();
        assertThat(behind.behindBy()).isEqualTo(3);
        assertThat(behind.diverged()).isFalse();

        assertThat(divergence(base, unchanged, unchanged)).isEqualTo(new GitlessDiffService.Divergence(0, 0));
    }

    @Test
    void withoutBaseIdenticalCreationsHaveConvergedAndDifferentOnesCountOnBothSides() {
        Map<String, JsonNode> none = Map.of();
        assertThat(divergence(none, docs(A, agent("x", "d")), docs(A, agent("x", "d"))))
                .isEqualTo(new GitlessDiffService.Divergence(0, 0));
        assertThat(divergence(none, docs(A, agent("x", "d")), docs(A, agent("y", "d"))))
                .isEqualTo(new GitlessDiffService.Divergence(1, 1));
    }
}

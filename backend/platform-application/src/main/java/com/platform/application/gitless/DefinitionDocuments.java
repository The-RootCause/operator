package com.platform.application.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.sync.ConfigFileParser;
import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKind;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.definition.SkillDefinitionKind;
import com.platform.sync.serialize.YamlEntitySerializer;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The one document model of git and gitless definitions (audit #11): a definition's files ⇄ its
 * <b>canonical document</b>, the {@code DefinitionKind#toCanonicalMap} of its parsed files as a JSON
 * tree. Diff, field-level 3-way merge, merge bases and the merge preview all work on canonical
 * documents; applying a merged document renders it back to files with the same serializer a UI
 * edit uses.
 *
 * <p>Two normalizations make documents comparable across environments:
 * <ul>
 *   <li>the stable {@code id} is identity metadata, not content (every environment's index row has
 *       its own id and a UI save writes it): it is left out of the document and re-attached when
 *       rendering ({@link #idOf});</li>
 *   <li>a knowledge base's {@code sources} list becomes an object keyed {@code <type>:<uri|name>}
 *       so the merge treats each source as an entry, and goes back to the sorted list on render.</li>
 * </ul>
 */
@Component
public class DefinitionDocuments {

    private static final String SOURCES = "sources";

    private final ConfigFileParser parser;
    private final YamlEntitySerializer serializer;
    private final ObjectMapper objectMapper;

    public DefinitionDocuments(ConfigFileParser parser, YamlEntitySerializer serializer, ObjectMapper objectMapper) {
        this.parser = parser;
        this.serializer = serializer;
        this.objectMapper = objectMapper;
    }

    /** One parsed definition of an environment's files: its primary path, id and canonical document. */
    public record Definition(DefinitionKind kind, String path, String id, ObjectNode document) {
        public String slug() {
            return kind.slugOf(path);
        }
    }

    /**
     * Every definition in a set of files (path → content), keyed by primary path, in registry order
     * then path. A file that does not parse is skipped (it cannot be merged as a document).
     */
    public Map<String, Definition> definitions(Map<String, String> files) {
        Map<String, Definition> out = new TreeMap<>(Comparator
                .comparingInt((String p) -> DefinitionKinds.all().indexOf(DefinitionKinds.forPath(p).orElseThrow()))
                .thenComparing(Comparator.naturalOrder()));
        for (String path : files.keySet()) {
            if (!DefinitionKinds.isPrimaryPath(path)) {
                continue;
            }
            try {
                out.put(path, definition(path, files));
            } catch (RuntimeException e) {
                // A malformed file is not a document; the sync reports it the same way.
            }
        }
        return out;
    }

    public Definition definition(String primaryPath, Map<String, String> files) {
        DefinitionKind kind = DefinitionKinds.forPath(primaryPath).orElseThrow();
        ParsedEntity parsed = parser.parse(primaryPath, files.get(primaryPath), companions(kind, primaryPath, files));
        ObjectNode document = objectMapper.valueToTree(kind.toCanonicalMap(parsed));
        String id = idOf(kind, document);
        stripId(kind, document);
        if (DefinitionKinds.KNOWLEDGE_BASE.equals(kind)) {
            sourcesToEntries(document);
        }
        return new Definition(kind, primaryPath, kind.singleton() ? null : id, document);
    }

    /** Every file of a definition (primary and companions) present in {@code files}. */
    public static List<String> filesOf(String primaryPath, Map<String, String> files) {
        DefinitionKind kind = DefinitionKinds.forPath(primaryPath).orElseThrow();
        return files.keySet().stream().filter(p -> kind.matches(p) && kind.primaryPath(p).equals(primaryPath)).toList();
    }

    public static Map<String, String> companions(DefinitionKind kind, String primaryPath, Map<String, String> files) {
        if (kind.yaml()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        files.forEach((path, content) -> {
            if (!path.equals(primaryPath) && kind.matches(path) && kind.primaryPath(path).equals(primaryPath)) {
                out.put(path, content);
            }
        });
        return out;
    }

    /**
     * Renders a canonical document back to the definition's files (path → content), with
     * {@code id} re-attached (ignored for an environment-level file).
     */
    @SuppressWarnings("unchecked")
    public Map<String, String> render(String primaryPath, JsonNode document, String id) {
        DefinitionKind kind = DefinitionKinds.forPath(primaryPath).orElseThrow();
        ObjectNode copy = document.deepCopy();
        if (DefinitionKinds.KNOWLEDGE_BASE.equals(kind)) {
            entriesToSources(copy);
        }
        if (id != null && !kind.singleton()) {
            if (kind instanceof SkillDefinitionKind) {
                JsonNode fm = copy.get(SkillDefinitionKind.FRONTMATTER);
                ObjectNode frontmatter = fm instanceof ObjectNode o ? o : copy.putObject(SkillDefinitionKind.FRONTMATTER);
                frontmatter.put("id", id);
            } else {
                copy.put("id", id);
            }
        }
        Map<String, Object> raw = objectMapper.convertValue(copy, Map.class);
        ParsedEntity parsed = kind.parse(primaryPath, raw, null);
        return serializer.toFiles(parsed);
    }

    private static String idOf(DefinitionKind kind, ObjectNode document) {
        JsonNode id = kind instanceof SkillDefinitionKind
                ? document.path(SkillDefinitionKind.FRONTMATTER).path("id")
                : document.path("id");
        return id.isMissingNode() || id.isNull() ? null : id.asText();
    }

    private static void stripId(DefinitionKind kind, ObjectNode document) {
        if (kind instanceof SkillDefinitionKind) {
            if (document.get(SkillDefinitionKind.FRONTMATTER) instanceof ObjectNode fm) {
                fm.remove("id");
            }
        } else {
            document.remove("id");
        }
    }

    private static void sourcesToEntries(ObjectNode document) {
        if (!(document.get(SOURCES) instanceof ArrayNode list) || list.isEmpty()) {
            return;
        }
        for (JsonNode item : list) {
            if (!item.isObject()) {
                return; // legacy string form: left as an opaque value
            }
        }
        ObjectNode entries = document.objectNode();
        for (JsonNode item : list) {
            String ref = item.has("uri") ? item.path("uri").asText() : item.path("name").asText();
            entries.set(item.path("type").asText() + ":" + ref, item);
        }
        document.set(SOURCES, entries);
    }

    private static void entriesToSources(ObjectNode document) {
        if (!(document.get(SOURCES) instanceof ObjectNode entries) || entries.isEmpty()) {
            return; // `sources: {}` is the declared-empty form, kept as is
        }
        ArrayNode list = document.arrayNode();
        new TreeMap<String, JsonNode>() {{
            for (Iterator<Map.Entry<String, JsonNode>> it = entries.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                put(e.getKey(), e.getValue());
            }
        }}.values().forEach(list::add);
        document.set(SOURCES, list);
    }
}

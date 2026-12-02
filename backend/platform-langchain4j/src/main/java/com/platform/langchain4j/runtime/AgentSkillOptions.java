package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code runtime.skills} (docs/skills.md): the skills an agent can load on demand.
 *
 * <pre>
 * runtime:
 *   skills: [refund-policy, {name: tone-guide, description: ..., content: ...}]
 *   # or, to offer a skill's allowed tools only once the skill is loaded:
 *   skills: {items: [refund-policy], scopeTools: true}
 * </pre>
 * An item is a library skill slug (resolved in the agent's environment, {@code skills/<slug>/SKILL.md})
 * or an inline skill. Canonical form: the plain list when {@code scopeTools} is off.
 */
public record AgentSkillOptions(List<Item> items, boolean scopeTools) {

    public static final int MAX_ITEMS = 20;
    public static final int MAX_DESCRIPTION = 1024;
    public static final int MAX_CONTENT = 50_000;
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{0,119}$");
    private static final Pattern NAME = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");

    public sealed interface Item permits LibraryRef, Inline {
        /** The skill's name as the model sees it (library: the slug). */
        String name();
    }

    /** A skill from the environment's library ({@code skills/<slug>/}). */
    public record LibraryRef(String slug) implements Item {
        @Override
        public String name() {
            return slug;
        }
    }

    /** A skill defined in the agent itself. */
    public record Inline(String name, String description, String content) implements Item {
    }

    public AgentSkillOptions {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public List<String> librarySlugs() {
        return items.stream().filter(i -> i instanceof LibraryRef).map(Item::name).toList();
    }

    public List<Inline> inline() {
        return items.stream().filter(i -> i instanceof Inline).map(i -> (Inline) i).toList();
    }

    static AgentSkillOptions parse(JsonNode node, String path) {
        JsonNode list = node;
        boolean scopeTools = false;
        if (node.isObject()) {
            String objectPath = path;
            node.fieldNames().forEachRemaining(name -> {
                if (!name.equals("items") && !name.equals("scopeTools")) {
                    throw new RuntimeOptionsException(objectPath + "." + name, "unknown skills option '" + name + "' (known: items, scopeTools)");
                }
            });
            JsonNode scope = node.get("scopeTools");
            if (scope != null && !scope.isNull()) {
                if (!scope.isBoolean()) {
                    throw new RuntimeOptionsException(path + ".scopeTools", "scopeTools must be true or false");
                }
                scopeTools = scope.booleanValue();
            }
            list = node.get("items");
            path = path + ".items";
            if (list == null || list.isNull()) {
                list = JsonNodeFactory.instance.arrayNode();
            }
        }
        if (!list.isArray()) {
            throw new RuntimeOptionsException(path, "skills must be a list (or {items, scopeTools})");
        }
        if (list.size() > MAX_ITEMS) {
            throw new RuntimeOptionsException(path, "at most " + MAX_ITEMS + " skills per agent");
        }
        List<Item> items = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            JsonNode item = list.get(i);
            String itemPath = path + "[" + i + "]";
            Item parsed = parseItem(item, itemPath);
            if (!names.add(parsed.name())) {
                throw new RuntimeOptionsException(itemPath, "skill '" + parsed.name() + "' is listed twice");
            }
            items.add(parsed);
        }
        return new AgentSkillOptions(items, scopeTools);
    }

    private static Item parseItem(JsonNode item, String path) {
        if (item.isTextual()) {
            String slug = item.asText().trim();
            if (!SLUG.matcher(slug).matches()) {
                throw new RuntimeOptionsException(path, "'" + slug + "' is not a skill slug (lower-case letters, digits, hyphens)");
            }
            return new LibraryRef(slug);
        }
        if (!item.isObject()) {
            throw new RuntimeOptionsException(path, "a skill is a library slug or {name, description, content}");
        }
        if (item.has("ref") && item.size() == 1 && item.get("ref").isTextual()) {
            return parseItem(item.get("ref"), path);
        }
        item.fieldNames().forEachRemaining(name -> {
            if (!name.equals("name") && !name.equals("description") && !name.equals("content")) {
                throw new RuntimeOptionsException(path + "." + name, "unknown inline skill field '" + name + "' (known: name, description, content)");
            }
        });
        String name = text(item, "name");
        if (name == null || !NAME.matcher(name).matches()) {
            throw new RuntimeOptionsException(path + ".name", "name is required: lower-case letters, digits, hyphens, at most 64");
        }
        String description = text(item, "description");
        if (description == null || description.isBlank()) {
            throw new RuntimeOptionsException(path + ".description", "description is required (it tells the model when to load the skill)");
        }
        if (description.length() > MAX_DESCRIPTION) {
            throw new RuntimeOptionsException(path + ".description", "description is longer than " + MAX_DESCRIPTION + " characters");
        }
        String content = text(item, "content");
        if (content == null || content.isBlank()) {
            throw new RuntimeOptionsException(path + ".content", "content is required");
        }
        if (content.length() > MAX_CONTENT) {
            throw new RuntimeOptionsException(path + ".content", "content is longer than " + MAX_CONTENT + " characters");
        }
        return new Inline(name, description, content);
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    /** Canonical JSON: the plain list, or {@code {items, scopeTools: true}}; null when empty. */
    JsonNode toJson() {
        if (items.isEmpty() && !scopeTools) {
            return null;
        }
        ArrayNode list = JsonNodeFactory.instance.arrayNode();
        for (Item item : items) {
            if (item instanceof LibraryRef ref) {
                list.add(ref.slug());
            } else if (item instanceof Inline inline) {
                ObjectNode o = JsonNodeFactory.instance.objectNode();
                o.put("content", inline.content());
                o.put("description", inline.description());
                o.put("name", inline.name());
                list.add(o);
            }
        }
        if (!scopeTools) {
            return list;
        }
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        out.set("items", list);
        out.put("scopeTools", true);
        return out;
    }
}

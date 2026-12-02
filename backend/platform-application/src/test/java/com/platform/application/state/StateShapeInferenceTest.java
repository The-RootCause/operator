package com.platform.application.state;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Type, union, shape-merge and redaction rules of {@link StateShapeInference}. */
class StateShapeInferenceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(String raw) throws Exception {
        return mapper.readTree(raw);
    }

    @Test
    void primitivesGetTheirJsonSchemaType() throws Exception {
        assertEquals("string", StateShapeInference.typeOf(json("\"a\"")));
        assertEquals("integer", StateShapeInference.typeOf(json("3")));
        assertEquals("number", StateShapeInference.typeOf(json("3.5")));
        assertEquals("boolean", StateShapeInference.typeOf(json("true")));
        assertEquals("object", StateShapeInference.typeOf(json("{}")));
        assertEquals("array", StateShapeInference.typeOf(json("[]")));
        assertEquals("null", StateShapeInference.typeOf(json("null")));
        assertEquals("null", StateShapeInference.typeOf(null));
    }

    @Test
    void unionsAreCanonicalAndIntegerFoldsIntoNumber() {
        assertEquals("string|null", StateShapeInference.union(List.of("null", "string", "string")));
        assertEquals("number", StateShapeInference.union(List.of("integer", "number")));
        assertEquals("integer|boolean", StateShapeInference.union(List.of("boolean", "integer")));
        assertTrue(StateShapeInference.isInconsistent("string|null"));
        assertFalse(StateShapeInference.isInconsistent("integer"));
    }

    @Test
    void declarationTypeIgnoresNullAndIsNullWhenAmbiguous() {
        assertEquals("STRING", StateShapeInference.declarationType("string|null"));
        assertEquals("NUMBER", StateShapeInference.declarationType("integer"));
        assertEquals("ARRAY", StateShapeInference.declarationType("array"));
        assertNull(StateShapeInference.declarationType("integer|string"));
        assertNull(StateShapeInference.declarationType("null"));
    }

    @Test
    void declaredMismatchDetection() {
        assertTrue(StateShapeInference.matchesDeclared("NUMBER", "integer|null"));
        assertTrue(StateShapeInference.matchesDeclared("STRING", "string"));
        assertFalse(StateShapeInference.matchesDeclared("STRING", "integer"));
        assertFalse(StateShapeInference.matchesDeclared("OBJECT", "object|string"));
    }

    @Test
    void nestedObjectsMergeWithPerFieldPresenceCounts() throws Exception {
        ObjectNode merged = null;
        merged = StateShapeInference.mergeShape(merged, StateShapeInference.shapeOf(json("{\"name\":\"A\",\"age\":3}")));
        merged = StateShapeInference.mergeShape(merged, StateShapeInference.shapeOf(json("{\"name\":\"B\",\"addr\":{\"city\":\"X\"}}")));
        merged = StateShapeInference.mergeShape(merged, StateShapeInference.shapeOf(json("{\"name\":null,\"age\":4.5}")));

        assertEquals("object", merged.path("type").asText());
        assertEquals(3, merged.path("seen").asLong());
        JsonNode props = merged.path("properties");
        assertEquals(3, props.path("name").path("seen").asLong());     // always present
        assertEquals("string|null", props.path("name").path("type").asText());
        assertEquals(2, props.path("age").path("seen").asLong());      // optional (2/3)
        assertEquals("number", props.path("age").path("type").asText());
        assertEquals(1, props.path("addr").path("seen").asLong());
        assertEquals("string", props.path("addr").path("properties").path("city").path("type").asText());
    }

    @Test
    void arraysRecordTheirItemShape() throws Exception {
        ObjectNode shape = StateShapeInference.shapeOf(json("[{\"sku\":\"a\",\"qty\":1},{\"sku\":\"b\"}]"));
        assertEquals("array", shape.path("type").asText());
        JsonNode items = shape.path("items");
        assertEquals("object", items.path("type").asText());
        assertEquals(2, items.path("seen").asLong());
        assertEquals(2, items.path("properties").path("sku").path("seen").asLong());
        assertEquals(1, items.path("properties").path("qty").path("seen").asLong());
    }

    @Test
    void shapeWorkIsBounded() throws Exception {
        ObjectNode wide = mapper.createObjectNode();
        for (int i = 0; i < StateShapeInference.MAX_PROPERTIES + 10; i++) {
            wide.put("f" + i, i);
        }
        ObjectNode shape = StateShapeInference.shapeOf(wide);
        assertEquals(StateShapeInference.MAX_PROPERTIES, shape.path("properties").size());
        assertTrue(shape.path("truncated").asBoolean());

        ObjectNode longArray = StateShapeInference.shapeOf(json("[1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25]"));
        assertEquals(StateShapeInference.MAX_ARRAY_ITEMS, longArray.path("items").path("seen").asLong());
    }

    @Test
    void secretLookingKeysKeepNoExamplesAndNestedOnesAreRedacted() throws Exception {
        for (String key : List.of("api_token", "apiKey", "client_secret", "password", "authHeader", "user_email")) {
            assertTrue(StateShapeInference.looksSecret(key), key);
            assertNull(StateShapeInference.exampleOf(key, json("\"x\"")), key);
        }
        assertFalse(StateShapeInference.looksSecret("customer_name"));
        JsonNode example = StateShapeInference.exampleOf("profile", json("{\"name\":\"Ada\",\"email\":\"a@b.c\"}"));
        assertEquals("Ada", example.path("name").asText());
        assertEquals(StateShapeInference.REDACTED, example.path("email").asText());
    }

    @Test
    void longExamplesAreTruncated() throws Exception {
        JsonNode longString = StateShapeInference.exampleOf("note", mapper.getNodeFactory().textNode("x".repeat(500)));
        assertEquals(StateShapeInference.MAX_STRING_CHARS + 1, longString.asText().length());
        ObjectNode big = mapper.createObjectNode();
        for (int i = 0; i < 40; i++) {
            big.put("field_" + i, "value_" + i);
        }
        JsonNode bigExample = StateShapeInference.exampleOf("blob", big);
        assertTrue(bigExample.isTextual());
        assertTrue(bigExample.asText().endsWith("…"));
        assertNull(StateShapeInference.exampleOf("anything", json("null")));
    }
}

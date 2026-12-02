package com.platform.langchain4j.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The custom-endpoint re-ranker accepts the platform, Cohere/Jina and TEI response shapes. */
class RerankResponseParserTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode json(String s) throws Exception {
        return MAPPER.readTree(s);
    }

    @Test
    void platformScoresShape() throws Exception {
        assertEquals(List.of(0.12, 0.94), RerankResponseParser.parse(json("{\"scores\": [0.12, 0.94]}"), 2));
        assertThrows(IllegalStateException.class, () -> RerankResponseParser.parse(json("{\"scores\": [0.1]}"), 2));
    }

    @Test
    void cohereShapeIsMappedBackToInputOrder() throws Exception {
        String body = """
                {"id": "x", "results": [{"index": 2, "relevance_score": 0.9}, {"index": 0, "relevance_score": 0.4},
                 {"index": 1, "relevance_score": 0.1}], "meta": {"api_version": {"version": "2"}}}""";
        assertEquals(List.of(0.4, 0.1, 0.9), RerankResponseParser.parse(json(body), 3));
    }

    @Test
    void jinaShapeWithDocumentsAndTopN() throws Exception {
        String body = """
                {"model": "jina-reranker-v2", "results": [{"index": 1, "document": {"text": "b"}, "relevance_score": 0.8}],
                 "usage": {"total_tokens": 10}}""";
        // Document 0 wasn't returned (top_n = 1): it sorts last (lowest seen - 1).
        List<Double> scores = RerankResponseParser.parse(json(body), 2);
        assertEquals(-0.2, scores.get(0), 1e-9);
        assertEquals(0.8, scores.get(1), 1e-9);
    }

    @Test
    void teiTopLevelArray() throws Exception {
        assertEquals(List.of(-3.2, 7.5), RerankResponseParser.parse(json("[{\"index\": 1, \"score\": 7.5}, {\"index\": 0, \"score\": -3.2}]"), 2));
    }

    @Test
    void rejectsUnknownShapesAndBadIndexes() throws Exception {
        assertThrows(IllegalStateException.class, () -> RerankResponseParser.parse(json("{\"ranking\": [1]}"), 2));
        assertThrows(IllegalStateException.class, () -> RerankResponseParser.parse(json("[{\"index\": 5, \"score\": 1}]"), 2));
        assertThrows(IllegalStateException.class, () -> RerankResponseParser.parse(json("[{\"index\": 0}]"), 2));
    }
}

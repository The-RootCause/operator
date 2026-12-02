package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** The docs/functions.md example, adapted (modelConfig is a UUID string). */
final class FunctionDefinitionFixtures {

    static final String MODEL = "6f1c2a4e-1111-4c2b-9d3e-000000000001";

    static final String SPEC_EXAMPLE = """
            {
              "id": "b7d9a2c1-0000-4000-8000-000000000123",
              "slug": "classify-outcome",
              "name": "Classify outcome",
              "description": "Tags every finished transcript as resolved or not.",
              "params": {
                "language": { "type": "string", "default": "en", "description": "Output language" },
                "minScore": { "type": "number", "required": false }
              },
              "triggers": [
                { "on": "transcript.ended", "when": "$count(transcript.messages) > 2" }
              ],
              "startStepId": "classify",
              "steps": [
                { "id": "classify", "type": "llm", "modelConfig": "%s",
                  "system": "You are a QA analyst.",
                  "prompt": "Language: {{ params.language }}\\nTranscript:\\n{{ transcript.text }}\\nCustomer tier: {{ state.tier }}\\n",
                  "temperature": 0, "maxTokens": 800,
                  "output": { "schema": { "type": "object", "required": ["resolved", "reason"],
                      "properties": { "resolved": { "type": "boolean" }, "reason": { "type": "string" } } },
                    "retries": 1 },
                  "next": "route" },
                { "id": "route", "type": "switch",
                  "cases": [ { "when": "steps.classify.resolved = false and state.tier = 'gold'", "next": "escalate" } ],
                  "default": "done" },
                { "id": "escalate", "type": "set_state",
                  "values": { "needs_followup": true, "followup_reason": "{{ steps.classify.reason }}" },
                  "next": "notify" },
                { "id": "notify", "type": "webhook", "url": "https://example.com/hooks/followup",
                  "headers": { "Authorization": "{{ secrets.FOLLOWUP_TOKEN }}" },
                  "body": { "transcriptId": "{{ transcript.id }}", "reason": "{{ steps.classify.reason }}" },
                  "next": "done" },
                { "id": "shape", "type": "transform",
                  "expression": "{ 'resolved': steps.classify.resolved, 'turns': $count(transcript.messages) }",
                  "next": "done" },
                { "id": "lookup", "type": "call_tool", "tool": "order-lookup",
                  "args": { "orderId": "{{ state.orderId }}" }, "next": "done" },
                { "id": "done", "type": "end", "output": "{{ steps.classify }}" }
              ]
            }
            """.formatted(MODEL);

    static ObjectNode specExample(ObjectMapper mapper) {
        try {
            return (ObjectNode) mapper.readTree(SPEC_EXAMPLE);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private FunctionDefinitionFixtures() {}
}

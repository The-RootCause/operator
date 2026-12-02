package com.platform.application.runtime;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Best-effort "can this chat model take image input" check for the V4 {@code file} action. An
 * explicit {@code params.vision} boolean on the model config always wins; otherwise the model
 * name is matched against known vision-capable families. Unknown → not vision (the image becomes
 * a "[image attached: name]" note plus a debug trace, never a provider error).
 */
public final class VisionSupport {

    private static final List<Pattern> VISION_MODELS = List.of(
            Pattern.compile("gpt-4o|gpt-4\\.1|gpt-4-turbo|gpt-4-vision|gpt-5|chatgpt-4o|\\bo1\\b|\\bo3\\b|\\bo4"),
            Pattern.compile("claude-(3|sonnet|opus|haiku|4)"),
            Pattern.compile("gemini"),
            Pattern.compile("llava|bakllava|moondream|minicpm-v|pixtral|-vl\\b|-vl-|vl:|vision|gemma3|gemma-3|llama-4|llama4|mistral-small-3|mistral-medium"),
            Pattern.compile("qwen2\\.5vl|qwen2\\.5-vl|qwen-vl|qwen3-vl|granite3\\.2-vision"));

    private VisionSupport() {
    }

    public static boolean supportsImages(String modelName, JsonNode params) {
        if (params != null && params.has("vision") && params.get("vision").isBoolean()) {
            return params.get("vision").asBoolean();
        }
        if (modelName == null) {
            return false;
        }
        String name = modelName.toLowerCase(Locale.ROOT);
        return VISION_MODELS.stream().anyMatch(p -> p.matcher(name).find());
    }
}

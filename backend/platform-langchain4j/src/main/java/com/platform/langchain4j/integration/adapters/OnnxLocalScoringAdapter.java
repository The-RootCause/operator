package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.model.scoring.onnx.OnnxScoringModel;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-process cross-encoder (ONNX Runtime): {@code modelPath} + {@code tokenizerPath} are files on the
 * backend host/container (e.g. ms-marco-MiniLM-L-6-v2 exported to ONNX). No network, no credential.
 * Loaded models are cached per path pair (they're memory-heavy).
 */
@Component
public class OnnxLocalScoringAdapter implements ScoringAdapter {

    private final Map<String, ScoringModel> loaded = new ConcurrentHashMap<>();

    @Override
    public RerankerProvider provider() {
        return RerankerProvider.ONNX_LOCAL;
    }

    @Override
    public String defaultModel() {
        return "ms-marco-MiniLM-L-6-v2";
    }

    @Override
    public boolean needsCredential() {
        return false;
    }

    @Override
    public ScoringModel build(RerankerSpec spec, String model, Duration timeout, int maxRetries) {
        String modelPath = Endpoints.require(spec.config(), "modelPath", "Model path");
        String tokenizerPath = Endpoints.require(spec.config(), "tokenizerPath", "Tokenizer path");
        if (!Files.isRegularFile(Path.of(modelPath))) {
            throw new IllegalArgumentException("Model file not found on the backend: " + modelPath);
        }
        if (!Files.isRegularFile(Path.of(tokenizerPath))) {
            throw new IllegalArgumentException("Tokenizer file not found on the backend: " + tokenizerPath);
        }
        return loaded.computeIfAbsent(modelPath + "|" + tokenizerPath, k -> new OnnxScoringModel(modelPath, tokenizerPath));
    }
}

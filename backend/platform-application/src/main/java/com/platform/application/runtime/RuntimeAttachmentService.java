package com.platform.application.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.config.RuntimeProperties;
import com.platform.application.knowledge.KnowledgeIngestionService;
import com.platform.application.outbound.OutboundUrlPolicy.BlockedOutboundTargetException;
import com.platform.application.outbound.PinnedHttpFetcher;
import com.platform.application.validation.InvalidFieldException;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.ImageContent;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Turns the files of a V4 {@code file} action into what the model actually receives:
 * <ul>
 *   <li><b>images</b> (png/jpeg/webp/gif) → LangChain4j {@link ImageContent} on the user message
 *       for a vision-capable model; otherwise a {@code [image attached: name]} note + debug trace;</li>
 *   <li><b>PDF / text-like</b> (text/*, csv, json, md) → extracted text (PDFBox, the KB ingestion's
 *       extractor) appended to the turn, capped at {@code platform.runtime.files.max-extracted-chars}
 *       per file with a truncation note;</li>
 *   <li><b>anything else</b> → file name and type only.</li>
 * </ul>
 * <b>Fetching</b>: our own {@code /v4/files/<token>/...} uploads are read from local storage;
 * every other URL goes only through {@link RuntimeFileUrlPolicy} + {@link PinnedHttpFetcher}
 * (SSRF-safe, IP pinned, redirects re-checked). At most {@code max-per-turn} files, each at most
 * {@code max-bytes}; the response {@code Content-Type} (and, for images/PDF, the sniffed signature)
 * must agree with the declared {@code mimeType}. File contents are never logged.
 */
@Service
public class RuntimeAttachmentService {

    private static final Logger log = LoggerFactory.getLogger(RuntimeAttachmentService.class);

    /** What a file turn hands to {@code ChatExecutionService}. */
    public record PreparedFiles(String modelText, List<Content> contents, ObjectNode metadata,
                                List<RuntimeFileRef> files, List<Map<String, Object>> debugTraces) {
    }

    private final RuntimeFileService fileService;
    private final RuntimeFileUrlPolicy urlPolicy;
    private final ObjectMapper objectMapper;
    private final int maxPerTurn;
    private final int maxExtractedChars;

    public RuntimeAttachmentService(RuntimeFileService fileService, RuntimeFileUrlPolicy urlPolicy, ObjectMapper objectMapper,
                                    RuntimeProperties properties) {
        this.fileService = fileService;
        this.urlPolicy = urlPolicy;
        this.objectMapper = objectMapper;
        this.maxPerTurn = properties.files().maxPerTurn();
        this.maxExtractedChars = properties.files().maxExtractedChars();
    }

    /** Validates the {@code files} array of a file action payload (400 with field on any problem). */
    public List<RuntimeFileRef> parseFiles(JsonNode filesNode, String field) {
        if (filesNode == null || filesNode.isNull() || filesNode.isMissingNode()) {
            return List.of();
        }
        if (!filesNode.isArray()) {
            throw new InvalidFieldException(field, "files must be an array of {url, mimeType, filename, size?, s3Key?}.");
        }
        if (filesNode.size() > maxPerTurn) {
            throw new InvalidFieldException(field, "At most " + maxPerTurn + " files per turn.");
        }
        List<RuntimeFileRef> refs = new ArrayList<>();
        for (int i = 0; i < filesNode.size(); i++) {
            JsonNode f = filesNode.get(i);
            String at = field + "[" + i + "]";
            if (!f.isObject()) {
                throw new InvalidFieldException(at, "Each file must be an object.");
            }
            String url = requiredText(f, "url", at);
            String lowerUrl = url.toLowerCase(Locale.ROOT);
            if (!lowerUrl.startsWith("https://") && !lowerUrl.startsWith("http://")) {
                throw new InvalidFieldException(at + ".url", "File URLs must be http:// or https://.");
            }
            String mimeType = requiredText(f, "mimeType", at);
            String filename = requiredText(f, "filename", at);
            Long size = null;
            if (f.hasNonNull("size")) {
                if (!f.get("size").canConvertToLong() || f.get("size").asLong() < 0) {
                    throw new InvalidFieldException(at + ".size", "size must be a non-negative number of bytes.");
                }
                size = f.get("size").asLong();
                if (size > fileService.maxBytes()) {
                    throw new InvalidFieldException(at + ".size", "File exceeds the " + fileService.maxBytes() + " byte limit.");
                }
            }
            String s3Key = f.hasNonNull("s3Key") ? f.get("s3Key").asText() : null;
            refs.add(new RuntimeFileRef(url, mimeType, filename, size, s3Key));
        }
        return refs;
    }

    private static String requiredText(JsonNode node, String name, String at) {
        JsonNode value = node.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new InvalidFieldException(at + "." + name, name + " is required.");
        }
        return value.asText().trim();
    }

    /**
     * Fetches/reads every file and builds the turn input.
     *
     * @param text          the action's {@code payload.text}, may be {@code null}
     * @param visionCapable whether the conversation's model takes {@link ImageContent}
     */
    public PreparedFiles prepare(List<RuntimeFileRef> refs, String text, boolean visionCapable, String field) {
        StringBuilder model = new StringBuilder(text == null ? "" : text.trim());
        List<Content> contents = new ArrayList<>();
        List<Map<String, Object>> debug = new ArrayList<>();
        ArrayNode attachments = objectMapper.createArrayNode();
        if (model.isEmpty()) {
            model.append("(The user sent ").append(refs.size() == 1 ? "a file" : refs.size() + " files")
                    .append(" without a message.)");
        }
        for (int i = 0; i < refs.size(); i++) {
            RuntimeFileRef ref = refs.get(i);
            String at = field + "[" + i + "]";
            Loaded loaded = load(ref, at);
            String mime = RuntimeFileTypes.baseType(ref.mimeType());
            ObjectNode meta = attachments.addObject();
            meta.put("url", ref.url());
            meta.put("filename", ref.filename());
            meta.put("mimeType", mime);
            meta.put("size", loaded.bytes.length);
            if (ref.s3Key() != null) {
                meta.put("s3Key", ref.s3Key());
            }
            switch (RuntimeFileTypes.categoryOf(mime)) {
                case IMAGE -> {
                    if (visionCapable) {
                        contents.add(ImageContent.from(Base64.getEncoder().encodeToString(loaded.bytes), mime));
                        model.append("\n\n[image attached: ").append(ref.filename()).append(']');
                    } else {
                        model.append("\n\n[image attached: ").append(ref.filename())
                                .append(" — this model cannot view images]");
                        debug.add(RuntimeInteractService.debugTrace("file",
                                "Image '" + ref.filename() + "' was not sent to the model: it does not support image input.", "warn"));
                    }
                }
                case DOCUMENT -> model.append("\n\n").append(documentBlock(ref.filename(), mime, loaded.bytes, debug));
                case OTHER -> model.append("\n\n[file attached: ").append(ref.filename()).append(" (").append(mime)
                        .append(", ").append(loaded.bytes.length).append(" bytes) — its content is not readable here]");
            }
        }
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.set("attachments", attachments);
        return new PreparedFiles(model.toString(), contents, metadata, refs, debug);
    }

    private String documentBlock(String filename, String mime, byte[] bytes, List<Map<String, Object>> debug) {
        String extracted;
        if (RuntimeFileTypes.PDF.equals(mime)) {
            try {
                extracted = KnowledgeIngestionService.extractPdfText(bytes);
            } catch (IOException | RuntimeException e) {
                log.info("PDF text extraction failed for an attachment ({})", e.getClass().getSimpleName());
                debug.add(RuntimeInteractService.debugTrace("file", "Could not extract text from '" + filename + "'.", "warn"));
                return "[file attached: " + filename + " (" + mime + ") — its text could not be extracted]";
            }
        } else {
            extracted = new String(bytes, StandardCharsets.UTF_8);
        }
        extracted = extracted.strip();
        String note = "";
        if (extracted.length() > maxExtractedChars) {
            note = "\n[truncated: showing the first " + maxExtractedChars + " of " + extracted.length() + " characters]";
            extracted = extracted.substring(0, maxExtractedChars);
        }
        return "--- Attached file: " + filename + " (" + mime + ") ---\n" + extracted + note + "\n--- End of " + filename + " ---";
    }

    private record Loaded(byte[] bytes) {
    }

    private Loaded load(RuntimeFileRef ref, String at) {
        String declared = RuntimeFileTypes.baseType(ref.mimeType());
        Optional<String> token = RuntimeFileService.tokenOf(ref.url());
        if (token.isPresent()) {
            Optional<RuntimeFileService.StoredFile> stored = fileService.load(token.get());
            if (stored.isPresent()) {
                String storedType = RuntimeFileTypes.baseType(stored.get().entity().getMimeType());
                if (!typesAgree(declared, storedType)) {
                    throw new InvalidFieldException(at + ".mimeType",
                            "Declared mimeType " + declared + " does not match the uploaded file (" + storedType + ").");
                }
                return new Loaded(stored.get().bytes());
            }
            if (fileService.isOwnOrigin(ref.url())) {
                throw new InvalidFieldException(at + ".url", "This uploaded file does not exist or has expired.");
            }
        }
        PinnedHttpFetcher.FetchedBytes fetched;
        try (PinnedHttpFetcher fetcher = new PinnedHttpFetcher(urlPolicy, Timeout.ofSeconds(20), fileService.maxBytes())) {
            fetched = fetcher.getBytes(ref.url());
        } catch (BlockedOutboundTargetException e) {
            throw new InvalidFieldException(at + ".url", "This file URL is not allowed: " + e.getMessage());
        } catch (InvalidFieldException e) {
            throw new InvalidFieldException(at + ".url", e.getMessage());
        } catch (IllegalStateException e) {
            throw new InvalidFieldException(at + ".url", "The file could not be fetched: " + e.getMessage());
        } catch (IOException e) {
            throw new InvalidFieldException(at + ".url", "The file could not be fetched.");
        }
        byte[] bytes = fetched.body() == null ? new byte[0] : fetched.body();
        String responseType = RuntimeFileTypes.baseType(fetched.contentType());
        String sniffed = RuntimeFileTypes.sniff(bytes);
        RuntimeFileTypes.Category category = RuntimeFileTypes.categoryOf(declared);
        boolean typeOk;
        if (responseType == null || "application/octet-stream".equals(responseType) || "binary/octet-stream".equals(responseType)) {
            typeOk = category == RuntimeFileTypes.Category.OTHER || RuntimeFileTypes.sniffMatches(declared, sniffed);
        } else {
            typeOk = typesAgree(declared, responseType)
                    && (category == RuntimeFileTypes.Category.OTHER || RuntimeFileTypes.sniffMatches(declared, sniffed));
        }
        if (!typeOk) {
            throw new InvalidFieldException(at + ".mimeType", "Declared mimeType " + declared
                    + " does not match the fetched content" + (responseType == null ? "" : " (" + responseType + ")") + ".");
        }
        return new Loaded(bytes);
    }

    private static boolean typesAgree(String declared, String actual) {
        if (declared == null || actual == null) {
            return false;
        }
        return declared.equals(actual) || (RuntimeFileTypes.isTextLike(declared) && RuntimeFileTypes.isTextLike(actual));
    }

    /** {@code {attachments: [...]}} for a list of refs without loading them (handoff relay recording). */
    public ObjectNode metadataOf(List<RuntimeFileRef> refs) {
        ObjectNode metadata = objectMapper.createObjectNode();
        ArrayNode attachments = metadata.putArray("attachments");
        for (RuntimeFileRef ref : refs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("url", ref.url());
            m.put("filename", ref.filename());
            m.put("mimeType", ref.mimeType());
            m.put("size", ref.size());
            if (ref.s3Key() != null) {
                m.put("s3Key", ref.s3Key());
            }
            attachments.add(objectMapper.valueToTree(m));
        }
        return metadata;
    }
}

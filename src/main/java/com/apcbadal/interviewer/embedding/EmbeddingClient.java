package com.apcbadal.interviewer.embedding;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.apcbadal.interviewer.config.InterviewerProperties;

/**
 * Gemini embeddings (free tier) via the REST API. Vectors are cut to {@code dimensions}
 * (gemini-embedding-001 is a Matryoshka model, so a prefix is still a valid embedding).
 */
@Component
public class EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClient.class);
    private static final String BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final String TASK = "SEMANTIC_SIMILARITY";

    private final RestClient http;
    private final InterviewerProperties.Embedding props;

    public EmbeddingClient(RestClient audioRestClient, InterviewerProperties props) {
        this.http = audioRestClient;
        this.props = props.embedding();
        if (!this.props.enabled()) {
            log.info("GEMINI_API_KEY not set: semantic duplicate check is off, using text similarity only.");
        }
    }

    public boolean enabled() {
        return props.enabled();
    }

    public Optional<float[]> embed(String text) {
        if (!enabled()) {
            return Optional.empty();
        }
        try {
            Map<String, Object> body = Map.of(
                    "content", Map.of("parts", List.of(Map.of("text", text))),
                    "taskType", TASK,
                    "outputDimensionality", props.dimensions());
            Map<String, Object> res = http.post()
                    .uri(BASE + props.model() + ":embedContent")
                    .header("x-goog-api-key", props.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
            return Optional.ofNullable(toVector(res == null ? null : res.get("embedding")));
        } catch (Exception e) {
            log.warn("Embedding failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** Up to 100 texts per call. Returns an empty list on failure. */
    public List<float[]> embedBatch(List<String> texts) {
        if (!enabled() || texts.isEmpty()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> requests = texts.stream()
                    .map(t -> Map.<String, Object>of(
                            "model", "models/" + props.model(),
                            "content", Map.of("parts", List.of(Map.of("text", t))),
                            "taskType", TASK,
                            "outputDimensionality", props.dimensions()))
                    .toList();
            Map<String, Object> res = http.post()
                    .uri(BASE + props.model() + ":batchEmbedContents")
                    .header("x-goog-api-key", props.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("requests", requests))
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
            Object list = res == null ? null : res.get("embeddings");
            List<float[]> out = new ArrayList<>();
            if (list instanceof List<?> l) {
                for (Object e : l) {
                    out.add(toVector(e));
                }
            }
            return out.size() == texts.size() ? out : List.of();
        } catch (Exception e) {
            log.warn("Batch embedding failed: {}", e.getMessage());
            return List.of();
        }
    }

    private float[] toVector(Object embedding) {
        if (!(embedding instanceof Map<?, ?> m) || !(m.get("values") instanceof List<?> values) || values.isEmpty()) {
            return null;
        }
        int n = Math.min(values.size(), props.dimensions());
        float[] v = new float[n];
        for (int i = 0; i < n; i++) {
            v[i] = ((Number) values.get(i)).floatValue();
        }
        return n == props.dimensions() ? v : null;
    }

    /** pgvector text literal, e.g. [0.1,0.2,...] */
    public static String literal(float[] v) {
        StringBuilder sb = new StringBuilder(v.length * 10).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }
}

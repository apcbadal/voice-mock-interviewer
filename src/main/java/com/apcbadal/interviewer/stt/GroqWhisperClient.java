package com.apcbadal.interviewer.stt;

import java.nio.file.Path;
import java.util.Map;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import com.apcbadal.interviewer.config.InterviewerProperties;

/** Fallback when local whisper.cpp is too slow: Groq's hosted Whisper (OpenAI-compatible API). */
public class GroqWhisperClient implements SpeechToText {

    private final RestClient http;
    private final InterviewerProperties.Stt props;

    public GroqWhisperClient(RestClient http, InterviewerProperties.Stt props) {
        if (props.groqApiKey() == null || props.groqApiKey().isBlank()) {
            throw new IllegalStateException("STT_PROVIDER=groq needs GROQ_API_KEY");
        }
        this.http = http;
        this.props = props;
    }

    @Override
    public String transcribe(Path wav) {
        var form = new LinkedMultiValueMap<String, Object>();
        form.add("file", new FileSystemResource(wav));
        form.add("model", props.groqModel());
        form.add("language", "en");
        form.add("response_format", "json");
        form.add("prompt", props.vocabularyPrompt());

        Map<String, Object> body = http.post()
                .uri(props.groqUrl())
                .header("Authorization", "Bearer " + props.groqApiKey())
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {});

        Object text = body == null ? null : body.get("text");
        return text == null ? "" : text.toString().trim();
    }
}

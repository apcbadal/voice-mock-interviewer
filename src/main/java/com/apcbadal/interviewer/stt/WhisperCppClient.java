package com.apcbadal.interviewer.stt;

import java.nio.file.Path;
import java.util.Map;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import com.apcbadal.interviewer.config.InterviewerProperties;

/** Calls the whisper.cpp HTTP server (POST /inference, multipart). */
public class WhisperCppClient implements SpeechToText {

    private final RestClient http;
    private final InterviewerProperties.Stt props;

    public WhisperCppClient(RestClient http, InterviewerProperties.Stt props) {
        this.http = http;
        this.props = props;
    }

    @Override
    public String transcribe(Path wav) {
        var form = new LinkedMultiValueMap<String, Object>();
        form.add("file", new FileSystemResource(wav));
        form.add("response_format", "json");
        form.add("temperature", "0.0");
        form.add("prompt", props.vocabularyPrompt());

        Map<String, Object> body = http.post()
                .uri(props.whisperUrl() + "/inference")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {});

        Object text = body == null ? null : body.get("text");
        return text == null ? "" : text.toString().trim();
    }
}

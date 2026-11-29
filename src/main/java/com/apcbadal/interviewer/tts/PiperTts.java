package com.apcbadal.interviewer.tts;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.apcbadal.interviewer.audio.AudioConverter;
import com.apcbadal.interviewer.config.InterviewerProperties;

/**
 * Turns question text into a Telegram-ready OGG voice note using the Piper sidecar.
 * TTS is a nice-to-have: any failure is logged and the bot falls back to text only.
 */
@Component
public class PiperTts {

    private static final Logger log = LoggerFactory.getLogger(PiperTts.class);

    private final RestClient http;
    private final InterviewerProperties.Tts props;
    private final AudioConverter audio;
    private final Path workDir;

    public PiperTts(RestClient audioRestClient, InterviewerProperties props, AudioConverter audio,
                    @Qualifier("workDir") Path workDir) {
        this.http = audioRestClient;
        this.props = props.tts();
        this.audio = audio;
        this.workDir = workDir;
    }

    /** @return path to an .ogg file, or empty if TTS is off or failed. Caller deletes the file. */
    public Optional<Path> synthesize(String text) {
        if (!props.enabled()) {
            return Optional.empty();
        }
        Path wav = workDir.resolve(UUID.randomUUID() + "-tts.wav");
        try {
            byte[] bytes = http.post()
                    .uri(props.piperUrl() + "/synthesize")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("text", text))
                    .retrieve()
                    .body(byte[].class);
            if (bytes == null || bytes.length == 0) {
                return Optional.empty();
            }
            Files.write(wav, bytes);
            return Optional.of(audio.toTelegramVoice(wav));
        } catch (Exception e) {
            log.warn("TTS failed, sending text only: {}", e.getMessage());
            return Optional.empty();
        } finally {
            try { Files.deleteIfExists(wav); } catch (Exception ignored) { }
        }
    }
}

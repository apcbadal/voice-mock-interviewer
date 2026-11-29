package com.apcbadal.interviewer.audio;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Thin wrapper over the ffmpeg CLI.
 * Telegram voice notes are OGG/Opus; Whisper wants 16 kHz mono PCM WAV;
 * Telegram's sendVoice wants OGG/Opus back.
 */
@Component
public class AudioConverter {

    private final Path workDir;

    public AudioConverter(@Qualifier("workDir") Path workDir) {
        this.workDir = workDir;
    }

    public Path toWhisperWav(Path input) {
        Path out = workDir.resolve(UUID.randomUUID() + ".wav");
        run(List.of("ffmpeg", "-y", "-loglevel", "error", "-i", input.toString(),
                "-ar", "16000", "-ac", "1", "-c:a", "pcm_s16le", out.toString()));
        return out;
    }

    public Path toTelegramVoice(Path wav) {
        Path out = workDir.resolve(UUID.randomUUID() + ".ogg");
        run(List.of("ffmpeg", "-y", "-loglevel", "error", "-i", wav.toString(),
                "-c:a", "libopus", "-b:a", "32k", out.toString()));
        return out;
    }

    private void run(List<String> command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            boolean done = p.waitFor(60, TimeUnit.SECONDS);
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!done) {
                p.destroyForcibly();
                throw new AudioException("ffmpeg timed out");
            }
            if (p.exitValue() != 0) {
                throw new AudioException("ffmpeg failed (" + p.exitValue() + "): " + output);
            }
        } catch (IOException e) {
            throw new AudioException("Could not run ffmpeg — is it installed?", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AudioException("Interrupted while running ffmpeg", e);
        }
    }

    public static class AudioException extends RuntimeException {
        public AudioException(String message) { super(message); }
        public AudioException(String message, Throwable cause) { super(message, cause); }
    }
}

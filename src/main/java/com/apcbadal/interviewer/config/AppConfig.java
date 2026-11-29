package com.apcbadal.interviewer.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.meta.generics.TelegramClient;

import com.apcbadal.interviewer.stt.GroqWhisperClient;
import com.apcbadal.interviewer.stt.SpeechToText;
import com.apcbadal.interviewer.stt.WhisperCppClient;

@Configuration
public class AppConfig {

    @Bean
    TelegramClient telegramClient(InterviewerProperties props) {
        return new OkHttpTelegramClient(props.bot().token());
    }

    /** One clock for scheduling code, so tests can fix the time. */
    @Bean
    java.time.Clock clock() {
        return java.time.Clock.systemUTC();
    }

    @Bean
    ChatClient chatClient(ChatClient.Builder builder) {
        return builder.build();
    }

    /** Local transcription of a 60–90 s answer on 2 Arm cores can take a while, so allow long reads. */
    @Bean
    RestClient audioRestClient(RestClient.Builder builder) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofMinutes(3));
        return builder.requestFactory(factory).build();
    }

    @Bean
    SpeechToText speechToText(InterviewerProperties props, RestClient audioRestClient) {
        return switch (props.stt().provider().toLowerCase()) {
            case "groq" -> new GroqWhisperClient(audioRestClient, props.stt());
            case "local" -> new WhisperCppClient(audioRestClient, props.stt());
            default -> throw new IllegalStateException(
                    "Unknown interviewer.stt.provider: " + props.stt().provider() + " (use local or groq)");
        };
    }

    @Bean
    Path workDir(InterviewerProperties props) throws Exception {
        return Files.createDirectories(Path.of(props.workDir()));
    }
}

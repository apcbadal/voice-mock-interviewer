package com.apcbadal.interviewer.embedding;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.repo.QuestionRepository;

/**
 * Embeds questions that have no vector yet: the seed questions on first start, and any generated
 * question whose embedding call failed. Runs at startup and every 30 minutes, in small batches.
 */
@Component
public class EmbeddingBackfill {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingBackfill.class);
    private static final int BATCH = 50;

    private final QuestionRepository questions;
    private final EmbeddingClient embeddings;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public EmbeddingBackfill(QuestionRepository questions, EmbeddingClient embeddings) {
        this.questions = questions;
        this.embeddings = embeddings;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        Thread.ofVirtual().name("embedding-backfill").start(this::run);
    }

    @Scheduled(fixedDelayString = "PT30M", initialDelayString = "PT30M")
    public void periodic() {
        run();
    }

    void run() {
        if (!embeddings.enabled() || !running.compareAndSet(false, true)) {
            return;
        }
        int done = 0;
        try {
            while (true) {
                List<Object[]> rows = questions.missingEmbeddings(BATCH);
                if (rows.isEmpty()) {
                    break;
                }
                List<float[]> vectors = embeddings.embedBatch(rows.stream().map(r -> (String) r[1]).toList());
                if (vectors.isEmpty()) {
                    log.warn("Embedding backfill paused after {} questions (API error or rate limit).", done);
                    break;
                }
                for (int i = 0; i < rows.size(); i++) {
                    float[] v = vectors.get(i);
                    if (v != null) {
                        questions.setEmbedding(((Number) rows.get(i)[0]).longValue(), EmbeddingClient.literal(v));
                        done++;
                    }
                }
                if (rows.size() < BATCH) {
                    break;
                }
                Thread.sleep(2000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Embedding backfill failed: {}", e.getMessage());
        } finally {
            running.set(false);
            if (done > 0) {
                log.info("Embedded {} questions.", done);
            }
        }
    }
}

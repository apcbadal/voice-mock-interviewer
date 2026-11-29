package com.apcbadal.interviewer.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.apcbadal.interviewer.coach.CoachBrief;
import com.apcbadal.interviewer.grading.GradingRequest;

/**
 * Keeps the agents independent. The Grader must never be able to see the Interviewer's reasoning,
 * and the Coach works only from outcomes. If a change breaks that, the build fails here.
 */
class AgentIsolationTest {

    private static final Path SRC = Path.of("src/main/java/com/apcbadal/interviewer");

    @Test
    void graderInputHoldsOnlyTheQuestionTheAnswerAndTheCandidate() {
        Set<String> fields = Arrays.stream(GradingRequest.class.getRecordComponents())
                .map(RecordComponent::getName).collect(Collectors.toSet());
        assertEquals(Set.of("role", "level", "category", "topic", "difficulty", "question", "keyPoints",
                "followUpQuestion", "referenceAnswer", "transcript"), fields,
                "GradingRequest changed. If the new field carries anything from the Interviewer (reason, note, "
                        + "trace), the Grader could be biased by it.");
    }

    @Test
    void graderCodeCannotReachTheInterviewerOrTheCoach() throws IOException {
        List<String> leaks = importsFrom("grading", "com.apcbadal.interviewer.agent", "com.apcbadal.interviewer.coach",
                "com.apcbadal.interviewer.orchestration");
        assertTrue(leaks.isEmpty(), "grading must not import other agents: " + leaks);
    }

    @Test
    void coachCodeCannotReachTheInterviewerOrTheGrader() throws IOException {
        List<String> leaks = importsFrom("coach", "com.apcbadal.interviewer.agent", "com.apcbadal.interviewer.grading");
        assertTrue(leaks.isEmpty(), "coach must not import other agents: " + leaks);
    }

    @Test
    void theGraderHandoffTakesNothingFromTheInterviewer() {
        for (Method m : Handoffs.class.getMethods()) {
            if (m.getReturnType() == GradingRequest.class) {
                for (Class<?> p : m.getParameterTypes()) {
                    assertTrue(!p.getPackageName().startsWith("com.apcbadal.interviewer.agent"),
                            m.getName() + " passes " + p.getSimpleName() + " to the Grader");
                }
            }
        }
    }

    @Test
    void coachBriefHasNoTranscriptsOrQuestionText() {
        Set<String> fields = Arrays.stream(CoachBrief.class.getRecordComponents())
                .map(RecordComponent::getName).collect(Collectors.toSet());
        for (String banned : List.of("transcript", "transcripts", "question", "questions", "trace", "reason")) {
            assertTrue(!fields.contains(banned), "CoachBrief must hold outcomes only, found " + banned);
        }
    }

    private static List<String> importsFrom(String pkg, String... forbidden) throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(SRC.resolve(pkg))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(f)) {
                    String l = line.trim();
                    if (l.startsWith("import ")) {
                        for (String bad : forbidden) {
                            if (l.contains(bad + ".")) {
                                found.add(f.getFileName() + ": " + l);
                            }
                        }
                    }
                }
            }
        }
        return found;
    }
}

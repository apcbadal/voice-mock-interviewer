package com.apcbadal.interviewer.reminders;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/** The release gate needs 30+ eval cases in English and Hinglish; this keeps the seed honest. */
class ReminderEvalCasesTest {

    @Test
    void seedHasThirtyPlusCasesInBothLanguages() throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V11__reminders.sql"));
        String seed = sql.substring(sql.indexOf("INSERT INTO reminder_eval_cases"));
        Matcher m = Pattern.compile("\\('(en|hi)-[a-z0-9-]+', '(en|hinglish)'").matcher(seed);
        int en = 0, hi = 0;
        while (m.find()) {
            if (m.group(2).equals("en")) {
                en++;
            } else {
                hi++;
            }
        }
        assertTrue(en + hi >= 30, "cases: " + (en + hi));
        assertTrue(en >= 10 && hi >= 10, "en " + en + ", hinglish " + hi);
        assertTrue(sql.contains("'reminders.nl', '{\"enabled\": false, \"minAccuracy\": 0.95}'"), "gate starts closed at 95%");
    }
}

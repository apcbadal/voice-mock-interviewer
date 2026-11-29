package com.apcbadal.interviewer.reminders;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Release gate for plain-language reminders (app_settings key reminders.nl). Off until a reminder eval
 * reaches minAccuracy (95%); admins can always use it, so they can try it before the eval passes.
 */
@Component
public class ReminderGate {

    static final String KEY = "reminders.nl";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();

    public ReminderGate(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean open() {
        return read().path("enabled").asBoolean(false);
    }

    public double minAccuracy() {
        return read().path("minAccuracy").asDouble(0.95);
    }

    /** Called by a passing eval run. */
    public void openAfter(long evalRunId, double accuracy) {
        jdbc.update("UPDATE app_settings SET value = value || jsonb_build_object('enabled', true, 'openedByRun', ?::bigint, "
                + "'accuracy', ?::float8), updated_at = now() WHERE key = ?", evalRunId, accuracy, KEY);
    }

    private JsonNode read() {
        try {
            String v = jdbc.query("SELECT value::text FROM app_settings WHERE key = ?", (rs, i) -> rs.getString(1), KEY)
                    .stream().findFirst().orElse("{}");
            return json.readTree(v);
        } catch (Exception e) {
            return json.createObjectNode();
        }
    }
}

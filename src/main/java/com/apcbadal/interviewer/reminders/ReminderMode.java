package com.apcbadal.interviewer.reminders;

import java.util.Optional;

/** How a user's reminders are scheduled. MANUAL is the default. */
public enum ReminderMode {
    MANUAL("Manual", "at the times you set"),
    SMART_SUGGEST("Smart suggest", "learns when you practise and asks before changing times"),
    SMART_AUTO("Smart auto", "learns when you practise and moves times itself, with an Undo"),
    OFF("Off", "no reminders");

    private final String label;
    private final String description;

    ReminderMode(String label, String description) {
        this.label = label;
        this.description = description;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    public boolean isSmart() {
        return this == SMART_SUGGEST || this == SMART_AUTO;
    }

    public static Optional<ReminderMode> parse(String s) {
        if (s == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(s.trim().toUpperCase()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}

package com.apcbadal.interviewer.domain;

public enum SessionState {
    /** A question (or follow-up) was sent and we are waiting for a voice/text answer. */
    AWAITING_ANSWER,
    /** An answer is being transcribed/graded; extra messages are ignored until done. */
    GRADING,
    FINISHED
}

package com.apcbadal.interviewer.reminders;

/**
 * Where a reminder time came from. MANUAL: set by the user. ANCHOR: a fixed time the user added while in
 * smart mode, which learning never moves or removes. SMART: the applied learned schedule.
 */
public enum ScheduleSource {
    MANUAL, ANCHOR, SMART
}

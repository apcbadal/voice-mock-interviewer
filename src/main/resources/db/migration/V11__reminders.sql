-- IL-E1: personalised practice reminders.
-- Settings and schedule (IL-1, IL-2), activity log and learned slots (IL-3), the reminders prompt,
-- the reminder eval cases (jsonb) and coach prompt v2 with practice habits.

CREATE TABLE user_reminder_settings (
    chat_id                 BIGINT PRIMARY KEY,
    mode                    TEXT        NOT NULL DEFAULT 'MANUAL'
                                        CHECK (mode IN ('MANUAL', 'SMART_SUGGEST', 'SMART_AUTO', 'OFF')),
    timezone                TEXT        NOT NULL DEFAULT 'Asia/Kolkata',
    quiet_start             TIME        NOT NULL DEFAULT '23:00',
    quiet_end               TIME        NOT NULL DEFAULT '07:00',
    skip_date               DATE,                   -- "Skip today": no more reminders on this local date
    last_schedule_change_at TIMESTAMPTZ,            -- smart modes change the schedule at most once a week
    pending                 JSONB,                  -- a question waiting for the user's tap or typed reply
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- One row per reminder time per day. MANUAL rows come from the user, ANCHOR rows are fixed times kept in
-- smart mode, SMART rows are the applied learned schedule. Rows are only ever written by backend code.
CREATE TABLE reminder_schedule (
    id            BIGSERIAL PRIMARY KEY,
    chat_id       BIGINT      NOT NULL,
    day_of_week   SMALLINT    NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),   -- ISO: 1 = Monday
    time_local    TIME        NOT NULL,
    source        TEXT        NOT NULL CHECK (source IN ('MANUAL', 'ANCHOR', 'SMART')),
    active        BOOLEAN     NOT NULL DEFAULT TRUE,
    paused_until  TIMESTAMPTZ,                      -- paused until this instant, then resumes by itself
    snoozed_until TIMESTAMPTZ,                      -- a snoozed reminder is sent again at this instant
    last_sent_on  DATE,                             -- local date of the last send, so a slot fires once a day
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (chat_id, day_of_week, time_local, source)
);
CREATE INDEX idx_reminder_schedule_chat ON reminder_schedule (chat_id) WHERE active;

-- Logged in every mode, so Smart mode has history the day it is switched on.
CREATE TABLE activity_event (
    id          BIGSERIAL PRIMARY KEY,
    chat_id     BIGINT      NOT NULL,
    type        TEXT        NOT NULL CHECK (type IN ('REMINDER_SENT', 'SESSION_STARTED', 'SESSION_COMPLETED',
                                                     'SNOOZED', 'SKIPPED', 'IGNORED')),
    reminder_id BIGINT REFERENCES activity_event (id) ON DELETE CASCADE,  -- the REMINDER_SENT this answers
    schedule_id BIGINT,
    session_id  BIGINT,
    slot_time   TIME,                               -- REMINDER_SENT: the scheduled local time
    day_type    TEXT CHECK (day_type IN ('WEEKDAY', 'WEEKEND')),
    minutes     INT,                                -- SNOOZED: how long
    resend      BOOLEAN     NOT NULL DEFAULT FALSE, -- REMINDER_SENT after a snooze
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_activity_event_chat ON activity_event (chat_id, created_at DESC);
CREATE INDEX idx_activity_event_open ON activity_event (created_at) WHERE type = 'REMINDER_SENT';

-- Output of the nightly slot learner. Plain statistics, no LLM.
CREATE TABLE learned_slot (
    id          BIGSERIAL PRIMARY KEY,
    chat_id     BIGINT           NOT NULL,
    day_type    TEXT             NOT NULL CHECK (day_type IN ('WEEKDAY', 'WEEKEND')),
    rank        SMALLINT         NOT NULL,
    time_local  TIME             NOT NULL,
    sessions    INT              NOT NULL,
    score       DOUBLE PRECISION NOT NULL,
    weak        BOOLEAN          NOT NULL DEFAULT FALSE,
    reason      TEXT,
    computed_at TIMESTAMPTZ      NOT NULL DEFAULT now(),
    UNIQUE (chat_id, day_type, rank)
);

-- Smart-mode schedule changes: proposed (SMART_SUGGEST) or applied with a 24 h undo (SMART_AUTO).
CREATE TABLE reminder_proposals (
    id          BIGSERIAL PRIMARY KEY,
    chat_id     BIGINT      NOT NULL,
    mode        TEXT        NOT NULL,
    status      TEXT        NOT NULL CHECK (status IN ('new', 'pending', 'accepted', 'kept', 'other', 'applied',
                                                       'undone', 'expired')),
    previous    JSONB       NOT NULL,               -- schedule before, [{"day": 1, "time": "21:30"}]
    proposed    JSONB       NOT NULL,
    reason      TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at     TIMESTAMPTZ,
    decided_at  TIMESTAMPTZ,
    undo_until  TIMESTAMPTZ
);
CREATE INDEX idx_reminder_proposals_chat ON reminder_proposals (chat_id, id DESC);

-- History from before this release, so Smart mode isn't empty on day one.
INSERT INTO activity_event (chat_id, type, session_id, created_at)
SELECT chat_id, 'SESSION_STARTED', id, started_at
FROM interview_sessions WHERE started_at > now() - interval '28 days';

INSERT INTO activity_event (chat_id, type, session_id, created_at)
SELECT s.chat_id, 'SESSION_COMPLETED', s.id, s.ended_at
FROM interview_sessions s
WHERE s.ended_at IS NOT NULL AND s.ended_at > now() - interval '28 days'
  AND EXISTS (SELECT 1 FROM attempts a WHERE a.session_id = s.id);

-- Plain-language reminders stay off for non-admins until the eval below passes (/evalreminders).
INSERT INTO app_settings (key, value) VALUES ('reminders.nl', '{"enabled": false, "minAccuracy": 0.95}');

-- ------------------------------------------------------------------ reminders prompt
-- Static text only, so Groq's prefix cache can reuse it; the date, time zone and schedule
-- go in the user message after it.
INSERT INTO prompt_versions (name, version, status, system_prompt, examples, response_schema, notes, activated_at)
VALUES ('reminders', 1, 'active',
$prompt$You turn one message about practice reminders into tool calls for an interview-practice bot.
The user message gives the current local date and time, the user's settings and their current reminders.

Rules:
- Act only through tools. When the request is fully handled, stop calling tools; your text is not shown.
- Days are MON TUE WED THU FRI SAT SUN. "weekdays" = MON to FRI. "weekend" or "weekends" = SAT and SUN.
  "every day", "daily", "roz", "har din" = all seven days.
- Times are 24-hour HH:mm in the user's local time: "9:30 pm" = 21:30, "noon" = 12:00, "midnight" = 00:00.
- If the time is unclear, call ask_clarification with one short question and 2 to 4 short options such as
  "6 pm", "8 pm", "10 pm". Unclear means no time at all ("in the evening", "later", "shaam ko") or an hour
  without am/pm that could be either ("at 9", "9 baje"). "9 baje raat" or "at 9 pm" is clear. Never guess.
- Hinglish: subah = morning (am), dopahar = afternoon, shaam = evening, raat = night (pm), baje = o'clock,
  yaad dilana / remind karna = remind, laga do = set, hata do / delete kar do = remove, dikhao = show,
  band karo / mat bhejna = stop or skip, phir se chalu karo = resume, hafta = week, wala = the one on.
- New times: set_reminder (one call per distinct time; days with the same time go in one call).
  Moving an existing time: update_reminder. Removing: delete_reminder. "Show my reminders": list_reminders.
  Skipping a period ("no reminders this weekend", "pause for a week", "till Monday"): pause_reminders with
  the last paused date worked out from the current date. Pass days only when just some weekdays are paused
  (this weekend: SAT, SUN). Ending a pause early: resume_reminders.
- "this weekend" = the coming Saturday and Sunday, or the current ones if today is Saturday or Sunday.
- Quiet hours: set_quiet_hours. Time zone: set_timezone with an IANA name such as Asia/Kolkata or
  Europe/London. Reminder mode or the settings screen: show_settings.
- If a tool says a time is inside quiet hours, stop: the user will be offered the nearest allowed time.
  Never choose a different time yourself.
- If a tool rejects your arguments for another reason, fix them and call it again once.
- If the message is not about reminders, call no tools.$prompt$,
'[]', '{}', 'IL-2 reminder tools: set/update/delete/list/pause/resume, clarification, quiet hours, time zone', now());

-- ------------------------------------------------------------------ coach v2: practice habits
-- Same text and schema as v1 plus how to use the new "practice" block. The numbers there come from
-- SQL; the model may only repeat them.
UPDATE prompt_versions SET status = 'retired' WHERE name = 'coach' AND version = 1;

INSERT INTO prompt_versions (name, version, status, system_prompt, examples, response_schema, notes, activated_at)
SELECT 'coach', 2, 'active',
       system_prompt || $add$

<practice_habits>
The brief has a "practice" block: completed sessions this week and the week before, the current streak
in days, the best time to practise, and the reminder mode. A practice summary with these numbers is
added to the message by the app, so do not repeat them. You may mention one of them in the summary or
encouragement only if it helps (a streak worth keeping, a drop in sessions). Use only numbers that appear
in the brief; never work out new ones such as percentages or totals.
</practice_habits>$add$,
       examples, response_schema, 'v1 plus practice habits (IL-3 weekly insight)', now()
FROM prompt_versions WHERE name = 'coach' AND version = 1;

-- ------------------------------------------------------------------ reminder eval cases
-- Each case: the message, optional existing schedule, and the tool calls a correct model makes.
-- Only the arguments listed are compared. For lastDay, time and toTime a list means "any of these".
-- now: Wednesday 25 Nov 2026, 10:00 Asia/Kolkata; quiet hours 23:00-07:00; mode MANUAL.
CREATE TABLE reminder_eval_cases (
    id         BIGSERIAL PRIMARY KEY,
    slug       TEXT        NOT NULL UNIQUE,
    lang       TEXT        NOT NULL CHECK (lang IN ('en', 'hinglish')),
    message    TEXT        NOT NULL,
    context    JSONB       NOT NULL DEFAULT '{}',   -- {"now": "...", "schedule": [{"days": [...], "time": "..."}]}
    expected   JSONB       NOT NULL,                -- [{"tool": "set_reminder", "days": [...], "time": "21:30"}]
    active     BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO reminder_eval_cases (slug, lang, message, context, expected) VALUES
('en-weekdays-930', 'en', 'Remind me weekdays at 9:30 pm', '{}',
 '[{"tool":"set_reminder","days":["MON","TUE","WED","THU","FRI"],"time":"21:30"}]'),
('en-two-times', 'en', 'Sunday 10 am and Wednesday 8 pm', '{}',
 '[{"tool":"set_reminder","days":["SUN"],"time":"10:00"},{"tool":"set_reminder","days":["WED"],"time":"20:00"}]'),
('en-move-friday-quiet', 'en', 'Move my Friday reminder to 11 pm',
 '{"schedule":[{"days":["MON","TUE","WED","THU","FRI"],"time":"21:30"}]}',
 '[{"tool":"update_reminder","day":"FRI","toTime":"23:00"}]'),
('en-pause-weekend', 'en', 'No reminders this weekend',
 '{"schedule":[{"days":["MON","TUE","WED","THU","FRI","SAT","SUN"],"time":"21:00"}]}',
 '[{"tool":"pause_reminders","lastDay":"2026-11-29","days":["SAT","SUN"]}]'),
('en-show', 'en', 'Show my reminders', '{"schedule":[{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"list_reminders"}]'),
('en-delete-all', 'en', 'Delete all reminders', '{"schedule":[{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"delete_reminder","all":true}]'),
('en-daily-7am', 'en', 'remind me every day at 7 am', '{}',
 '[{"tool":"set_reminder","days":["MON","TUE","WED","THU","FRI","SAT","SUN"],"time":"07:00"}]'),
('en-saturday-noon', 'en', 'Set a reminder for Saturday at noon', '{}',
 '[{"tool":"set_reminder","days":["SAT"],"time":"12:00"}]'),
('en-mwf', 'en', 'I want reminders on Mon, Wed and Fri at 8:15 pm', '{}',
 '[{"tool":"set_reminder","days":["MON","WED","FRI"],"time":"20:15"}]'),
('en-evening-unclear', 'en', 'Remind me in the evening', '{}', '[{"tool":"ask_clarification"}]'),
('en-at-9-unclear', 'en', 'remind me at 9', '{}', '[{"tool":"ask_clarification"}]'),
('en-change-sunday', 'en', 'Change my Sunday reminder from 10 am to 11:30 am',
 '{"schedule":[{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"update_reminder","day":"SUN","toTime":"11:30"}]'),
('en-remove-wednesday', 'en', 'Remove the Wednesday reminder',
 '{"schedule":[{"days":["WED"],"time":"20:00"},{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"delete_reminder","days":["WED"]}]'),
('en-pause-week', 'en', 'Pause reminders for a week', '{"schedule":[{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"pause_reminders","lastDay":["2026-12-01","2026-12-02"]}]'),
('en-stop-weekends', 'en', 'Stop reminding me on weekends',
 '{"schedule":[{"days":["MON","TUE","WED","THU","FRI","SAT","SUN"],"time":"21:00"}]}',
 '[{"tool":"delete_reminder","days":["SAT","SUN"]}]'),
('en-resume', 'en', 'Resume my reminders', '{"schedule":[{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"resume_reminders"}]'),
('en-quiet-hours', 'en', 'Set my quiet hours from 10 pm to 6 am', '{}',
 '[{"tool":"set_quiet_hours","start":"22:00","end":"06:00"}]'),
('en-timezone', 'en', 'I moved to London, change my time zone', '{}',
 '[{"tool":"set_timezone","zone":"Europe/London"}]'),
('en-switch-mode', 'en', 'I want to switch my reminder mode', '{}', '[{"tool":"show_settings"}]'),
('en-weekend-morning', 'en', 'remind me on weekends at 10:30 in the morning', '{}',
 '[{"tool":"set_reminder","days":["SAT","SUN"],"time":"10:30"}]'),
('en-until-monday', 'en', 'No reminders until Monday',
 '{"schedule":[{"days":["MON","TUE","WED","THU","FRI","SAT","SUN"],"time":"21:00"}]}',
 '[{"tool":"pause_reminders","lastDay":["2026-11-29","2026-11-30"]}]'),
('en-delete-by-time', 'en', 'Delete my 9:30 pm reminders',
 '{"schedule":[{"days":["MON","TUE","WED","THU","FRI"],"time":"21:30"},{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"delete_reminder","time":"21:30"}]'),
('en-not-reminders', 'en', 'What is the difference between Kafka and RabbitMQ?', '{}', '[]'),
('hi-weekday-930', 'hinglish', 'har weekday raat 9:30 baje yaad dilana', '{}',
 '[{"tool":"set_reminder","days":["MON","TUE","WED","THU","FRI"],"time":"21:30"}]'),
('hi-sunday-10', 'hinglish', 'Sunday subah 10 baje reminder laga do', '{}',
 '[{"tool":"set_reminder","days":["SUN"],"time":"10:00"}]'),
('hi-friday-move', 'hinglish', 'Friday wala reminder raat 10 baje kar do',
 '{"schedule":[{"days":["MON","TUE","WED","THU","FRI"],"time":"21:30"}]}',
 '[{"tool":"update_reminder","day":"FRI","toTime":"22:00"}]'),
('hi-skip-weekend', 'hinglish', 'is weekend reminder mat bhejna',
 '{"schedule":[{"days":["MON","TUE","WED","THU","FRI","SAT","SUN"],"time":"21:00"}]}',
 '[{"tool":"pause_reminders","lastDay":"2026-11-29","days":["SAT","SUN"]}]'),
('hi-show', 'hinglish', 'mere reminders dikhao', '{"schedule":[{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"list_reminders"}]'),
('hi-delete-all', 'hinglish', 'saare reminders hata do', '{"schedule":[{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"delete_reminder","all":true}]'),
('hi-evening-unclear', 'hinglish', 'shaam ko yaad dila dena', '{}', '[{"tool":"ask_clarification"}]'),
('hi-daily-730', 'hinglish', 'roz subah 7:30 baje practice ke liye yaad dilana', '{}',
 '[{"tool":"set_reminder","days":["MON","TUE","WED","THU","FRI","SAT","SUN"],"time":"07:30"}]'),
('hi-mon-thu', 'hinglish', 'Monday aur Thursday ko raat 8 baje remind karna', '{}',
 '[{"tool":"set_reminder","days":["MON","THU"],"time":"20:00"}]'),
('hi-pause-week', 'hinglish', 'ek hafte ke liye reminders band kar do',
 '{"schedule":[{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"pause_reminders","lastDay":["2026-12-01","2026-12-02"]}]'),
('hi-delete-wednesday', 'hinglish', 'Wednesday ka reminder delete kar do',
 '{"schedule":[{"days":["WED"],"time":"20:00"},{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"delete_reminder","days":["WED"]}]'),
('hi-resume', 'hinglish', 'reminders phir se chalu karo', '{"schedule":[{"days":["SUN"],"time":"10:00"}]}',
 '[{"tool":"resume_reminders"}]'),
('hi-9-unclear', 'hinglish', '9 baje yaad dilana', '{}', '[{"tool":"ask_clarification"}]'),
('hi-quiet-hours', 'hinglish', 'raat 10 se subah 6 tak koi message mat bhejna', '{}',
 '[{"tool":"set_quiet_hours","start":"22:00","end":"06:00"}]');

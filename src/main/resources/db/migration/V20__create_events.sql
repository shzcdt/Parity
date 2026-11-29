-- V20: v2 event domain — events + event_exceptions replace v1 lessons/overrides.
-- Tables lessons/overrides may not exist (fresh v2 databases), hence IF EXISTS.

DROP TABLE IF EXISTS overrides;
DROP TABLE IF EXISTS lessons;

CREATE TABLE events (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    schedule_id     BIGINT NOT NULL REFERENCES schedules(id),
    title           VARCHAR(200) NOT NULL,
    description     VARCHAR(2000),
    location        VARCHAR(200),
    color           VARCHAR(20),
    is_all_day      BOOLEAN NOT NULL DEFAULT FALSE,
    start_date      DATE NOT NULL,
    start_time      TIME,
    end_date        DATE NOT NULL,
    end_time        TIME,
    tz_id           VARCHAR(64),
    recurrence_kind VARCHAR(20) NOT NULL,
    rrule           VARCHAR(200),
    series_end_date DATE,
    created_by      BIGINT NOT NULL REFERENCES users(id),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_events_all_day CHECK (
        (is_all_day AND start_time IS NULL AND end_time IS NULL AND tz_id IS NULL)
        OR
        (NOT is_all_day AND start_time IS NOT NULL AND end_time IS NOT NULL AND tz_id IS NOT NULL)
    ),
    CONSTRAINT ck_events_recurrence CHECK (
        (recurrence_kind = 'NONE' AND rrule IS NULL AND series_end_date IS NULL)
        OR
        (recurrence_kind <> 'NONE' AND rrule IS NOT NULL)
    )
);

CREATE INDEX idx_events_schedule_start ON events(schedule_id, start_date);
CREATE INDEX idx_events_schedule_series_end ON events(schedule_id, series_end_date);

CREATE TABLE event_exceptions (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id        BIGINT NOT NULL REFERENCES events(id) ON DELETE CASCADE,
    occurrence_date DATE NOT NULL,
    is_cancelled    BOOLEAN NOT NULL DEFAULT FALSE,
    title           VARCHAR(200),
    start_date      DATE,
    start_time      TIME,
    end_date        DATE,
    end_time        TIME,
    location        VARCHAR(200),
    color           VARCHAR(20),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_event_exceptions_event_occurrence UNIQUE (event_id, occurrence_date),
    CONSTRAINT ck_event_exceptions_times CHECK (
        (start_time IS NULL AND end_time IS NULL) OR (start_time IS NOT NULL AND end_time IS NOT NULL)
    )
);

CREATE INDEX idx_event_exceptions_event_date ON event_exceptions(event_id, occurrence_date);

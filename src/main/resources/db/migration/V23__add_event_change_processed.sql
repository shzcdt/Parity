-- V23: маркер обработки дайджест-воркером (§12). NULL = изменение ещё не разослано.
ALTER TABLE event_change ADD COLUMN processed_at TIMESTAMPTZ;
CREATE INDEX idx_event_change_unprocessed ON event_change(schedule_id) WHERE processed_at IS NULL;

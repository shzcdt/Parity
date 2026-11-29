package com.parity.domain;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Мост между Hibernate-инстанцированными entity listeners и Spring-контекстом:
 * {@link SyncStampListener} не является бином, поэтому JdbcTemplate для
 * nextval('sync_change_seq') подкладывается сюда при старте контекста.
 *
 * Гонка между nextval-вызовами безопасна: sequence атомарен, порядок change_seq
 * внутри одной транзакции монотонен, глобальный порядок коммитов обеспечивает
 * pg_advisory_xact_lock в push-пайплайне (подфаза 2b).
 */
public final class SyncSequenceHolder {

    private static volatile JdbcTemplate jdbcTemplate;

    private SyncSequenceHolder() {
    }

    public static void init(JdbcTemplate template) {
        jdbcTemplate = template;
    }

    public static Long next() {
        JdbcTemplate template = jdbcTemplate;
        if (template == null) {
            throw new IllegalStateException("SyncSequenceHolder not initialized");
        }
        return template.queryForObject("SELECT nextval('sync_change_seq')", Long.class);
    }
}

package com.parity.service.sync;

import com.parity.domain.SyncSequenceHolder;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Подкладывает JdbcTemplate в статический holder для Hibernate-инстанцированных listeners. */
@Component
public class SyncSequenceInitializer implements ApplicationListener<ApplicationReadyEvent> {

    private final JdbcTemplate jdbc;

    public SyncSequenceInitializer(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        SyncSequenceHolder.init(jdbc);
    }
}

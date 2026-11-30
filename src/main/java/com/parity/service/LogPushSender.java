package com.parity.service;

import com.parity.domain.PushToken;
import com.parity.domain.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;

/** MVP-реализация доставки: лог. Подключение каскада — конфигом (см. PushSender). */
@Component
public class LogPushSender implements PushSender {

    private static final Logger log = LoggerFactory.getLogger(LogPushSender.class);

    @Override
    public void send(User user, List<PushToken> tokens, JsonNode payload) {
        log.info("PUSH (wake-hint) user={} tokens={} payload={}",
                user.getId(), tokens.size(), payload);
    }
}

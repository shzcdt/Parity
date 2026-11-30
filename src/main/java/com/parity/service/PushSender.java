package com.parity.service;

import com.parity.domain.PushToken;
import com.parity.domain.User;
import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * Доставка wake-hint пуша {schedule_id, change_seq} (PROJECT.md §7/§12).
 * Никаких персональных данных в пейлоаде: клиент по получении синкается
 * и рендерит уведомление из локального диффа.
 *
 * Реализация по умолчанию — лог (см. LogPushSender); каскад
 * FCM → HMS → RuStore (universal-эндпоинт) подключается конфигом,
 * когда появятся ключи провайдеров.
 */
public interface PushSender {

    /**
     * @param tokens  все токены устройства пользователя (может быть пуст — пуша нет)
     * @param payload wake-hint, ≤4 КБ
     */
    void send(User user, List<PushToken> tokens, JsonNode payload);
}

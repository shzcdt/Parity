package com.parity.service.sync;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.parity.service.sync.SyncMergeRules.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Юнит-тесты чистых конфликтных правил push-пайплайна (подфаза 2b).
 * Без Spring и БД: карты «данные-в-данные», как в SyncMergeRules.
 */
class SyncMergeTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 30);
    private static final LocalTime TEN = LocalTime.of(10, 0);
    private static final Instant TOMBSTONED_AT = Instant.parse("2026-11-30T12:00:00Z");

    // --- события: per-field merge (PROJECT.md §9) ---

    @Test
    void perFieldMergeKeepsForeignFieldEdits() {
        // Клиент A уже применился на сервере (снимок содержит его правку location),
        // клиент B меняет другое поле (title) → правки обоих сосуществуют.
        Map<String, Object> existing = new LinkedHashMap<>();
        existing.put("title", "Матанализ");
        existing.put("location", "ауд. 305");
        existing.put("start_date", MON);

        Map<String, Object> incoming = Map.of("title", "Матанализ II");

        MergeResult result = mergeEventPerField(existing, incoming, 5L, 5L);

        assertThat(result.incomingWins()).isTrue();
        assertThat(result.conflict()).isFalse(); // base не отставал → обычный applied
        assertThat(result.merged().get("title")).isEqualTo("Матанализ II"); // поле B
        assertThat(result.merged().get("location")).isEqualTo("ауд. 305");  // поле A живо
        assertThat(result.merged().get("start_date")).isEqualTo(MON);
    }

    @Test
    void perFieldMergeCollisionResolvedByServerCommitOrder() {
        // Одно поле, серверная строка ушла вперёд (клиент отстал): op коммитится позже → его значение победит,
        // но факт конфликта помечается (applied_conflict).
        Map<String, Object> existing = Map.of("title", "Серверное название");
        Map<String, Object> incoming = Map.of("title", "Клиентское название");

        MergeResult result = mergeEventPerField(existing, incoming, 7L, 5L);

        assertThat(result.incomingWins()).isTrue();
        assertThat(result.conflict()).isTrue();
        assertThat(result.merged().get("title")).isEqualTo("Клиентское название");
    }

    @Test
    void perFieldMergeAppliesExplicitNull() {
        // Явный null в diff = «очистить поле» (отличать от отсутствующего ключа).
        Map<String, Object> existing = new LinkedHashMap<>();
        existing.put("location", "ауд. 305");
        existing.put("title", "Матанализ");

        Map<String, Object> incoming = new LinkedHashMap<>();
        incoming.put("location", null);

        MergeResult result = mergeEventPerField(existing, incoming, 3L, 3L);

        assertThat(result.merged()).containsKey("location");
        assertThat(result.merged().get("location")).isNull();
        assertThat(result.merged().get("title")).isEqualTo("Матанализ");
    }

    @Test
    void perFieldMergeMissingBaseVersionTreatedAsStale() {
        MergeResult result = mergeEventPerField(Map.of("title", "A"), Map.of("title", "B"), 3L, null);
        assertThat(result.conflict()).isTrue();
        assertThat(result.merged().get("title")).isEqualTo("B");
    }

    // --- расписания: row-level LWW (PROJECT.md §9) ---

    @Test
    void scheduleLwwNewerIncomingApplies() {
        Map<String, Object> existing = new LinkedHashMap<>();
        existing.put("name", "Сервер");
        existing.put("color", "#FF0000");

        Map<String, Object> incoming = Map.of("name", "Клиент (свежее)");

        MergeResult result = mergeScheduleLWW(existing, incoming, 5L, 9L, true);

        assertThat(result.incomingWins()).isTrue();
        assertThat(result.conflict()).isFalse();
        assertThat(result.merged().get("name")).isEqualTo("Клиент (свежее)");
        assertThat(result.merged().get("color")).isEqualTo("#FF0000"); // нетронутые поля сервера сохраняются
    }

    @Test
    void scheduleLwwOlderIncomingLoses() {
        // Отставший клиент: серверная строка новее (version 9 > base 5) → LWW оставляет её целиком.
        Map<String, Object> existing = new LinkedHashMap<>();
        existing.put("name", "Сервер");
        existing.put("color", "#FF0000");

        Map<String, Object> incoming = Map.of("name", "Клиент (отстал)");

        MergeResult result = mergeScheduleLWW(existing, incoming, 9L, 5L, true);

        assertThat(result.incomingWins()).isFalse();
        assertThat(result.conflict()).isTrue();
        assertThat(result.merged()).isEqualTo(existing); // строка не изменилась
        assertThat(result.merged().get("name")).isEqualTo("Сервер");
    }

    @Test
    void scheduleLwwTieBrokenByServerCommitOrderFlag() {
        Map<String, Object> existing = Map.of("name", "Сервер");
        Map<String, Object> incoming = Map.of("name", "Клиент");

        // Версии равны: серверный порядок коммитов решает в пользу op, который коммитится сейчас.
        MergeResult incomingWins = mergeScheduleLWW(existing, incoming, 5L, 5L, true);
        assertThat(incomingWins.incomingWins()).isTrue();
        assertThat(incomingWins.merged().get("name")).isEqualTo("Клиент");

        // Без тай-брейка коммит-порядком ничья трактуется в пользу серверной строки.
        MergeResult existingWins = mergeScheduleLWW(existing, incoming, 5L, 5L, false);
        assertThat(existingWins.incomingWins()).isFalse();
        assertThat(existingWins.merged().get("name")).isEqualTo("Сервер");
    }

    // --- tombstone сильнее edit (PROJECT.md §9) ---

    @Test
    void deleteLivesOverFreshEdit() {
        // DELETE «старым» op поверх свежей правки: tombstone ещё не стоит → удаление применяется.
        assertThat(tombstoneWins(null, OP_DELETE)).isFalse();
    }

    @Test
    void editOverTombstoneIsSkipped() {
        // UPDATE поверх tombstone → skipped_by_tombstone.
        assertThat(tombstoneWins(TOMBSTONED_AT, OP_UPDATE)).isTrue();
        // Живая строка: edit применяется.
        assertThat(tombstoneWins(null, OP_UPDATE)).isFalse();
    }

    @Test
    void deleteOverTombstoneIsIdempotent() {
        // Повторный DELETE поверх tombstone — идемпотентный повтор, tombstone не «побеждает сам себя».
        assertThat(tombstoneWins(TOMBSTONED_AT, OP_DELETE)).isFalse();
    }

    // --- идемпотентность CREATE / DELETE (PROJECT.md §9) ---

    @Test
    void createWithExistingUidKeepsCanonicalServerRow() {
        // CREATE с существующим uid = applied: данные клиента игнорируются, строка не вставляется.
        CreateDecision decision = resolveCreate(true);
        assertThat(decision.status()).isEqualTo(APPLIED);
        assertThat(decision.insertNewRow()).isFalse();
    }

    @Test
    void createWithNewUidInserts() {
        CreateDecision decision = resolveCreate(false);
        assertThat(decision.status()).isEqualTo(APPLIED);
        assertThat(decision.insertNewRow()).isTrue();
    }

    @Test
    void deleteOfMissingRowIsSkipped() {
        DeleteDecision decision = resolveDelete(false);
        assertThat(decision.status()).isEqualTo(SKIPPED);
        assertThat(decision.applyTombstone()).isFalse();
    }

    @Test
    void deleteOfExistingRowAppliesTombstone() {
        DeleteDecision decision = resolveDelete(true);
        assertThat(decision.status()).isEqualTo(APPLIED);
        assertThat(decision.applyTombstone()).isTrue();
    }
}

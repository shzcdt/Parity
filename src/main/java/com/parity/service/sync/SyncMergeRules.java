package com.parity.service.sync;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Чистые конфликтные правила push-пайплайна (PROJECT.md §9): без Spring и репозиториев,
 * только данные-в-данные — покрываются юнит-тестами {@code SyncMergeTest}.
 *
 * <p>Единицы данных — карты полей с snake_case-ключами, совпадающими с форматом ops
 * (см. javadoc {@link SyncPushService}). Значения уже декодированы в типы домена
 * (String / Boolean / LocalDate / LocalTime / enum); {@code null} = «очистить поле».
 * Карта {@code existing} — снимок текущей серверной строки; {@code incoming} —
 * diff клиента (только изменённые им поля).</p>
 *
 * <p>Ключевой принцип: серверного порядка коммитов. Op клиента коммитится <b>сейчас</b>,
 * позже любой записи, уже лежащей в строке, — поэтому в per-field merge поля входящего op
 * побеждают коллизии. Отсталость клиента (baseVersion &lt; version) не отменяет применение —
 * она только помечает результат флагом {@code conflict} (статус {@code applied_conflict}),
 * чтобы клиент мог показать факт разрешения конфликта.</p>
 */
public final class SyncMergeRules {

    /** Статусы AppliedOp (контракт SyncPushService). */
    public static final String APPLIED = "applied";
    public static final String APPLIED_CONFLICT = "applied_conflict";
    public static final String SKIPPED = "skipped";
    public static final String SKIPPED_BY_TOMBSTONE = "skipped_by_tombstone";
    public static final String REJECTED = "rejected";

    /** opType-константы формата ops. */
    public static final String OP_CREATE = "CREATE";
    public static final String OP_UPDATE = "UPDATE";
    public static final String OP_DELETE = "DELETE";

    private SyncMergeRules() {
    }

    /** Результат слияния: merged-поля для записи в строку + флаги исхода. */
    public record MergeResult(Map<String, Object> merged, boolean conflict, boolean incomingWins) {
    }

    /**
     * События — per-field merge (PROJECT.md §9): поля входящего op (более поздний коммит)
     * накладываются на серверный снимок и побеждают коллизии; поля, которые op не трогал,
     * остаются серверными (правка другого клиента сохраняется). Отсталая baseVersion
     * даёт {@code conflict=true} (статус applied_conflict), но не отменяет применение.
     */
    public static MergeResult mergeEventPerField(Map<String, Object> existing,
                                                 Map<String, Object> incomingChangedFields,
                                                 long existingVersion,
                                                 Long incomingBaseVersion) {
        Map<String, Object> merged = new LinkedHashMap<>(existing);
        merged.putAll(incomingChangedFields);
        return new MergeResult(merged, isStale(incomingBaseVersion, existingVersion), true);
    }

    /**
     * Расписания — row-level LWW (PROJECT.md §9): побеждает более новая сторона целиком.
     * baseVersion входящего op сравнивается с версией серверной строки; при равенстве
     * тай-брейк задаёт {@code serverCommitOrderDecides} (op коммитится позже → побеждает).
     * Если входящий op проиграл — merged = серверная строка без изменений
     * (push при этом «трогает» строку, чтобы каноническое состояние ушло клиенту через pull).
     */
    public static MergeResult mergeScheduleLWW(Map<String, Object> existing,
                                               Map<String, Object> incomingChangedFields,
                                               long existingVersion,
                                               Long incomingBaseVersion,
                                               boolean serverCommitOrderDecides) {
        boolean incomingWins = incomingWinsLWW(incomingBaseVersion, existingVersion, serverCommitOrderDecides);
        if (incomingWins) {
            Map<String, Object> merged = new LinkedHashMap<>(existing);
            merged.putAll(incomingChangedFields);
            return new MergeResult(merged, false, true);
        }
        return new MergeResult(new LinkedHashMap<>(existing), true, false);
    }

    /**
     * Tombstone сильнее edit (PROJECT.md §9): UPDATE поверх удалённой строки игнорируется
     * (клиент получит статус skipped_by_tombstone). DELETE поверх tombstone — идемпотентный
     * повтор (tombstone не «побеждает сам себя»), CREATE разбирается отдельно правилом
     * «CREATE с существующим uid = applied с канонической строкой».
     */
    public static boolean tombstoneWins(Instant existingDeletedAt, String incomingOpType) {
        return existingDeletedAt != null && OP_UPDATE.equals(incomingOpType);
    }

    /** Идемпотентность CREATE (§9 «create с существующим id = applied»): существующий uid → каноническая серверная строка, данные клиента игнорируются. */
    public record CreateDecision(String status, boolean insertNewRow) {
    }

    public static CreateDecision resolveCreate(boolean rowExists) {
        return rowExists
                ? new CreateDecision(APPLIED, false)
                : new CreateDecision(APPLIED, true);
    }

    /** Идемпотентность DELETE (§9 «delete несуществующего = skipped»). */
    public record DeleteDecision(String status, boolean applyTombstone) {
    }

    public static DeleteDecision resolveDelete(boolean rowExists) {
        return rowExists
                ? new DeleteDecision(APPLIED, true)
                : new DeleteDecision(SKIPPED, false);
    }

    /** Отставший клиент: база не совпадает с текущей версией строки (null = версия не передана → трактуем как отставшую). */
    private static boolean isStale(Long incomingBaseVersion, long existingVersion) {
        return incomingBaseVersion == null || incomingBaseVersion < existingVersion;
    }

    private static boolean incomingWinsLWW(Long base, long existingVersion, boolean serverCommitOrderDecides) {
        if (base == null) {
            return false;
        }
        if (base > existingVersion) {
            return true;
        }
        if (base < existingVersion) {
            return false;
        }
        return serverCommitOrderDecides;
    }
}

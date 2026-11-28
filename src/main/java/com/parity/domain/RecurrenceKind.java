package com.parity.domain;

public enum RecurrenceKind {
    /** Одиночное событие (не серия). */
    NONE,
    /** Каждый день. */
    DAILY,
    /** Пн–Пт. */
    WEEKDAYS,
    /** Раз в N дней (N = INTERVAL в rrule). */
    EVERY_N_DAYS,
    /** Определённые дни недели раз в N недель (чёт/нечёт — частный случай N=2). */
    DAYS_EVERY_N_WEEKS,
    /** Импортированное правило, не выражаемое нашими типами; редактировать структуру нельзя. */
    CUSTOM
}

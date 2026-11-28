package com.parity.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.util.Map;

/**
 * DTO правки/отмены отдельных экземпляров серий.
 *
 * changes — карта «поле → значение»: ключ отсутствует = не менять;
 * значение null = очистить (строковые поля; для дат/времён запрещено).
 * Допустимые ключи: title, startDate ("yyyy-MM-dd"), startTime ("HH:mm"),
 * endDate, endTime, location, color; для THIS_AND_FUTURE на первом
 * экземпляре дополнительно seriesEndDate.
 */
public interface EventEditDtos {

    record OccurrenceEditRequest(
            @NotBlank String scope,
            @NotNull Map<String, Object> changes) {
    }

    /**
     * Статусы: EXCEPTION_APPLIED / EXCEPTION_REMOVED / SERIES_UPDATED → eventId;
     * SERIES_SPLIT → headEventId + tailEventId; остальные поля null.
     */
    record OccurrenceEditResponse(
            String status,
            Long eventId,
            Long headEventId,
            Long tailEventId,
            LocalDate occurrenceDate) {
    }

    record CancelResponse(
            String status,
            Long eventId,
            LocalDate occurrenceDate) {
    }
}

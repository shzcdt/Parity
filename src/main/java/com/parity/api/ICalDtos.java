package com.parity.api;

import java.util.List;

public interface ICalDtos {

    record PreviewReport(String uid, String summary, String status, String reason) {
    }

    record PreviewResponse(int okCount, int customCount, int skippedCount,
                           List<PreviewReport> reports, List<String> warnings) {
    }

    record ConfirmReport(String uid, String title, String status, String reason) {
    }

    record ConfirmResponse(int createdCount, int skippedCount, int exceptionCount,
                           List<ConfirmReport> reports, List<String> warnings) {
    }
}

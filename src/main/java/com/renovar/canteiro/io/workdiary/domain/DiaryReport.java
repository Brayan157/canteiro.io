package com.renovar.canteiro.io.workdiary.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/** Relatório do período já emitido. O sha256 é o do arquivo entregue. */
public record DiaryReport(UUID id, UUID workId, String code, String companyName, String workName, LocalDate from,
                          LocalDate through, boolean filtered, int sizeBytes, String sha256, UUID issuedBy, Instant issuedAt) {

    /** Fatos do período usados na emissão, sem nomes de funcionários. */
    public record Source(String companyName, String companyDocument, String workName, String workReference, ZoneId zone,
                         List<Day> days, List<Occurrence> occurrences, List<Photo> photos) {
        public Source {
            days = List.copyOf(days);
            occurrences = List.copyOf(occurrences);
            photos = List.copyOf(photos);
        }
    }

    public record Day(UUID diaryId, LocalDate date, boolean closed, Instant recordedAt, Instant deviceRecordedAt,
                      List<WorkDiary.WeatherCondition> weather, String noExecutionReason, int activities, int workers,
                      int corrections, int reopenings) {
        public Day {
            weather = List.copyOf(weather);
        }
    }

    public record Occurrence(UUID diaryId, LocalDate date, UUID id, String description, String delayReason, Instant startsAt,
                             Instant endsAt, Instant stoppedAt, Instant resumedAt, Instant crewDepartedAt,
                             WorkDiary.Classification classification, Instant firstRecordedAt) {
        public WorkDiary.Responsibility responsibility() {
            return classification == null ? null : classification.responsibility();
        }
    }

    public record Photo(UUID id, UUID diaryId, UUID occurrenceId, int sizeBytes, String sha256, Instant uploadedAt,
                        Instant deviceCapturedAt) {
    }
}

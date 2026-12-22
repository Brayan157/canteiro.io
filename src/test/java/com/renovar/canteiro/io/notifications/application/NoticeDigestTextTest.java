package com.renovar.canteiro.io.notifications.application;

import com.renovar.canteiro.io.notifications.domain.Deadline;
import com.renovar.canteiro.io.notifications.domain.NoticeKind;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class NoticeDigestTextTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 22);

    @Test
    void neverIdentifiesTheEmployeeOrTheExamOfAHealthDocument() {
        var email = NoticeDigestText.email("rh@example.test", List.of(
                item(NoticeKind.ASO_EXPIRY, TODAY.plusDays(7), "Maria Souza", null),
                item(NoticeKind.EXAM_EXPIRY, TODAY.minusDays(1), "Maria Souza", "Audiometria")), TODAY, "https://app.example.test");

        assertThat(email.subject()).isEqualTo("Canteiro.io - 2 avisos para hoje");
        assertThat(email.content()).contains("Documento de funcionário vence em 29/12/2026 (em 7 dias)",
                        "Documento de funcionário venceu em 21/12/2026 (ontem)", "https://app.example.test")
                .doesNotContain("Maria", "Audiometria", "ASO", "exame", "Exame");
    }

    @Test
    void writesOneLinePerNoticeAndSkipsEmptyTopics() {
        var email = NoticeDigestText.email("dono@example.test", List.of(
                item(NoticeKind.PROBATION_END, TODAY.plusDays(1), "João\r\nLima", null)), TODAY, "");

        assertThat(email.subject()).isEqualTo("Canteiro.io - 1 aviso para hoje");
        assertThat(email.content()).contains("- João Lima: a experiência termina em 23/12/2026 (amanhã)\n")
                .doesNotContain("Contas a pagar", "Férias");
    }

    @Test
    void longNamesAndManyItemsStillFitTheEmailLimit() {
        var many = Arrays.stream(NoticeKind.values()).flatMap(kind -> IntStream.range(0, 300)
                .mapToObj(i -> item(kind, TODAY.plusDays(i % 30), "N".repeat(255), "D".repeat(160)))).toList();

        var email = NoticeDigestText.email("dono@example.test", many, TODAY, "https://app.example.test");

        assertThat(email.content()).contains("- e mais 290 no sistema").contains("N…").hasSizeLessThanOrEqualTo(10_000);
    }

    private static Deadline item(NoticeKind kind, LocalDate dueOn, String subject, String detail) {
        return new Deadline(kind, UUID.randomUUID(), dueOn, UUID.randomUUID(), subject, detail, null);
    }
}

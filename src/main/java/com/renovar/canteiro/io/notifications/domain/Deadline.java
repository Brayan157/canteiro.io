package com.renovar.canteiro.io.notifications.domain;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Prazo ainda em aberto na origem.
 *
 * @param targetId      registro que a tela abre: o funcionário ou o título
 * @param subject       nome do funcionário, fornecedor ou cliente
 * @param detail        nome do curso ou exame, ou referência da conta
 * @param subjectUserId usuário do próprio funcionário, que não recebe aviso de gestão sobre si
 */
public record Deadline(NoticeKind kind, UUID sourceId, LocalDate dueOn, UUID targetId, String subject, String detail,
                       UUID subjectUserId) {
}

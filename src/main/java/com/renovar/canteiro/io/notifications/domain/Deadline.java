package com.renovar.canteiro.io.notifications.domain;

import com.renovar.canteiro.io.governance.domain.AuditModule;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Prazo ainda em aberto na origem.
 *
 * @param targetId      registro que a tela abre: funcionário, título, pedido, obra, medição ou cobrança
 * @param subject       nome do funcionário, fornecedor, cliente, obra ou medição, ou de quem fez o pedido
 * @param detail        nome do curso ou exame, referência, ou área do pedido
 * @param subjectUserId quem não recebe este aviso: o próprio funcionário ou quem fez o pedido
 * @param contractId    contrato da cobrança, necessário para abrir a tela dela
 * @param approval      o que o pedido exige de quem decide; nulo nos demais avisos
 */
public record Deadline(NoticeKind kind, UUID sourceId, LocalDate dueOn, UUID targetId, String subject, String detail,
                       UUID subjectUserId, UUID contractId, Approval approval) {

    /** @param workId obra do pedido do Diário, onde a pessoa também precisa de liberação */
    public record Approval(AuditModule module, UUID workId) { }

    public Deadline(NoticeKind kind, UUID sourceId, LocalDate dueOn, UUID targetId, String subject, String detail,
                    UUID subjectUserId) {
        this(kind, sourceId, dueOn, targetId, subject, detail, subjectUserId, null, null);
    }
}

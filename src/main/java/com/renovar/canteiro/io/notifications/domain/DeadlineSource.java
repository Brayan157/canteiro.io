package com.renovar.canteiro.io.notifications.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Lê da origem os prazos em aberto. O que foi pago, renovado, corrigido ou encerrado não aparece. */
public interface DeadlineSource {
    List<Deadline> open(UUID companyId, Set<NoticeTopic> topics, LocalDate today);
}

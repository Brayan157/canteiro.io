package com.renovar.canteiro.io.notifications.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface UserNoticeRepository {
    record Recipient(UUID userId, String email) { }

    List<UUID> activeCompanies();

    List<Recipient> activeUsers(UUID companyId);

    /** Falso quando a geração do dia já foi registrada. */
    boolean startRun(UUID companyId, LocalDate runOn, Instant now);

    void add(UUID companyId, UUID userId, Deadline deadline, int milestoneDays, Instant now);

    /** Do mais recente para o mais antigo. */
    List<UserNotice> list(UUID companyId, UUID userId);

    void markRead(UUID companyId, UUID userId, Collection<UUID> ids, Instant now);

    /** Avisos ainda fora de um resumo, travados até o fim da transação. */
    Set<UUID> claimForDigest(UUID companyId, UUID userId);

    void markDigested(UUID companyId, UUID userId, Collection<UUID> ids, Collection<UUID> emailed, Instant now);

    Set<NoticeTopic> mutedTopics(UUID companyId, UUID userId);

    void savePreference(UUID companyId, UUID userId, NoticeTopic topic, boolean emailEnabled, Instant now);
}

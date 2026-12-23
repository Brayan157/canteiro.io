package com.renovar.canteiro.io.notifications.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.governance.application.ApprovalAudienceService;
import com.renovar.canteiro.io.notifications.domain.Deadline;
import com.renovar.canteiro.io.notifications.domain.DeadlineSource;
import com.renovar.canteiro.io.notifications.domain.NoticeKind;
import com.renovar.canteiro.io.notifications.domain.NoticeTopic;
import com.renovar.canteiro.io.notifications.domain.UserNotice;
import com.renovar.canteiro.io.notifications.domain.UserNoticeRepository;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Sininho: os avisos da própria pessoa, sempre filtrados pela permissão e pela situação atuais. */
@Service
@RequiredArgsConstructor
public class UserNoticeService {
    private final UserNoticeRepository notices;
    private final DeadlineSource deadlines;
    private final AccessAuthorizationService authorization;
    private final ApprovalAudienceService approvals;
    private final TenantContextHolder tenants;
    private final BusinessCalendar calendar;
    private final UserNoticeProperties properties;
    private final Clock clock;

    public record VisibleNotice(UserNotice notice, Deadline deadline) { }

    public record Inbox(boolean enabled, LocalDate asOf, int unread, int total, List<VisibleNotice> items) { }

    public record Preference(NoticeTopic topic, boolean emailEnabled) { }

    private record Occurrence(NoticeKind kind, UUID sourceId, LocalDate dueOn) { }

    @Transactional(readOnly = true)
    public Inbox inbox(int offset, int limit) {
        var tenant = tenants.requireCurrentTenant();
        LocalDate today = calendar.today(tenant.companyId());
        if (!properties.enabledFor(tenant.companyId())) {
            return new Inbox(false, today, 0, 0, List.of());
        }
        var visible = visible(tenant.companyId(), tenant.userId(), today);
        int unread = (int) visible.stream().filter(item -> item.notice().readAt() == null).count();
        return new Inbox(true, today, unread, visible.size(), visible.stream().skip(offset).limit(limit).toList());
    }

    /** Ler não resolve a pendência. Aviso de outra pessoa, ou que ela não pode mais ver, responde como inexistente. */
    @Transactional
    public void markRead(UUID noticeId) {
        var tenant = tenants.requireCurrentTenant();
        if (visibleIds().stream().noneMatch(noticeId::equals)) {
            throw new TenantResourceNotFoundException("Notice");
        }
        notices.markRead(tenant.companyId(), tenant.userId(), List.of(noticeId), clock.instant());
    }

    @Transactional
    public void markAllRead() {
        var tenant = tenants.requireCurrentTenant();
        notices.markRead(tenant.companyId(), tenant.userId(), visibleIds(), clock.instant());
    }

    @Transactional(readOnly = true)
    public List<Preference> preferences() {
        var tenant = tenants.requireCurrentTenant();
        var muted = notices.mutedTopics(tenant.companyId(), tenant.userId());
        return allowedTopics(tenant.companyId(), tenant.userId()).stream()
                .map(topic -> new Preference(topic, !muted.contains(topic))).toList();
    }

    @Transactional
    public Preference savePreference(NoticeTopic topic, boolean emailEnabled) {
        var tenant = tenants.requireCurrentTenant();
        if (!allowedTopics(tenant.companyId(), tenant.userId()).contains(topic)) {
            throw new AccessDeniedException("Você não tem permissão para receber este assunto.");
        }
        notices.savePreference(tenant.companyId(), tenant.userId(), topic, emailEnabled, clock.instant());
        return new Preference(topic, emailEnabled);
    }

    /** Assuntos que os papéis atuais da pessoa permitem, sem depender de sessão. */
    Set<NoticeTopic> allowedTopics(UUID companyId, UUID userId) {
        return Arrays.stream(NoticeTopic.values())
                .filter(topic -> topic.permissions().stream().allMatch(permission ->
                        authorization.userHasPermission(companyId, userId, permission.module(), permission.action())))
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(NoticeTopic.class)));
    }

    Audience audience(UUID companyId, UUID userId) {
        return new Audience(companyId, userId, allowedTopics(companyId, userId));
    }

    /** O que uma pessoa pode receber agora. Vive só durante uma geração ou consulta. */
    final class Audience {
        private final UUID companyId;
        private final UUID userId;
        private final Set<NoticeTopic> topics;
        private final Map<Deadline.Approval, Boolean> approvable = new HashMap<>();

        private Audience(UUID companyId, UUID userId, Set<NoticeTopic> topics) {
            this.companyId = companyId;
            this.userId = userId;
            this.topics = topics;
        }

        Set<NoticeTopic> topics() {
            return topics;
        }

        boolean canReceive(Deadline deadline) {
            return topics.contains(deadline.kind().topic()) && !userId.equals(deadline.subjectUserId())
                    && (deadline.approval() == null || approvable.computeIfAbsent(deadline.approval(), approval ->
                            approvals.canApprove(companyId, userId, approval.module(), approval.workId())));
        }
    }

    /** Um item por prazo: o aviso mais recente substitui os de antecedência maior. */
    List<VisibleNotice> visible(UUID companyId, UUID userId, LocalDate today) {
        var audience = audience(companyId, userId);
        if (audience.topics().isEmpty()) {
            return List.of();
        }
        Map<Occurrence, Deadline> open = deadlines.open(companyId, audience.topics(), today).stream()
                .filter(audience::canReceive)
                .collect(Collectors.toMap(item -> new Occurrence(item.kind(), item.sourceId(), item.dueOn()),
                        Function.identity(), (first, repeated) -> first));
        Set<Occurrence> shown = new HashSet<>();
        return notices.list(companyId, userId).stream()
                .filter(notice -> {
                    var occurrence = new Occurrence(notice.kind(), notice.sourceId(), notice.dueOn());
                    return open.containsKey(occurrence) && shown.add(occurrence);
                })
                .map(notice -> new VisibleNotice(notice,
                        open.get(new Occurrence(notice.kind(), notice.sourceId(), notice.dueOn()))))
                .toList();
    }

    private Collection<UUID> visibleIds() {
        var tenant = tenants.requireCurrentTenant();
        if (!properties.enabledFor(tenant.companyId())) {
            return List.of();
        }
        return visible(tenant.companyId(), tenant.userId(), calendar.today(tenant.companyId())).stream()
                .map(item -> item.notice().id()).toList();
    }
}

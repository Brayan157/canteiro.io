package com.renovar.canteiro.io.governance.application.undo;

import com.renovar.canteiro.io.governance.domain.AuditEvent;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Guarda a cópia cifrada de cada alteração reversível e liga o evento do Desfazer ao evento original. */
@Component
@RequiredArgsConstructor
public class AuditUndoCapture {
    public static final String UNDO_OF = "undoOfEventId";
    public static final String REASON = "undoReason";

    private final AuditUndoStore store;
    private final AuditUndoCipher cipher;
    private final Clock clock;
    private final EntityManager entityManager;
    private final ThreadLocal<Origin> current = new ThreadLocal<>();

    @Value("${audit.undo.retention-days:90}")
    private int retentionDays;

    private record Origin(UUID eventId, String reason) { }

    /** Tudo que for gravado dentro da ação conta como o Desfazer do evento informado. */
    <T> T undoing(UUID eventId, String reason, Supplier<T> action) {
        current.set(new Origin(eventId, reason));
        try {
            return action.get();
        } finally {
            current.remove();
        }
    }

    void linkRequest(UUID companyId, UUID eventId, UUID changeRequestId, Map<String, Object> currentState) {
        entityManager.flush();
        store.linkRequest(eventId, changeRequestId, cipher.encrypt(companyId, eventId, "request", currentState));
    }

    public Map<String, Object> linkedMetadata(UUID companyId, Map<String, Object> metadata) {
        Origin origin = current.get();
        Map<String, Object> linked = new LinkedHashMap<>(metadata);
        if (origin != null) {
            linked.put(UNDO_OF, origin.eventId().toString());
            linked.put(REASON, origin.reason());
        } else if (metadata.get("changeRequestId") instanceof String request) {
            store.findByRequest(companyId, UUID.fromString(request))
                    .ifPresent(snapshot -> {
                        linked.put(UNDO_OF, snapshot.eventId().toString());
                        linked.put(REASON, snapshot.requestReason());
                    });
        }
        return linked;
    }

    public void capture(AuditEvent event, Map<String, Object> before, Map<String, Object> after) {
        // As tabelas referenciam o evento, que o JPA ainda pode não ter enviado ao banco.
        entityManager.flush();
        if (!before.equals(after)) {
            var now = clock.instant();
            store.insert(event.getId(), event.getCompanyId(), event.getEntityType(), event.getEntityId(),
                    cipher.encrypt(event.getCompanyId(), event.getId(), "before", before),
                    cipher.encrypt(event.getCompanyId(), event.getId(), "after", after),
                    now, now.plus(Duration.ofDays(retentionDays)));
        }
        if (event.getMetadata().values().get(UNDO_OF) instanceof String original) {
            store.markUndone(UUID.fromString(original), event.getId());
        }
    }
}

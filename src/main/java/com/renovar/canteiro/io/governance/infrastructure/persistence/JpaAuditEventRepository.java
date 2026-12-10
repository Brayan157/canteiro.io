package com.renovar.canteiro.io.governance.infrastructure.persistence;

import com.renovar.canteiro.io.governance.domain.AuditEvent;
import com.renovar.canteiro.io.governance.domain.AuditEventRepository;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JpaAuditEventRepository implements AuditEventRepository {

    private final AuditEventJpaRepository auditEventJpaRepository;
    private final AuditEventPersistenceMapper auditEventPersistenceMapper;

    @Override
    public AuditEvent append(AuditEvent auditEvent) {
        if (auditEvent.getId() != null) {
            throw new IllegalStateException("Os registros de auditoria não podem ser alterados.");
        }
        return auditEventPersistenceMapper.toDomain(
                auditEventJpaRepository.save(auditEventPersistenceMapper.toJpaEntity(auditEvent))
        );
    }

    @Override
    public Optional<AuditEvent> findByIdAndCompanyId(UUID auditEventId, UUID companyId) {
        return auditEventJpaRepository.findByIdAndCompanyId(auditEventId, companyId)
                .map(auditEventPersistenceMapper::toDomain);
    }

    @Override
    public Page<AuditEvent> findByCompanyId(UUID companyId, Pageable pageable) {
        return auditEventJpaRepository.findByCompanyIdAndModuleNot(companyId, AuditModule.WORK_DIARY, pageable)
                .map(auditEventPersistenceMapper::toDomain);
    }

    @Override
    public Page<AuditEvent> findByCompanyId(UUID companyId, com.renovar.canteiro.io.governance.domain.AuditEventFilter filter, Pageable pageable) {
        org.springframework.data.jpa.domain.Specification<AuditEventJpaEntity> spec = (root, query, cb) -> {
            java.util.List<jakarta.persistence.criteria.Predicate> where = new java.util.ArrayList<>();
            where.add(cb.equal(root.get("companyId"), companyId));
            where.add(cb.notEqual(root.get("module"), AuditModule.WORK_DIARY));
            if (filter.actorUserId() != null) where.add(cb.equal(root.get("actorUserId"), filter.actorUserId()));
            if (filter.module() != null) where.add(cb.equal(root.get("module"), filter.module()));
            if (filter.action() != null) where.add(cb.equal(root.get("action"), filter.action()));
            if (filter.entityType() != null) where.add(cb.equal(root.get("entityType"), filter.entityType()));
            if (filter.entityId() != null) where.add(cb.equal(root.get("entityId"), filter.entityId()));
            if (filter.from() != null) where.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), filter.from()));
            if (filter.to() != null) where.add(cb.lessThan(root.get("occurredAt"), filter.to()));
            return cb.and(where.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
        return auditEventJpaRepository.findAll(spec, pageable).map(auditEventPersistenceMapper::toDomain);
    }
}

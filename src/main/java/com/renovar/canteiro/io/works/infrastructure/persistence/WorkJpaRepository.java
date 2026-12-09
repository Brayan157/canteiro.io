package com.renovar.canteiro.io.works.infrastructure.persistence;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Optional;
import java.util.UUID;
interface WorkJpaRepository extends JpaRepository<WorkJpaEntity, UUID>, JpaSpecificationExecutor<WorkJpaEntity> {
    Optional<WorkJpaEntity> findByIdAndCompanyId(UUID id, UUID companyId);

    @Query(value = """
            select exists (
                select 1 from obra
                where company_id = :companyId
                  and id is distinct from cast(:workId as uuid)
                  and lower(btrim(reference)) = lower(:reference)
            )
            """, nativeQuery = true)
    boolean existsReference(@Param("companyId") UUID companyId, @Param("workId") UUID workId, @Param("reference") String reference);
}

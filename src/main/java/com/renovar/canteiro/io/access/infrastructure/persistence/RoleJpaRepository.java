package com.renovar.canteiro.io.access.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.Optional;
import java.util.UUID;

interface RoleJpaRepository extends JpaRepository<RoleJpaEntity, UUID> {

    Optional<RoleJpaEntity> findByIdAndCompanyId(UUID roleId, UUID companyId);

    Page<RoleJpaEntity> findByCompanyId(UUID companyId, Pageable pageable);

    @org.springframework.data.jpa.repository.Query(value = """
            select exists (select 1 from access_role
                           where company_id = :companyId and lower(name) = lower(:name)
                             and id is distinct from cast(:roleId as uuid))
            """, nativeQuery = true)
    boolean existsNameInCompany(@org.springframework.data.repository.query.Param("companyId") UUID companyId,
                                @org.springframework.data.repository.query.Param("name") String name,
                                @org.springframework.data.repository.query.Param("roleId") UUID roleId);
}

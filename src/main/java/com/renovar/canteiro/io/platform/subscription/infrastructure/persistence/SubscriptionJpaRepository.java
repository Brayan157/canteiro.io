package com.renovar.canteiro.io.platform.subscription.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

interface SubscriptionJpaRepository extends JpaRepository<SubscriptionJpaEntity, UUID> {

    List<SubscriptionJpaEntity> findByCompanyIdOrderByCreatedAtDesc(UUID companyId);

    @Query(value = """
            select s.* from subscription s
            where s.status='TRIAL' and s.trial_ends_on<=:today
              and not exists (select from subscription_service_request r where r.company_id=s.company_id
                  and r.subscription_id=s.id and r.request_type='CANCEL')
            order by s.id for update of s skip locked
            """, nativeQuery = true)
    List<SubscriptionJpaEntity> lockExpiredTrials(LocalDate today);
}

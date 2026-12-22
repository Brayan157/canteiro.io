package com.renovar.canteiro.io.measurements.infrastructure.persistence;

/** Shared by the billing command guard and the selectable-origin query. Alias c is a composition. */
public final class MeasurementCompositionEligibilitySql {
    public static final String UNRECONCILED_REDUCTION = """
            exists (
                select 1 from measurement_service source_group
                where source_group.id = c.measurement_service_id and source_group.company_id = c.company_id
                and coalesce((select sum(r.net_amount) from measurement_item_recognition r
                    where r.company_id = c.company_id and r.continuous_service_id = source_group.continuous_service_id
                    and r.active = true and not exists (
                        select 1 from measurement_item_recognition n where n.company_id = r.company_id
                        and n.root_item_id = r.root_item_id and n.version_number > r.version_number)), 0)
                < (select coalesce(sum(p.net_amount), 0) from measurement_contract_composition p
                    join measurement_service pg on pg.id = p.measurement_service_id and pg.company_id = p.company_id
                    where p.company_id = c.company_id and pg.continuous_service_id = source_group.continuous_service_id
                    and not exists (select 1 from measurement_composition_adjustment a
                        where a.company_id = p.company_id and a.composition_id = p.id))
            )
            """;

    /** Origens aceitas da empresa (:company) que ainda têm valor a cobrar. Aliases c, m, v, g, s e allocated. */
    public static final String BILLABLE_ORIGINS = """
            from measurement_contract_composition c
            join measurement m on m.id = c.measurement_id and m.company_id = c.company_id
            join measurement_version v on v.id = c.measurement_version_id
                and v.measurement_id = m.id and v.company_id = c.company_id
            join measurement_service g on g.id = c.measurement_service_id
                and g.measurement_version_id = v.id and g.company_id = c.company_id
            join contract_service s on s.id = c.contract_service_id
                and s.contract_id = c.contract_id and s.company_id = c.company_id
            join lateral (
                select coalesce(sum(b.allocated_amount), 0) as amount,
                    coalesce(sum(coalesce(b.net_billing_gross_amount,b.allocated_amount)),0) as capacity from billing_allocation b
                where b.company_id = c.company_id and b.contract_id = c.contract_id
                and b.contract_service_id = c.contract_service_id
                and b.measurement_contract_composition_id = c.id and b.status = 'ACTIVE'
            ) allocated on true
            where c.company_id = :company
            and v.status = 'ACCEPTED' and m.status <> 'CANCELLED' and s.status <> 'CANCELLED'
            and not exists (select 1 from measurement_composition_adjustment a
                where a.company_id = c.company_id and a.composition_id = c.id)
            and c.net_amount > allocated.capacity and not (
            """ + UNRECONCILED_REDUCTION + ")";

    private MeasurementCompositionEligibilitySql() {
    }
}

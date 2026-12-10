package com.renovar.canteiro.io.receivables.infrastructure.reporting;

import com.renovar.canteiro.io.measurements.infrastructure.persistence.MeasurementCompositionEligibilitySql;

/** Bounded projection equivalent to NetBillingDistribution: discount HALF_UP, residual to the largest weight. */
final class BillingReportServicePositionSql {
    private BillingReportServicePositionSql() { }
    static final String QUERY = """
        with active as (
            select * from billing_allocation where company_id=:company and contract_id=:contract and status='ACTIVE'
        ), discount as (
            -- Rateio do desconto legado da cobrança, igual a ContractDiscountApportionment (HALF_UP; resíduo no maior).
            select billing_installment_id inst,-sum(allocated_amount) amount
            from active where allocation_type='CONTRACT_DISCOUNT' group by billing_installment_id
        ), service_gross as (
            select billing_installment_id inst,contract_service_id sid,sum(allocated_amount) gross
            from active where allocation_type='SERVICE' group by billing_installment_id,contract_service_id
        ), service_raw as (
            select g.inst,g.sid,d.amount,round(g.gross*d.amount/sum(g.gross) over(partition by g.inst),2) raw,
                row_number() over(partition by g.inst order by g.gross desc,g.sid::text collate "C") position
            from service_gross g join discount d on d.inst=g.inst
        ), service_share as (
            select inst,sid,raw+case when position=1 then amount-sum(raw) over(partition by inst) else 0 end share from service_raw
        ), line_raw as (
            select a.id,a.billing_installment_id inst,a.contract_service_id sid,s.share,
                round(a.allocated_amount*s.share/sum(a.allocated_amount) over(partition by a.billing_installment_id,a.contract_service_id),2) raw,
                row_number() over(partition by a.billing_installment_id,a.contract_service_id
                    order by a.allocated_amount desc,a.id::text collate "C") position
            from active a join service_share s on s.inst=a.billing_installment_id and s.sid=a.contract_service_id
            where a.allocation_type='SERVICE'
        ), line_share as (
            select id,raw+case when position=1 then share-sum(raw) over(partition by inst,sid) else 0 end share from line_raw
        ), used as (
            select a.contract_service_id,a.measurement_contract_composition_id,
                sum(coalesce(a.net_billing_gross_amount,a.allocated_amount)) gross,sum(a.allocated_amount-coalesce(l.share,0)) net
            from active a left join line_share l on l.id=a.id
            where a.allocation_type='SERVICE' group by a.contract_service_id,a.measurement_contract_composition_id
        ), totals as (
            select coalesce(sum(allocated_amount),0) net,
                coalesce(sum(case when allocation_type='SERVICE' then coalesce(net_billing_gross_amount,allocated_amount) else 0 end),0) gross,
                coalesce(bool_or(allocation_type not in ('SERVICE','CONTRACT_DISCOUNT')),false)
                    or exists(select 1 from discount d where d.amount<=0 or d.amount>=coalesce(
                        (select sum(g.gross) from service_gross g where g.inst=d.inst),0)) legacy from active
        ), positions as (
            select s.id service_id,('BASE/'||s.id::text) collate "C" key,s.net_amount-coalesce(u.gross,0) weight,
                (ct.status<>'CANCELLED' and not exists(select 1 from measurement_item_contract_service_conversion x
                    where x.company_id=s.company_id and x.contract_id=s.contract_id and x.contract_service_id=s.id)) eligible
            from contract_service s join contract ct on ct.id=s.contract_id and ct.company_id=s.company_id
            left join used u on u.contract_service_id=s.id and u.measurement_contract_composition_id is null
            where s.company_id=:company and s.contract_id=:contract and s.status in ('ACTIVE','COMPLETED')
            union all
            select s.id,('COMPOSITION/'||s.id::text||'/'||c.id::text) collate "C",c.net_amount-coalesce(u.gross,0),
                (ct.status<>'CANCELLED' and v.status='ACCEPTED' and m.status<>'CANCELLED' and not (
        """ + MeasurementCompositionEligibilitySql.UNRECONCILED_REDUCTION + """
                )) from measurement_contract_composition c
            join contract_service s on s.id=c.contract_service_id and s.company_id=c.company_id and s.contract_id=c.contract_id
            join contract ct on ct.id=c.contract_id and ct.company_id=c.company_id
            join measurement_version v on v.id=c.measurement_version_id and v.company_id=c.company_id
            join measurement m on m.id=c.measurement_id and m.company_id=c.company_id
            left join used u on u.contract_service_id=s.id and u.measurement_contract_composition_id=c.id
            where c.company_id=:company and c.contract_id=:contract and s.status in ('ACTIVE','COMPLETED')
                and not exists(select 1 from measurement_composition_adjustment a where a.company_id=c.company_id and a.composition_id=c.id)
        ), weights as (
            select coalesce(sum(weight),0) total,coalesce(min(weight),0) minimum from positions
        ), floors as (
            -- Parte do DESCONTO (bruto − líquido) de cada posição, HALF_UP, como NetBillingDistribution.
            select p.*,w.total-(:net-t.net) discount,
                case when w.total=0 then 0 else round(p.weight*(w.total-(:net-t.net))/nullif(w.total,0),2) end raw
            from positions p cross join weights w cross join totals t
        ), residuals as (
            select f.*,discount-sum(raw) over() residual,
                coalesce(sum(weight-raw) over(order by weight desc,key rows between unbounded preceding and 1 preceding),0) above_up,
                coalesce(sum(raw) over(order by weight desc,key rows between unbounded preceding and 1 preceding),0) above_down
            from floors f
        ), distributed as (
            -- Sobra de centavos no maior peso (empate: menor chave), sem passar do bruto nem ficar negativa.
            select service_id,sum(weight-(raw
                    +least(weight-raw,greatest(residual-above_up,0))
                    -least(raw,greatest(-residual-above_down,0)))) net,
                bool_and(eligible or weight=0) eligible from residuals group by service_id
        ), checks as (
            select not t.legacy and w.minimum>=0 and w.total=:subtotal-t.gross
                and :discount-(t.gross-t.net)>=0 and :net-t.net>=0 and :net-t.net<=w.total valid
            from totals t cross join weights w
        ), issued as (
            select ii.contract_service_id,sum(ii.allocated_amount) amount
            from invoice_item ii join invoice i on i.id=ii.invoice_id and i.company_id=ii.company_id and i.contract_id=ii.contract_id
            join billing_allocation a on a.id=ii.billing_allocation_id and a.company_id=ii.company_id and a.contract_id=ii.contract_id
                and a.contract_service_id is not distinct from ii.contract_service_id
            where ii.company_id=:company and ii.contract_id=:contract and ii.status='REGISTERED' and i.status='REGISTERED' and a.status='ACTIVE'
            group by ii.contract_service_id
        )
        select s.id,s.name,s.description,s.status,
            case when ck.valid and coalesce(d.eligible,s.status<>'CANCELLED') then coalesce(u.net,0)+coalesce(d.net,0) end commercial,
            coalesce(i.amount,0) issued
        from contract_service s cross join checks ck left join distributed d on d.service_id=s.id
        left join (select contract_service_id,sum(net) net from used group by contract_service_id) u on u.contract_service_id=s.id
        left join issued i on i.contract_service_id=s.id
        where s.company_id=:company and s.contract_id=:contract and (cast(:after as uuid) is null or s.id>cast(:after as uuid))
        order by s.id limit :limit
        """;
}

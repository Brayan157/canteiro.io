package com.renovar.canteiro.io.receivables.domain;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class InvoiceServiceCoverageTest {
    final UUID company=UUID.randomUUID(),contract=UUID.randomUUID(),installment=UUID.randomUUID(),service=UUID.randomUUID();
    @Test void completeGroupIncludesEveryBaseAndMeasurementOriginWithoutMergingAnotherCharge(){
        var a=line(installment,null,"40.00");var b=line(installment,UUID.randomUUID(),"60.00");var c=line(UUID.randomUUID(),null,"100.00");
        var groups=InvoiceServiceCoverage.groups(company,contract,List.of(a,b,c),Map.of(a.getId(),money("0"),b.getId(),money("0"),c.getId(),money("0")));
        assertEquals(2,groups.size());
        assertThrows(InvoiceServiceCoverageViolation.class,()->InvoiceServiceCoverage.requireCompleteSelection(groups,Map.of(a.getId(),money("40"))));
        InvoiceServiceCoverage.requireCompleteSelection(groups,Map.of(a.getId(),money("40"),b.getId(),money("60")));
        InvoiceServiceCoverage.requireCompleteSelection(groups,Map.of(c.getId(),money("100")));
        assertEquals(b.getMeasurementContractCompositionId(),groups.stream().flatMap(g->g.origins().stream()).filter(o->o.billingAllocationId().equals(b.getId())).findFirst().orElseThrow().measurementContractCompositionId());
    }
    @Test void legacyPartialIsVisibleAndCannotBeSilentlyCompletedByASecondInvoice(){
        var a=line(installment,null,"100.00");var groups=InvoiceServiceCoverage.groups(company,contract,List.of(a),Map.of(a.getId(),money("40")));
        assertEquals(InvoiceServiceCoverage.State.LEGACY_PARTIAL,groups.getFirst().state());assertEquals(money("40"),groups.getFirst().documentedAmount());
        assertEquals("INVOICE_SERVICE_GROUP_LEGACY_PARTIAL",assertThrows(InvoiceServiceCoverageViolation.class,()->InvoiceServiceCoverage.requireCompleteSelection(groups,Map.of(a.getId(),money("60")))).reason());
    }
    @Test void stableIdentitySurvivesOrderAndTitlesButNotTenantOrChargeAndDoesNotHideChangedMembership(){
        var a=line(installment,null,"100.00");var b=line(installment,null,"20.00");
        var first=InvoiceServiceCoverage.groups(company,contract,List.of(a),Map.of(a.getId(),money("0"))).getFirst();
        var second=InvoiceServiceCoverage.groups(company,contract,List.of(b,a),Map.of(a.getId(),money("0"),b.getId(),money("0"))).getFirst();
        assertEquals(first.id(),second.id());assertEquals(2,second.origins().size());
        var other=line(UUID.randomUUID(),null,"100.00");assertNotEquals(first.id(),InvoiceServiceCoverage.groups(company,contract,List.of(other),Map.of(other.getId(),money("0"))).getFirst().id());
        assertThrows(InvoiceServiceCoverageViolation.class,()->InvoiceServiceCoverage.requireCompleteSelection(List.of(second),Map.of(a.getId(),money("100"))));
    }
    @Test void aWholeAlreadyDocumentedGroupCannotBeSelected(){
        var a=line(installment,null,"100.00");var done=InvoiceServiceCoverage.groups(company,contract,List.of(a),Map.of(a.getId(),money("100")));
        assertEquals(InvoiceServiceCoverage.State.FULLY_DOCUMENTED,done.getFirst().state());
        assertThrows(InvoiceServiceCoverageViolation.class,()->InvoiceServiceCoverage.requireCompleteSelection(done,Map.of(a.getId(),money("100"))));
    }
    @Test void contractDiscountIsApportionedBetweenTheServiceGroupsOfTheCharge(){
        UUID structure=UUID.randomUUID(),finishing=UUID.randomUUID();
        var a=line(installment,structure,null,"500.00");var b=line(installment,finishing,null,"450.00");
        var discount=discount("-50.00");
        var groups=InvoiceServiceCoverage.groups(company,contract,List.of(a,b,discount),
                Map.of(a.getId(),money("0"),b.getId(),money("0"),discount.getId(),money("0")));
        assertEquals(2,groups.size());
        assertEquals(java.util.Set.of(InvoiceServiceCoverage.State.NOT_DOCUMENTED),groups.stream().map(InvoiceServiceCoverage.Group::state).collect(java.util.stream.Collectors.toSet()));
        var byService=groups.stream().collect(java.util.stream.Collectors.toMap(InvoiceServiceCoverage.Group::contractServiceId,g->g));
        assertEquals(money("473.68"),byService.get(structure).amount());
        assertEquals(money("426.32"),byService.get(finishing).amount());
        assertEquals(money("473.68"),byService.get(structure).availableToDocumentAmount());
        InvoiceServiceCoverage.requireCompleteSelection(groups,Map.of(a.getId(),money("473.68")),java.util.Set.of(discount.getId()));
        InvoiceServiceCoverage.requireCompleteSelection(groups,Map.of(a.getId(),money("473.68"),b.getId(),money("426.32")),java.util.Set.of(discount.getId()));
        assertEquals("INVOICE_SERVICE_GROUP_INCOMPLETE",assertThrows(InvoiceServiceCoverageViolation.class,()->
                InvoiceServiceCoverage.requireCompleteSelection(groups,Map.of(a.getId(),money("500.00")),java.util.Set.of(discount.getId()))).reason());
        assertEquals("INVOICE_CONTRACT_DISCOUNT_ALREADY_APPORTIONED",assertThrows(InvoiceServiceCoverageViolation.class,()->
                InvoiceServiceCoverage.requireCompleteSelection(groups,Map.of(a.getId(),money("500.00"),discount.getId(),money("-50.00")),java.util.Set.of(discount.getId()))).reason());
        var afterFirstInvoice=InvoiceServiceCoverage.groups(company,contract,List.of(a,b,discount),
                Map.of(a.getId(),money("473.68"),b.getId(),money("0"),discount.getId(),money("0")));
        var states=afterFirstInvoice.stream().collect(java.util.stream.Collectors.toMap(InvoiceServiceCoverage.Group::contractServiceId,InvoiceServiceCoverage.Group::state));
        assertEquals(InvoiceServiceCoverage.State.FULLY_DOCUMENTED,states.get(structure));
        assertEquals(InvoiceServiceCoverage.State.NOT_DOCUMENTED,states.get(finishing));
    }
    @Test void discountAlreadyDocumentedAsItsOwnHistoricalItemRequiresReview(){
        var a=line(installment,null,"100.00");var discount=discount("-10.00");
        var review=InvoiceServiceCoverage.groups(company,contract,List.of(a,discount),Map.of(a.getId(),money("100"),discount.getId(),money("-10")));
        assertEquals(InvoiceServiceCoverage.State.REVIEW_REQUIRED,review.getFirst().state());
    }
    BillingAllocation line(UUID charge,UUID service,UUID composition,String value){return BillingAllocation.rehydrate(UUID.randomUUID(),company,charge,contract,service,composition,
            BillingAllocationType.SERVICE,money(value),BillingAllocationStatus.ACTIVE,Instant.now(),Instant.now());}
    BillingAllocation discount(String value){return BillingAllocation.rehydrate(UUID.randomUUID(),company,installment,contract,null,null,
            BillingAllocationType.CONTRACT_DISCOUNT,money(value),BillingAllocationStatus.ACTIVE,Instant.now(),Instant.now());}
    BillingAllocation line(UUID charge,UUID composition,String value){return BillingAllocation.rehydrate(UUID.randomUUID(),company,charge,contract,service,composition,
            BillingAllocationType.SERVICE,money(value),BillingAllocationStatus.ACTIVE,Instant.now(),Instant.now());}
    BigDecimal money(String text){return new BigDecimal(text).setScale(2);}
}

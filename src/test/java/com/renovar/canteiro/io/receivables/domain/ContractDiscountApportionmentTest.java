package com.renovar.canteiro.io.receivables.domain;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContractDiscountApportionmentTest {
    final UUID company=UUID.randomUUID(),contract=UUID.randomUUID(),installment=UUID.randomUUID();

    @Test void discountIsSplitProportionallyAndClosesToTheCent(){
        var structure=line(UUID.randomUUID(),"500.00");var finishing=line(UUID.randomUUID(),"450.00");
        var shares=ContractDiscountApportionment.apportion(List.of(structure,finishing,discount("-50.00"))).orElseThrow();
        assertEquals(money("26.32"),shares.get(structure.getId()));
        assertEquals(money("23.68"),shares.get(finishing.getId()));
    }

    @Test void roundingResidualGoesToTheLargestGroup(){
        var small1=line(UUID.fromString("00000000-0000-0000-0000-000000000001"),"1.00");
        var small2=line(UUID.fromString("00000000-0000-0000-0000-000000000002"),"1.00");
        var large=line(UUID.fromString("00000000-0000-0000-0000-000000000003"),"1.01");
        var shares=ContractDiscountApportionment.apportion(List.of(small1,small2,large,discount("-0.10"))).orElseThrow();
        assertEquals(money("0.03"),shares.get(small1.getId()));
        assertEquals(money("0.03"),shares.get(small2.getId()));
        assertEquals(money("0.04"),shares.get(large.getId()));
    }

    @Test void serviceShareIsSplitAgainBetweenItsOriginsAndStillCloses(){
        UUID service=UUID.fromString("00000000-0000-0000-0000-00000000000a");
        var base=line(service,"33.33");var composition=line(service,"66.67");
        var other=line(UUID.fromString("00000000-0000-0000-0000-00000000000b"),"100.00");
        var shares=ContractDiscountApportionment.apportion(List.of(base,composition,other,discount("-33.33"))).orElseThrow();
        assertEquals(money("5.55"),shares.get(base.getId()));
        assertEquals(money("11.11"),shares.get(composition.getId()));
        assertEquals(money("16.67"),shares.get(other.getId()));
    }


    @Test void withoutDiscountEveryShareIsZeroAndInvalidDiscountIsNotApportioned(){
        var a=line(UUID.randomUUID(),"10.00");
        assertEquals(money("0.00"),ContractDiscountApportionment.apportion(List.of(a)).orElseThrow().get(a.getId()));
        assertTrue(ContractDiscountApportionment.apportion(List.of(a,discount("-10.00"))).isEmpty());
        assertTrue(ContractDiscountApportionment.apportion(List.of(discount("-1.00"))).isEmpty());
    }

    BillingAllocation line(UUID service,String value){return BillingAllocation.rehydrate(UUID.randomUUID(),company,installment,contract,service,null,
            BillingAllocationType.SERVICE,money(value),BillingAllocationStatus.ACTIVE,Instant.now(),Instant.now());}
    BillingAllocation discount(String value){return BillingAllocation.rehydrate(UUID.randomUUID(),company,installment,contract,null,null,
            BillingAllocationType.CONTRACT_DISCOUNT,money(value),BillingAllocationStatus.ACTIVE,Instant.now(),Instant.now());}
    BigDecimal money(String text){return new BigDecimal(text).setScale(2);}
}

package com.renovar.canteiro.io.payables;

import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.payables.PayableCatalogApiIntegrationTest.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.renovar.canteiro.io.payables.PayableApiIntegrationTest.PAYABLES;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@AutoConfigureMockMvc
class Pre3SettlementLoadIntegrationTest extends AbstractPostgresIntegrationTest {
    @Autowired
    private AutowireCapableBeanFactory factory;

    private record Account(Actor admin, Actor reader, Actor cashier, String path) {}

    @Test
    void isolatesConcurrentPaymentsAndReversals() throws Exception {
        // Reuse package-level fixtures without inheriting unrelated JUnit tests.
        var api = factory.createBean(PayableApiIntegrationTest.class);
        var accounts = new ArrayList<Account>();
        for (int i = 0; i < 4; i++) {
            var admin = api.owner();
            var reader = api.actor(admin.company(), Map.of(AccessModule.PAYABLES, List.of(AccessAction.READ)));
            var cashier = api.actor(admin.company(), Map.of(AccessModule.PAYABLES,
                    List.of(AccessAction.READ, AccessAction.CREATE_DIRECT)));
            var id = api.call(admin, post(PAYABLES), api.body("COMPANY"), 201).at("/payables/0/id").asText();
            accounts.add(new Account(admin, reader, cashier, PAYABLES + "/" + id));
        }
        // Same operation key across companies, repeated concurrently inside each company.
        var payment = Map.of("operationId", UUID.randomUUID(), "amount", "25.00",
                "paidOn", "2025-01-01", "paymentMethod", "PIX");
        var payments = new ArrayList<Callable<Integer>>();
        for (int i = 0; i < accounts.size(); i++) {
            var a = accounts.get(i);
            var foreign = accounts.get((i + 1) % accounts.size()).admin();
            var url = a.path() + "/settlements";
            payments.add(() -> api.code(a.cashier(), post(url), payment));
            payments.add(() -> api.code(a.cashier(), post(url), payment));
            payments.add(() -> api.code(a.reader(), post(url), payment));
            payments.add(() -> api.code(foreign, post(url), payment));
        }
        var responses = burst("payments", payments);
        for (int i = 0; i < responses.size(); i += 4) {
            assertEquals(List.of(200, 201), responses.subList(i, i + 2).stream().sorted().toList());
            assertEquals(403, responses.get(i + 2));
            assertEquals(404, responses.get(i + 3));
        }
        var reversals = new ArrayList<Callable<Integer>>();
        for (var a : accounts) {
            var url = a.path() + "/settlements";
            var paid = api.call(a.cashier(), post(url), payment, 200);
            assertEquals("25.00", api.call(a.reader(), get(a.path() + "/balance"), null, 200).path("paidAmount").asText());
            var reverse = url + "/" + paid.at("/settlement/id").asText() + "/reversals";
            for (int j = 0; j < 4; j++) {
                reversals.add(() -> api.code(a.admin(), post(reverse), Map.of("operationId", UUID.randomUUID(),
                        "reversedOn", "2025-02-01", "justification", "Estorno sintético")));
            }
        }
        var reversed = burst("reversals", reversals);
        for (int i = 0; i < reversed.size(); i += 4) {
            assertEquals(List.of(201, 409, 409, 409), reversed.subList(i, i + 4).stream().sorted().toList());
        }
        for (var a : accounts) {
            var url = a.path() + "/settlements";
            api.call(a.cashier(), post(url), payment, 200);
            var balance = api.call(a.reader(), get(a.path() + "/balance"), null, 200);
            assertEquals("0.00", balance.path("paidAmount").asText());
            assertEquals("25.00", balance.path("outstandingAmount").asText());
            assertEquals(2, api.call(a.reader(), get(url), null, 200).path("totalItems").asInt());
        }
    }

    private List<Integer> burst(String name, List<Callable<Integer>> jobs) throws Exception {
        try (var pool = Executors.newFixedThreadPool(jobs.size())) {
            var began = new AtomicLong();
            var start = new CyclicBarrier(jobs.size() + 1, () -> began.set(System.nanoTime()));
            var results = jobs.stream().map(job -> pool.submit(() -> {
                start.await(30, TimeUnit.SECONDS);
                return job.call();
            })).toList();
            start.await(30, TimeUnit.SECONDS);
            var codes = new ArrayList<Integer>();
            for (var result : results) {
                codes.add(result.get(60, TimeUnit.SECONDS));
            }
            System.out.printf("PRE3 %s ms=%d codes=%s%n", name, (System.nanoTime() - began.get()) / 1_000_000, codes);
            return codes;
        }
    }
}


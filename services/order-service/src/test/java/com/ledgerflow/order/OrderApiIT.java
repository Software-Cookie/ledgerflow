package com.ledgerflow.order;

import com.ledgerflow.events.messages.InventoryMessages.StockRejected;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static com.ledgerflow.order.application.OrderSagas.FULFILLMENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderApiIT extends OrderTestBase {

    @Autowired MockMvc mvc;

    private static final String BODY = """
            {"merchantId":"acme","currency":"USD","items":[{"sku":"ACME-COFFEE-1KG","quantity":2,"unitPriceMinor":2499}]}""";

    @Test
    void createReturns202WithLocationAndTimeline() throws Exception {
        MvcResult result = mvc.perform(post("/orders").header("X-Customer-Id", "alice").header("X-Customer-Email", "alice@example.com")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isAccepted())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.amountMinor").value(4998))
                .andExpect(jsonPath("$.amount").value("USD 49.98"))
                .andExpect(jsonPath("$.sagas[0].state").value("RUNNING"))
                .andExpect(jsonPath("$.sagas[0].timeline[*].action", hasItem("COMMAND_SENT")))
                .andReturn();
        String id = com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/orders/" + id).header("X-Customer-Id", "alice")).andExpect(status().isOk());
        mvc.perform(get("/orders/" + id).header("X-Customer-Id", "mallory")).andExpect(status().isNotFound());
        mvc.perform(get("/orders/" + id).header("X-Customer-Id", "ops").header("X-User-Roles", "CUSTOMER,ADMIN")).andExpect(status().isOk());
        mvc.perform(get("/orders").header("X-Customer-Id", "alice")).andExpect(status().isOk()).andExpect(jsonPath("$[0].customerId").value("alice"));
        mvc.perform(get("/orders").header("X-User-Roles", "ADMIN")).andExpect(status().isOk());
        mvc.perform(get("/orders/stats")).andExpect(status().isOk()).andExpect(jsonPath("$.orders.PENDING").isNumber());
        mvc.perform(get("/internal/reconciliation/orders")).andExpect(status().isOk());

        // only CONFIRMED orders can be refunded
        mvc.perform(post("/orders/" + id + "/refund").header("X-Customer-Id", "alice")).andExpect(status().isConflict());
        mvc.perform(post("/orders/" + UUID.randomUUID() + "/refund").header("X-Customer-Id", "alice")).andExpect(status().isNotFound());
    }

    @Test
    void idempotencyKeyReturns200WithTheSameOrder() throws Exception {
        String key = UUID.randomUUID().toString();
        String first = mvc.perform(post("/orders").header("X-Customer-Id", "bob").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String second = mvc.perform(post("/orders").header("X-Customer-Id", "bob").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat((String) com.jayway.jsonpath.JsonPath.read(second, "$.id")).isEqualTo(com.jayway.jsonpath.JsonPath.read(first, "$.id"));
    }

    @Test
    void validationAndAuthentication() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isUnauthorized());
        mvc.perform(post("/orders").header("X-Customer-Id", "a").contentType(MediaType.APPLICATION_JSON)
                .content("{\"merchantId\":\"acme\",\"currency\":\"usd\",\"items\":[]}")).andExpect(status().isBadRequest());
        mvc.perform(post("/orders").header("X-Customer-Id", "a").contentType(MediaType.APPLICATION_JSON)
                .content("{\"merchantId\":\"acme\",\"currency\":\"USD\",\"items\":[{\"sku\":\"X\",\"quantity\":0,\"unitPriceMinor\":1}]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/orders").header("X-Customer-Id", "a").contentType(MediaType.APPLICATION_JSON)
                .content("{\"merchantId\":\"acme\",\"currency\":\"XYZ\",\"items\":[{\"sku\":\"X\",\"quantity\":1,\"unitPriceMinor\":1}]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/orders/" + UUID.randomUUID()).header("X-Customer-Id", "a")).andExpect(status().isNotFound());
    }

    @Test
    void cancelledOrderShowsTheReason() throws Exception {
        UUID id = place().getId();
        reply(id, FULFILLMENT, "StockRejected", new StockRejected(UUID.randomUUID(), id, "OUT_OF_STOCK:ACME-MUG"));
        mvc.perform(get("/orders/" + id).header("X-Customer-Id", "alice")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.statusReason").value("RESERVE_STOCK failed: OUT_OF_STOCK:ACME-MUG"))
                .andExpect(jsonPath("$.sagas[0].state").value("COMPENSATED"));
    }
}

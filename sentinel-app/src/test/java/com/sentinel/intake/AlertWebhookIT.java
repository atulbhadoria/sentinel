package com.sentinel.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sentinel.support.FakeReadOnlyToolsConfig;
import com.sentinel.support.PostgresTestConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Webhook to database: real Postgres, real adapters and dedup; the queue is a mock so nothing is processed. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestConfig.class, FakeReadOnlyToolsConfig.class})
class AlertWebhookIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @MockitoBean
    IncidentQueue queue;

    private static String payload(String name, String suffix) throws Exception {
        // A unique alert name per test keeps fingerprints independent across tests.
        return Files.readString(Path.of("../demo/datasets/" + name)).replace("CheckoutHighLatency", "CheckoutHighLatency" + suffix);
    }

    @Test
    void alertmanagerAlertBecomesOneIncidentAndRepeatsAreDeduplicated() throws Exception {
        String body = payload("alertmanager-checkout-latency.json", UUID.randomUUID().toString().substring(0, 8));

        String first = mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted[0].deduplicated").value(false))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted[0].deduplicated").value(true));

        UUID id = UUID.fromString(first.replaceAll(".*\"incidentId\":\"([^\"]+)\".*", "$1"));
        assertThat(jdbc.sql("select status from incidents where id = :id").param("id", id).query(String.class).single())
                .isEqualTo("RECEIVED");
        assertThat(jdbc.sql("select step from incident_timeline where incident_id = :id order by id").param("id", id)
                .query(String.class).list()).containsExactly("received", "alert.repeated");
        assertThat(jdbc.sql("select what from audit_log where incident_id = :id order by at").param("id", id)
                .query(String.class).list()).containsExactly("incident.received", "incident.deduplicated");
        verify(queue, times(1)).enqueue(id);
    }

    @Test
    void resolvedNoticesAreRecordedButStartNothing() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String firing = payload("alertmanager-checkout-latency.json", suffix);
        mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token").contentType(MediaType.APPLICATION_JSON).content(firing)).andExpect(status().isOk());

        mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token").contentType(MediaType.APPLICATION_JSON)
                        .content(firing.replace("\"status\": \"firing\"", "\"status\": \"resolved\"")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolvedNotices").value(1))
                .andExpect(jsonPath("$.accepted").isEmpty());
        verify(queue, times(1)).enqueue(any());
    }

    @Test
    void genericSchemaIsAccepted() throws Exception {
        mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token").contentType(MediaType.APPLICATION_JSON)
                        .content(payload("seed-alert-checkout-latency.json", UUID.randomUUID().toString().substring(0, 8))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted.length()").value(1));
    }

    @Test
    void alertsWithoutTheRightTokenAreRejected() throws Exception {
        String body = payload("alertmanager-checkout-latency.json", UUID.randomUUID().toString().substring(0, 8));

        mvc.perform(post("/webhooks/alert").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer wrong-token")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        verify(queue, times(0)).enqueue(any());
    }

    @Test
    void unrecognizedOrAllInvalidPayloadsAre400() throws Exception {
        mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token").contentType(MediaType.APPLICATION_JSON).content("{\"hello\":\"world\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":\"4\",\"alerts\":[{\"status\":\"firing\",\"labels\":{\"alertname\":\"A\"}}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.rejected[0].reason").exists());
    }
}

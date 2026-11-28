package com.sentinel.demo.faulty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"faulty.traffic.enabled=false", "faulty.admin-token=admin-secret"})
@AutoConfigureMockMvc
@AutoConfigureObservability
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FaultyServiceTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    CheckoutService checkout;

    @Test
    void healthyServiceIsFast() {
        assertThat(checkout.checkout()).isLessThan(500);
    }

    @Test
    void badReleaseExhaustsThePoolUnderLoadAndRollbackFixesIt() throws Exception {
        checkout.deployBadRelease();
        var pool = Executors.newFixedThreadPool(60);
        List<Callable<Long>> calls = java.util.stream.IntStream.range(0, 60).<Callable<Long>>mapToObj(i -> () -> {
            try {
                return checkout.checkout();
            } catch (IllegalStateException e) {
                return -1L;
            }
        }).toList();
        List<Long> results = pool.invokeAll(calls).stream().map(f -> {
            try {
                return f.get();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).toList();
        pool.shutdown();

        assertThat(results).as("some requests time out waiting for a connection").contains(-1L);
        mvc.perform(get("/ops/logs").param("level", "WARN"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Slow query")));
        mvc.perform(get("/ops/deployments")).andExpect(jsonPath("$[0].version").value("v2.14.0"));

        mvc.perform(post("/admin/rollback").header("X-Admin-Token", "admin-secret")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":\"v2.13.2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previousVersion").value("v2.14.0"));
        assertThat(checkout.isBadRelease()).isFalse();
        assertThat(checkout.checkout()).isLessThan(500);
    }

    @Test
    void adminEndpointsRequireTheToken() throws Exception {
        mvc.perform(post("/admin/restart").contentType(MediaType.APPLICATION_JSON).content("{\"instanceLimit\":1}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/scale").header("X-Admin-Token", "wrong").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"replicas\":3}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/scale").header("X-Admin-Token", "admin-secret").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"replicas\":3}"))
                .andExpect(jsonPath("$.previousReplicas").value(2));
    }

    @Test
    void flagOffAlsoDisablesTheSlowQuery() throws Exception {
        checkout.deployBadRelease();
        mvc.perform(post("/admin/flags/order-email-search").header("X-Admin-Token", "admin-secret")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(jsonPath("$.previous").value(true));
        assertThat(checkout.isBadRelease()).isFalse();
    }

    @Test
    void rollbackToAnUnknownVersionIsRefused() throws Exception {
        mvc.perform(post("/admin/rollback").header("X-Admin-Token", "admin-secret")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":\"v9.9.9\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void exposesPrometheusMetrics() throws Exception {
        checkout.checkout();
        mvc.perform(get("/actuator/prometheus"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("checkout_request_duration_seconds_bucket")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("db_pool_active_connections")));
    }
}

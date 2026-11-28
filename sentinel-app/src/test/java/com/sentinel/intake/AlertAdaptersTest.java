package com.sentinel.intake;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.Severity;
import com.sentinel.support.TestJson;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class AlertAdaptersTest {

    private final ObjectMapper mapper = TestJson.mapper();
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    private final AlertmanagerAdapter alertmanager = new AlertmanagerAdapter(validator);
    private final GenericAdapter generic = new GenericAdapter(mapper, validator);

    private JsonNode file(String name) throws Exception {
        return mapper.readTree(Files.readString(Path.of("../demo/datasets/" + name)));
    }

    @Test
    void normalizesAnAlertmanagerPayload() throws Exception {
        JsonNode payload = file("alertmanager-checkout-latency.json");

        assertThat(alertmanager.supports(payload)).isTrue();
        List<AlertAdapter.Parsed> parsed = alertmanager.parse(payload);

        assertThat(parsed).hasSize(1);
        NormalizedAlert a = parsed.get(0).alert();
        assertThat(a.alert().alertName()).isEqualTo("CheckoutHighLatency");
        assertThat(a.alert().service()).isEqualTo("checkout");
        assertThat(a.alert().metric()).isEqualTo("http_request_duration_p99_seconds");
        assertThat(a.alert().summary()).contains("p99 latency");
        assertThat(a.reportedSeverity()).isEqualTo(Severity.SEV1);
        assertThat(a.resolved()).isFalse();
    }

    @Test
    void rejectsAlertmanagerAlertsMissingRequiredLabelsButKeepsTheOthers() throws Exception {
        JsonNode payload = mapper.readTree("""
                {"version":"4","alerts":[
                  {"status":"firing","labels":{"alertname":"A"}},
                  {"status":"firing","labels":{"alertname":"B","job":"payments","metric":"up"}},
                  {"status":"firing","labels":{"alertname":"C","service":"Bad Service!","metric":"up"}},
                  {"status":"resolved","labels":{"alertname":"D","service":"payments","metric":"up"}}]}""");

        List<AlertAdapter.Parsed> parsed = alertmanager.parse(payload);

        assertThat(parsed.get(0).rejection()).contains("needs alertname, service");
        assertThat(parsed.get(1).alert().alert().service()).isEqualTo("payments");
        assertThat(parsed.get(2).rejection()).contains("service");
        assertThat(parsed.get(3).alert().resolved()).isTrue();
    }

    @Test
    void acceptsTheGenericSchemaSingleOrBatch() throws Exception {
        JsonNode single = file("seed-alert-checkout-latency.json");
        assertThat(alertmanager.supports(single)).isFalse();
        assertThat(generic.supports(single)).isTrue();
        assertThat(generic.parse(single)).singleElement().satisfies(p -> assertThat(p.alert().alert().service()).isEqualTo("checkout"));

        JsonNode batch = mapper.readTree("{\"alerts\":[" + single + ",{\"alertName\":\"X\",\"service\":\"..\",\"metric\":\"up\"}]}");
        List<AlertAdapter.Parsed> parsed = generic.parse(batch);
        assertThat(parsed.get(0).alert()).isNotNull();
        assertThat(parsed.get(1).rejection()).contains("service");
    }

    @Test
    void mapsSeverityLabels() {
        assertThat(Severities.fromLabel("critical")).isEqualTo(Severity.SEV1);
        assertThat(Severities.fromLabel("Warning")).isEqualTo(Severity.SEV3);
        assertThat(Severities.fromLabel("whatever")).isNull();
        assertThat(Severities.fromLabel(null)).isNull();
    }
}

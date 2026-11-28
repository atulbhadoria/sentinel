package com.sentinel.agents;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.UntrustedContent;
import com.sentinel.domain.Incident;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds agent inputs. Everything except the system prompt is wrapped as untrusted data: the
 * alert comes from outside, and earlier agents' findings were derived from untrusted data too.
 */
final class AgentInputs {

    private final ObjectMapper mapper;

    AgentInputs(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    String alert(Incident incident) {
        Map<String, Object> alert = new LinkedHashMap<>();
        alert.put("alertName", incident.canonical().alertName());
        alert.put("service", incident.canonical().service());
        alert.put("metric", incident.canonical().metric());
        alert.put("summary", incident.canonical().summary());
        alert.put("labels", incident.canonical().labels());
        alert.put("startsAt", incident.canonical().startsAt());
        alert.put("reportedSeverity", incident.severity());
        return section("alert", alert);
    }

    String section(String source, Object value) {
        try {
            return UntrustedContent.wrap(source, mapper.writeValueAsString(value));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize " + source, e);
        }
    }
}

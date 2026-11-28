package com.sentinel.intake;

import com.fasterxml.jackson.databind.JsonNode;
import com.sentinel.domain.AlertSource;
import java.util.List;

/** Turns one vendor's webhook payload into canonical alerts. */
interface AlertAdapter {

    /** One alert from a payload: either a canonical alert or the reason it was not accepted. */
    record Parsed(int index, NormalizedAlert alert, String rejection) {
        static Parsed ok(int index, NormalizedAlert alert) {
            return new Parsed(index, alert, null);
        }

        static Parsed rejected(int index, String reason) {
            return new Parsed(index, null, reason);
        }
    }

    AlertSource source();

    boolean supports(JsonNode payload);

    List<Parsed> parse(JsonNode payload);
}

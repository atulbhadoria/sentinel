package com.sentinel.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ApprovalTokensTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final Instant NOW = Instant.parse("2026-11-28T12:00:00Z");
    private final ApprovalTokens tokens = new ApprovalTokens(SECRET);

    private ApprovalTokens.Claims claims() {
        return new ApprovalTokens.Claims("inc-1", "plan-1", 0, "restartService",
                ApprovalTokens.paramsDigest(Map.of("service", "checkout", "instanceLimit", 1)),
                "inc-1:plan-1:0", "alice", NOW.plusSeconds(900));
    }

    @Test
    void roundTripsValidClaims() {
        assertThat(tokens.verify(tokens.sign(claims()), NOW)).isEqualTo(claims());
    }

    @Test
    void rejectsExpiredTokens() {
        String token = tokens.sign(claims());

        assertThatThrownBy(() -> tokens.verify(token, NOW.plusSeconds(900)))
                .isInstanceOf(ApprovalTokens.InvalidApprovalException.class).hasMessageContaining("expired");
    }

    @Test
    void rejectsTokensSignedWithAnotherSecret() {
        String forged = new ApprovalTokens("another-secret-that-is-32-bytes!!").sign(claims());

        assertThatThrownBy(() -> tokens.verify(forged, NOW))
                .isInstanceOf(ApprovalTokens.InvalidApprovalException.class).hasMessageContaining("signature");
    }

    @Test
    void rejectsTamperedClaims() {
        String[] parts = tokens.sign(claims()).split("\\.");
        String claimsText = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("restartService", "scaleService");
        String tampered = parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(claimsText.getBytes(StandardCharsets.UTF_8)) + "." + parts[2];

        assertThatThrownBy(() -> tokens.verify(tampered, NOW))
                .isInstanceOf(ApprovalTokens.InvalidApprovalException.class).hasMessageContaining("signature");
    }

    @Test
    void rejectsMalformedTokens() {
        for (String bad : new String[] {null, "", "v1.abc", "v2.a.b", "v1.!!!.???"}) {
            assertThatThrownBy(() -> tokens.verify(bad, NOW)).isInstanceOf(ApprovalTokens.InvalidApprovalException.class);
        }
    }

    @Test
    void refusesShortSecrets() {
        assertThatThrownBy(() -> new ApprovalTokens("too-short")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ApprovalTokens(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void paramsDigestIgnoresOrderAndValueTypeButNotValues() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("service", "checkout");
        a.put("replicas", 3);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("replicas", "3");
        b.put("service", "checkout");

        assertThat(ApprovalTokens.paramsDigest(a)).isEqualTo(ApprovalTokens.paramsDigest(b));
        assertThat(ApprovalTokens.paramsDigest(a)).isNotEqualTo(ApprovalTokens.paramsDigest(Map.of("service", "checkout", "replicas", 4)));
    }

    @Test
    void paramsDigestCannotBeConfusedByDelimitersInValues() {
        assertThat(ApprovalTokens.paramsDigest(Map.of("a", "1&b=2")))
                .isNotEqualTo(ApprovalTokens.paramsDigest(Map.of("a", "1", "b", "2")));
    }

    @Test
    void claimsRejectNewlinesSoFieldsCannotBeSmuggled() {
        assertThatThrownBy(() -> new ApprovalTokens.Claims("inc\nplan", "p", 0, "a", "d", "k", "u", NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

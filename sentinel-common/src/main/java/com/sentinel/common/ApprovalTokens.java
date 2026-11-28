package com.sentinel.common;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signed proof that a human approved one specific action.
 *
 * <p>Sentinel signs a token per plan step when a human approves the plan; the action server
 * verifies it before doing anything. A token is bound to the incident, plan, step, action name,
 * exact parameters (by digest), idempotency key and an expiry, so it cannot be replayed for a
 * different action or with changed parameters.
 *
 * <p>Format: {@code v1.<base64url(claims)>.<base64url(HMAC-SHA256)>}.
 */
public final class ApprovalTokens {

    public static final int MIN_SECRET_BYTES = 32;
    private static final String VERSION = "v1";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    /** What a token approves. */
    public record Claims(String incidentId, String planId, int step, String action, String paramsDigest,
                         String idempotencyKey, String approver, Instant expiresAt) {
        public Claims {
            for (String field : new String[] {incidentId, planId, action, paramsDigest, idempotencyKey, approver}) {
                if (field == null || field.isBlank() || field.indexOf('\n') >= 0) {
                    throw new IllegalArgumentException("approval claims must be non-blank single-line values");
                }
            }
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    /** Why a token was refused. */
    public static final class InvalidApprovalException extends RuntimeException {
        public InvalidApprovalException(String message) {
            super(message);
        }
    }

    private final byte[] secret;

    public ApprovalTokens(String secret) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException("approval secret must be at least " + MIN_SECRET_BYTES + " bytes");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    public String sign(Claims claims) {
        String payload = B64.encodeToString(encode(claims).getBytes(StandardCharsets.UTF_8));
        return VERSION + "." + payload + "." + B64.encodeToString(mac(VERSION + "." + payload));
    }

    /** Returns the claims if the signature is valid and the token has not expired. */
    public Claims verify(String token, Instant now) {
        if (token == null) {
            throw new InvalidApprovalException("missing approval token");
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || !VERSION.equals(parts[0])) {
            throw new InvalidApprovalException("malformed approval token");
        }
        byte[] signature;
        String claimsText;
        try {
            signature = B64D.decode(parts[2]);
            claimsText = new String(B64D.decode(parts[1]), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new InvalidApprovalException("malformed approval token");
        }
        if (!MessageDigest.isEqual(signature, mac(parts[0] + "." + parts[1]))) {
            throw new InvalidApprovalException("approval token signature is invalid");
        }
        Claims claims = decode(claimsText);
        if (!now.isBefore(claims.expiresAt())) {
            throw new InvalidApprovalException("approval token expired at " + claims.expiresAt());
        }
        return claims;
    }

    /**
     * Order-independent digest of action parameters. Values are compared by their string form,
     * so 3 and "3" are the same parameter value.
     */
    public static String paramsDigest(Map<String, ?> params) {
        String canonical = new TreeMap<>(params).entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(String.valueOf(e.getValue())))
                .collect(Collectors.joining("&"));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String encode(Claims c) {
        return String.join("\n", c.incidentId(), c.planId(), Integer.toString(c.step()), c.action(),
                c.paramsDigest(), c.idempotencyKey(), c.approver(), Long.toString(c.expiresAt().getEpochSecond()));
    }

    private static Claims decode(String text) {
        String[] f = text.split("\n", -1);
        if (f.length != 8) {
            throw new InvalidApprovalException("malformed approval claims");
        }
        try {
            return new Claims(f[0], f[1], Integer.parseInt(f[2]), f[3], f[4], f[5], f[6],
                    Instant.ofEpochSecond(Long.parseLong(f[7])));
        } catch (IllegalArgumentException e) {
            throw new InvalidApprovalException("malformed approval claims");
        }
    }

    private byte[] mac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}

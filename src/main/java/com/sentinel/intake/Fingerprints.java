package com.sentinel.intake;

import com.sentinel.domain.CanonicalAlert;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Stable identity for "the same alert": repeated firings share a fingerprint. Dedup by it lands in Slice 2. */
public final class Fingerprints {

    private Fingerprints() {
    }

    public static String of(CanonicalAlert alert) {
        String key = alert.alertName() + "|" + alert.service() + "|" + alert.metric();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}

package org.opengacha.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * SHA-256 of a request's canonical form. Stored with an idempotency key, so a key that is reused
 * for a different request is rejected instead of returning the wrong stored response.
 */
public record RequestHash(String hex) {

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    public RequestHash {
        if (hex == null || !SHA256_HEX.matcher(hex).matches()) {
            throw new IllegalArgumentException("Request hash must be 64 lowercase hex characters");
        }
    }

    /** Hashes the canonical text of a request, e.g. {@code "pull|banner=limited_aria|count=10"}. */
    public static RequestHash of(String canonicalRequest) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return new RequestHash(
                    HexFormat.of().formatHex(digest.digest(canonicalRequest.getBytes(StandardCharsets.UTF_8))));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    @Override
    public String toString() {
        return hex;
    }
}

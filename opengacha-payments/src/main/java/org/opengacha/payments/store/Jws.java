package org.opengacha.payments.store;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A signed JSON token in compact form ({@code header.payload.signature}), and what the stores share. */
record Jws(JsonNode header, JsonNode payload, byte[] signed, byte[] signature) {

    static final JsonMapper JSON = JsonMapper.builder().build();

    /** @throws IllegalArgumentException if the text is not one */
    static Jws parse(String text) {
        String[] parts = text.strip().split("\\.", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("not a signed token");
        }
        try {
            return new Jws(json(decode(parts[0])), json(decode(parts[1])),
                    (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII), decode(parts[2]));
        } catch (JacksonException e) {
            throw new IllegalArgumentException("not a signed token", e);
        }
    }

    static byte[] decode(String base64url) {
        return Base64.getUrlDecoder().decode(base64url);
    }

    /** @throws IllegalArgumentException if it is not a JSON object */
    static JsonNode json(byte[] bytes) {
        try {
            JsonNode node = JSON.readTree(bytes);
            if (node != null && node.isObject()) {
                return node;
            }
        } catch (JacksonException e) {
            throw new IllegalArgumentException("not a JSON object", e);
        }
        throw new IllegalArgumentException("not a JSON object");
    }

    /** Checks the signature with the one algorithm the caller expects, whatever the header says. */
    boolean signedBy(PublicKey key, String expectedAlg) throws GeneralSecurityException {
        if (!expectedAlg.equals(text(header, "alg"))) {
            return false;
        }
        Signature verifier = Signature.getInstance(switch (expectedAlg) {
            case "ES256" -> "SHA256withECDSAinP1363Format";
            case "RS256" -> "SHA256withRSA";
            default -> throw new IllegalArgumentException(expectedAlg);
        });
        verifier.initVerify(key);
        verifier.update(signed);
        return verifier.verify(signature);
    }

    /** A field's text, or "" if it is missing. */
    static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.isContainer() ? "" : value.asString();
    }

    static String required(JsonNode node, String field) {
        String value = text(node, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException("'" + field + "' is missing");
        }
        return value;
    }

    static Instant millis(JsonNode node, String field) {
        return Instant.ofEpochMilli(Long.parseLong(required(node, field)));
    }

    static int quantity(JsonNode node) {
        String quantity = text(node, "quantity");
        return quantity.isEmpty() ? 1 : Integer.parseInt(quantity);
    }
}

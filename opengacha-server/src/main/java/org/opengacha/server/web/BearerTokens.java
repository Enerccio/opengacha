package org.opengacha.server.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Bearer tokens that are configured rather than issued: game services and admins. The
 * configuration holds only their SHA-256, so it does not reveal a token. Looking one up by its
 * hash also means that the comparison tells nothing about it through its timing.
 */
public final class BearerTokens {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,62}");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final String BEARER = "Bearer ";

    private final String path;
    private final Map<String, String> names = new HashMap<>();

    /** @param path where in the configuration the tokens are, for error messages */
    public BearerTokens(String path) {
        this.path = path;
    }

    /** @param hashes SHA-256 (hex) of the tokens the holder may present; two while one replaces the other */
    public BearerTokens add(String name, @Nullable List<String> hashes) {
        String where = path + "." + name;
        if (!NAME.matcher(name).matches()) {
            throw new IllegalStateException(where + ": a name has lower-case letters, digits, _ and -");
        }
        if (hashes == null || hashes.isEmpty()) {
            throw new IllegalStateException(where + ".token-sha256 is required");
        }
        for (String hash : hashes) {
            if (!HASH.matcher(hash).matches()) {
                throw new IllegalStateException(where + ".token-sha256 must be SHA-256 in lower-case hex, not the token itself");
            }
            if (names.putIfAbsent(hash, name) != null) {
                throw new IllegalStateException(where + ".token-sha256: everyone needs a token of their own");
            }
        }
        return this;
    }

    /** The holder of a token, or null. */
    @Nullable String holder(String token) {
        try {
            return names.get(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8))));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Authenticates requests that carry a known token; the others go on without authentication. */
    public OncePerRequestFilter filter(Function<String, Authentication> authentication) {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                String header = request.getHeader("Authorization");
                if (header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
                    String name = holder(header.substring(BEARER.length()).strip());
                    if (name != null) {
                        SecurityContextHolder.getContext().setAuthentication(authentication.apply(name));
                    }
                }
                chain.doFilter(request, response);
            }
        };
    }
}

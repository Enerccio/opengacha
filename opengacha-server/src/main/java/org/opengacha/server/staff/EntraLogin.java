package org.opengacha.server.staff;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.opengacha.server.admin.AdminRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Microsoft Entra ID. The console sends the browser there (authorization code with PKCE); the
 * admin API takes access tokens issued for this application. Both are signed by the tenant's keys.
 */
final class EntraLogin implements StaffLogin.Browser, StaffLogin.Token {

    private static final Logger LOG = LoggerFactory.getLogger(EntraLogin.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern GUID = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    private final String clientId;
    private final String clientSecret;
    private final String base;
    private final @Nullable String domain;
    private final Map<AdminRole, List<String>> roles;
    private final NimbusJwtDecoder decoder;

    EntraLogin(StaffProperties.Entra settings) {
        String tenant = StaffProperties.required(settings.tenant(), "entra.tenant");
        if (!GUID.matcher(tenant).matches()) { // "common" would let in every Microsoft account there is
            throw new IllegalStateException("opengacha.staff.entra.tenant must be the tenant's ID, a GUID");
        }
        this.clientId = StaffProperties.required(settings.clientId(), "entra.client-id");
        this.clientSecret = StaffProperties.required(settings.clientSecret(), "entra.client-secret");
        this.domain = settings.domain();
        this.roles = StaffProperties.mapping(settings.roles(), "entra");
        URI authority = StaffProperties.secure(settings.authority() == null ? URI.create("https://login.microsoftonline.com") : settings.authority(),
                "entra.authority");
        this.base = authority.toString().replaceAll("/+$", "") + "/" + tenant;
        this.decoder = NimbusJwtDecoder.withJwkSetUri(base + "/discovery/v2.0/keys").build();
        OAuth2TokenValidator<Jwt> forUs = jwt -> jwt.getAudience() != null && jwt.getAudience().contains(clientId)
                ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "It is for another application", null));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(base + "/v2.0"), forUs));
    }

    @Override
    public String id() {
        return "entra";
    }

    @Override
    public String label() {
        return "Sign in with Microsoft";
    }

    @Override
    public URI start(Attempt attempt) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("client_id", clientId);
        query.put("response_type", "code");
        query.put("response_mode", "query");
        query.put("redirect_uri", attempt.callback().toString());
        query.put("scope", "openid profile");
        query.put("state", attempt.state());
        query.put("nonce", nonce(attempt));
        query.put("code_challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(Secrets.digest(attempt.secret())));
        query.put("code_challenge_method", "S256");
        return URI.create(base + "/oauth2/v2.0/authorize?" + Http.form(query));
    }

    @Override
    public Optional<StaffMember> finish(Attempt attempt, Map<String, String> parameters) {
        String code = parameters.get("code");
        if (code == null) {
            LOG.info("Entra did not sign somebody in: {}", parameters.get("error"));
            return Optional.empty();
        }
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("client_id", clientId);
        form.put("client_secret", clientSecret);
        form.put("code", code);
        form.put("redirect_uri", attempt.callback().toString());
        form.put("code_verifier", attempt.secret());
        HttpResponse<String> response = Http.send(HttpRequest.newBuilder(URI.create(base + "/oauth2/v2.0/token")).timeout(Http.TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(Http.form(form))).build(), "Entra");
        JsonNode answer;
        try {
            answer = JSON.readTree(response.body());
        } catch (JacksonException e) {
            throw new Unavailable("Entra answered " + response.statusCode() + " without JSON", e);
        }
        if (response.statusCode() != 200) {
            // a wrong client secret ends here too, so say what Entra says
            LOG.warn("Entra refused a sign-in: {} {}", answer.path("error").asString(""), answer.path("error_description").asString(""));
            return Optional.empty();
        }
        return decode(answer.path("id_token").asString("")).filter(jwt -> same(jwt.getClaimAsString("nonce"), nonce(attempt))).flatMap(this::member);
    }

    /** An access token for this application. ID tokens, which any website of the tenant may see, have no scope. */
    @Override
    public Optional<StaffMember> token(String token) {
        if (token.chars().filter(c -> c == '.').count() != 2) {
            return Optional.empty(); // not a signed token, so somebody else's
        }
        return decode(token).filter(jwt -> jwt.getClaimAsString("scp") != null).flatMap(this::member);
    }

    private Optional<Jwt> decode(String token) {
        try {
            return Optional.of(decoder.decode(token));
        } catch (BadJwtException e) {
            LOG.debug("Not a valid token of the tenant: {}", e.getMessage());
            return Optional.empty();
        } catch (JwtException e) {
            throw new Unavailable("Entra's keys cannot be read", e);
        }
    }

    private Optional<StaffMember> member(Jwt jwt) {
        List<String> groups = new ArrayList<>();
        for (String claim : List.of("roles", "groups")) {
            List<String> values = jwt.getClaimAsStringList(claim);
            if (values != null) {
                groups.addAll(values);
            }
        }
        Optional<StaffMember> member = StaffProperties.member(id(), jwt.getClaimAsString("preferred_username"), domain, groups, roles);
        if (member.isEmpty()) {
            LOG.info("Somebody of the tenant has no role here: {}", jwt.getSubject());
        }
        return member;
    }

    private static String nonce(Attempt attempt) {
        return Secrets.sha256("nonce " + attempt.secret());
    }

    private static boolean same(@Nullable String one, String other) {
        return one != null && MessageDigest.isEqual(one.getBytes(StandardCharsets.UTF_8), other.getBytes(StandardCharsets.UTF_8));
    }
}

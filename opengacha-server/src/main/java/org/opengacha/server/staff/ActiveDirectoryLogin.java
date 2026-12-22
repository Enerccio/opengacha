package org.opengacha.server.staff;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.opengacha.server.admin.AdminRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ldap.NamingException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.ldap.authentication.ad.ActiveDirectoryLdapAuthenticationProvider;

/** Active Directory: signs in there with the user's own name and password, and reads their groups. */
final class ActiveDirectoryLogin implements StaffLogin.Password {

    private static final Logger LOG = LoggerFactory.getLogger(ActiveDirectoryLogin.class);

    private final String domain;
    private final Map<AdminRole, List<String>> roles;
    private final ActiveDirectoryLdapAuthenticationProvider directory;

    ActiveDirectoryLogin(StaffProperties.ActiveDirectory settings) {
        this.domain = StaffProperties.required(settings.domain(), "active-directory.domain");
        this.roles = StaffProperties.mapping(settings.roles(), "active-directory");
        URI url = StaffProperties.required(settings.url(), "active-directory.url");
        if (!"ldaps".equals(url.getScheme()) && !(settings.plainText() && "ldap".equals(url.getScheme()))) {
            throw new IllegalStateException("opengacha.staff.active-directory.url must be an ldaps:// address; plain-text: true allows ldap://");
        }
        this.directory = settings.rootDn() == null ? new ActiveDirectoryLdapAuthenticationProvider(domain, url.toString())
                : new ActiveDirectoryLdapAuthenticationProvider(domain, url.toString(), settings.rootDn());
        directory.setConvertSubErrorCodesToExceptions(true); // says "expired" or "locked" in our log
        String timeout = String.valueOf(Http.TIMEOUT.toMillis());
        directory.setContextEnvironmentProperties(Map.of("com.sun.jndi.ldap.connect.timeout", timeout, "com.sun.jndi.ldap.read.timeout", timeout));
    }

    @Override
    public String id() {
        return "active-directory";
    }

    @Override
    public Optional<StaffMember> password(String name, String password) {
        Optional<String> plain = StaffProperties.name(name, domain);
        if (plain.isEmpty() || password.isEmpty()) { // directories take an empty password for an anonymous visit
            return Optional.empty();
        }
        try {
            Authentication found = directory.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(plain.get() + "@" + domain, password));
            List<String> groups = found == null ? List.of() : found.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
            Optional<StaffMember> member = StaffProperties.member(id(), plain.get(), domain, groups, roles);
            if (member.isEmpty()) {
                LOG.info("{} is in none of the groups that have a role here", plain.get());
            }
            return member;
        } catch (InternalAuthenticationServiceException | NamingException e) {
            throw new Unavailable("Active Directory does not answer", e);
        } catch (AuthenticationException e) {
            LOG.info("Active Directory refused {}: {}", plain.get(), e.getMessage());
            return Optional.empty();
        }
    }
}

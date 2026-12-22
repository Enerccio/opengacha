package org.opengacha.server.staff;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.jspecify.annotations.Nullable;
import org.opengacha.server.admin.AdminRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/** A CAS server: it sends the browser back with a ticket, and tells us once whose ticket it is. */
final class CasLogin implements StaffLogin.Browser {

    private static final Logger LOG = LoggerFactory.getLogger(CasLogin.class);
    private static final String NAMESPACE = "http://www.yale.edu/tp/cas";

    private final String server;
    private final String label;
    private final String attribute;
    private final @Nullable String domain;
    private final Map<AdminRole, List<String>> roles;

    CasLogin(StaffProperties.Cas settings) {
        this.server = StaffProperties.secure(settings.server(), "cas.server").toString().replaceAll("/+$", "");
        this.label = settings.label() == null ? "Sign in with CAS" : settings.label();
        this.attribute = settings.attribute() == null ? "memberOf" : settings.attribute();
        this.domain = settings.domain();
        this.roles = StaffProperties.mapping(settings.roles(), "cas");
    }

    @Override
    public String id() {
        return "cas";
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public URI start(Attempt attempt) {
        return URI.create(server + "/login?service=" + Http.encode(service(attempt)));
    }

    @Override
    public Optional<StaffMember> finish(Attempt attempt, Map<String, String> parameters) {
        String ticket = parameters.get("ticket");
        if (ticket == null) {
            return Optional.empty();
        }
        URI validate = URI.create(server + "/p3/serviceValidate?service=" + Http.encode(service(attempt)) + "&ticket=" + Http.encode(ticket));
        HttpResponse<String> response = Http.send(HttpRequest.newBuilder(validate).timeout(Http.TIMEOUT).build(), "The CAS server");
        if (response.statusCode() != 200) {
            throw new Unavailable("The CAS server answered " + response.statusCode());
        }
        Element answer = parse(response.body());
        NodeList successes = answer.getElementsByTagNameNS(NAMESPACE, "authenticationSuccess");
        if (successes.getLength() != 1) {
            LOG.info("The CAS server refused a ticket: {}", answer.getTextContent().strip());
            return Optional.empty();
        }
        Element success = (Element) successes.item(0);
        List<String> users = texts(success, "user");
        List<String> groups = new ArrayList<>();
        for (Element attributes : children(success, "attributes")) {
            groups.addAll(texts(attributes, attribute));
        }
        Optional<StaffMember> member = users.size() != 1 ? Optional.empty() : StaffProperties.member(id(), users.getFirst(), domain, groups, roles);
        if (member.isEmpty()) {
            LOG.info("A CAS user has no role here: {} with {} {}", users, attribute, groups);
        }
        return member;
    }

    /** CAS has no state of its own, but gives back the address it was given; a ticket is only valid for that address. */
    private static String service(Attempt attempt) {
        return attempt.callback() + "?state=" + Http.encode(attempt.state());
    }

    private static Element parse(String xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); // so no external entities
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            return builder.parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (SAXException | IOException e) {
            throw new Unavailable("The CAS server did not answer with XML", e);
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> found = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getLocalName()) && NAMESPACE.equals(element.getNamespaceURI())) {
                found.add(element);
            }
        }
        return found;
    }

    private static List<String> texts(Element parent, String name) {
        return children(parent, name).stream().map(element -> element.getTextContent().strip()).toList();
    }
}

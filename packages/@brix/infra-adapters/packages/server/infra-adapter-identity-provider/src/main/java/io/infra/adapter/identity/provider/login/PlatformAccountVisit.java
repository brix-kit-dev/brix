package io.infra.adapter.identity.provider.login;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import io.infra.adapter.identity.provider.authorization.HostedLoginAuthentication;
import io.infra.adapter.identity.provider.support.Secrets;

/**
 * What a platform administrator has begun on the account page since they signed in: a passkey that the browser was
 * asked for, and recovery codes that they have still to store. It lies in the login session on this server and belongs
 * to one login. The next login in the same browser may be another person's, so it begins another visit.
 */
final class PlatformAccountVisit {

    private static final String ATTRIBUTE = PlatformAccountVisit.class.getName();

    private final HostedLoginAuthentication login;
    private final PasskeyRegistration.Question question = new PasskeyRegistration.Question();
    private String codesId;
    private List<String> codes = List.of();
    private Instant codesUntil;
    private String storedCodesId;

    private PlatformAccountVisit(HostedLoginAuthentication login) {
        this.login = login;
    }

    /** The visit of the login that this browser has. */
    static PlatformAccountVisit of(HttpServletRequest request, HostedLoginAuthentication login) {
        HttpSession session = request.getSession();
        if (session.getAttribute(ATTRIBUTE) instanceof PlatformAccountVisit visit && visit.login == login) {
            return visit;
        }
        PlatformAccountVisit visit = new PlatformAccountVisit(login);
        session.setAttribute(ATTRIBUTE, visit);
        return visit;
    }

    /** Names the login to the page, so that a page from before the last login is told. */
    String id() {
        return Secrets.sha256(login.getSid());
    }

    HostedLoginAuthentication login() {
        return login;
    }

    /** What the page has asked its browser for. */
    PasskeyRegistration.Question question() {
        return question;
    }

    /** Takes new codes in the place of those that were shown before, and names them. */
    String show(List<String> newCodes, Instant until) {
        codes = List.copyOf(newCodes);
        codesUntil = until;
        codesId = Secrets.randomToken(16);
        return codesId;
    }

    /** The codes that were shown last, if those are meant and it is not too late. */
    Optional<List<String>> shown(String meant, Instant now) {
        return codesId == null || !codesId.equals(meant) || codesUntil.isBefore(now) ? Optional.empty()
                : Optional.of(codes);
    }

    /** The codes that were shown last count now; of them only the name is kept. */
    void stored() {
        storedCodesId = codesId;
        codesId = null;
        codes = List.of();
    }

    /** Whether these codes count already, and the page says so again because it did not get the answer. */
    boolean isStored(String meant) {
        return storedCodesId != null && storedCodesId.equals(meant);
    }
}

package io.infra.adapter.identity.provider.login;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.security.web.webauthn.api.PublicKeyCredentialCreationOptions;

import io.infra.adapter.identity.provider.support.Secrets;
import io.runtime.sdk.capability.IdentityAccountCapability.NewPlatformPasskey;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupCompletion;
import io.runtime.sdk.capability.IdentityAccountCapability.PlatformSetupRecord;

/**
 * The setup of a platform administrator between the link and the last button: the link's token, the recovery code that
 * it was asked for with, if it was, the passkeys that were made, and the recovery codes that the person is storing. It
 * lives in the login session of the browser that opened the link, in this server's memory and nowhere else, and only
 * until it is completed or its time is up. Two tabs of one browser may ask at the same time.
 *
 * <p>Once the person has said that the codes are stored, what goes to the identity Owner stays as it is until the Owner
 * has answered: were other codes shown in the meantime, the person would throw away the ones that work.</p>
 */
final class PlatformSetupUnderWay {

    /** One at hand and one that is kept elsewhere; the account page takes more. */
    static final int MAX_PASSKEYS = 2;

    private final String id = Secrets.randomToken(16);
    private final PlatformSetupRecord person;
    private final Instant until;
    private final List<NewPlatformPasskey> passkeys = new ArrayList<>();
    private String token;
    private boolean codeNeeded;
    private String usedCode;
    private Asked asked;
    private boolean codesShown;
    private String codesId;
    private List<String> codes = List.of();
    private PlatformSetupCompletion sent;
    private boolean done;

    private record Asked(PublicKeyCredentialCreationOptions options, Instant until) {
    }

    PlatformSetupUnderWay(String token, PlatformSetupRecord person, Instant until, boolean codesShown) {
        this.token = token;
        this.codeNeeded = person.recoveryCodeNeeded();
        this.person = person;
        this.until = until;
        this.codesShown = codesShown;
    }

    /** Names this setup to its page, so that a page with an earlier one is told. */
    String id() {
        return id;
    }

    PlatformSetupRecord person() {
        return person;
    }

    boolean isOver(Instant now) {
        return until.isBefore(now);
    }

    synchronized boolean isDone() {
        return done;
    }

    /** Whether the person can still change something: nothing went to the Owner, or nothing came of it. */
    synchronized boolean isOpen() {
        return sent == null && !done;
    }

    /** The token of the link; {@code null} when the setup is completed. */
    synchronized String token() {
        return token;
    }

    /** Whether the person has still to type the recovery code that the link was asked for with. */
    synchronized boolean codeNeeded() {
        return codeNeeded;
    }

    /** Takes that code, which the identity Owner has found right. */
    synchronized void take(String recoveryCode) {
        usedCode = recoveryCode;
        codeNeeded = false;
    }

    synchronized List<NewPlatformPasskey> passkeys() {
        return List.copyOf(passkeys);
    }

    /** What the browser is asked for now; whatever it was asked for before does not count any more. */
    synchronized void ask(PublicKeyCredentialCreationOptions options, Instant answerUntil) {
        asked = new Asked(options, answerUntil);
    }

    /** What the browser was asked for, once and in time. */
    synchronized Optional<PublicKeyCredentialCreationOptions> takeAsked(Instant now) {
        Optional<Asked> taken = Optional.ofNullable(asked).filter(question -> !question.until().isBefore(now));
        asked = null;
        return taken.map(Asked::options);
    }

    /** Adds a passkey, unless there are enough. */
    synchronized boolean add(NewPlatformPasskey passkey) {
        return isOpen() && passkeys.size() < MAX_PASSKEYS && passkeys.add(passkey);
    }

    /** Whether the person has seen codes, in this setup or in one that they left; only the latest will be set up. */
    synchronized boolean codesShown() {
        return codesShown;
    }

    /**
     * Takes new codes in the place of those that were shown before.
     *
     * @return their name, or {@code null} when it is too late for other codes
     */
    synchronized String show(List<String> newCodes) {
        if (!isOpen()) {
            return null;
        }
        codes = List.copyOf(newCodes);
        codesId = Secrets.randomToken(16);
        codesShown = true;
        return codesId;
    }

    /** Whether these are the codes that were shown last. */
    synchronized boolean areShown(String storedCodes) {
        return codesId != null && codesId.equals(storedCodes);
    }

    /** Settles what the Owner is to set up, unless the codes that the person has stored were replaced. */
    synchronized boolean send(String storedCodes, String clientIp) {
        if (!isOpen() || !areShown(storedCodes)) {
            return false;
        }
        sent = new PlatformSetupCompletion(token, usedCode, passkeys, codes, clientIp);
        return true;
    }

    /** What the Owner is to set up, for as long as it has not answered. */
    synchronized Optional<PlatformSetupCompletion> sent() {
        return Optional.ofNullable(sent);
    }

    /** Starts again with the passkeys, because the Owner would not take these. */
    synchronized void startAgain(PlatformSetupCompletion refused) {
        if (sent == refused) {
            sent = null;
            forget();
            codesId = null;
        }
    }

    /**
     * Keeps nothing but that it was completed, and the name of the codes that work.
     *
     * @return whether this is the first to say so
     */
    synchronized boolean complete() {
        boolean first = !done;
        done = true;
        sent = null;
        forget();
        asked = null;
        usedCode = null;
        token = null;
        return first;
    }

    private void forget() {
        passkeys.clear();
        codes = List.of();
    }
}

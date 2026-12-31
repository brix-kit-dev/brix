/**
 * @file Confirming who is signed in
 * @module @brix-sdk/platform-auth-web/IdentityConfirmation
 *
 * The server does some operations only for somebody who has proved who they are within the last minutes, and refuses
 * them with `auth.step_up_required` otherwise (root BRX-RS-SECURITY-015). This asks the person to prove it. Only the
 * pages of the identity protocol surface take a credential (frontend BRX-FE-AUTH-003), so they open in a small window,
 * and the console's page stays as it is, with everything that was typed there. The two windows tell each other nothing:
 * when the small one is closed, or somebody comes back to the console, the BFF says whether there is a new proof.
 *
 * @since 3.2.0
 */

/** How far a question is that the console shows. */
export type ConfirmationStep =
  /** Nothing has happened yet. */
  | 'asked'
  /** The small window is open. */
  | 'waiting'
  /** The small window is closed, and nobody has confirmed anything. */
  | 'not_confirmed'
  /** The browser did not let the small window open. */
  | 'blocked'
  /** The BFF does not say for now whether there is a new proof; it is asked again. */
  | 'unavailable';

export interface IdentityConfirmation {
  /** How far the open question is, `null` when nothing is asked. */
  step(): ConfirmationStep | null;
  /** Calls the listener after every change of {@link step}, until the function that it returns is called. */
  subscribe(listener: () => void): () => void;
  /** Asks, and resolves to whether the person has confirmed. While a question is open, everybody waits for its answer. */
  ask(): Promise<boolean>;
  /** Opens the small window. A browser allows it only as the answer to a click. */
  open(): void;
  /** Gives up: nobody confirms anything. */
  cancel(): void;
}

export interface IdentityConfirmationOptions {
  /** The page that takes the proof, opens a session with it and closes its window. */
  readonly url: string;
  /**
   * Asks the BFF when the person of this page has last proved who they are, in milliseconds. Resolves to `null` when
   * they are not signed in now; rejects when the BFF does not say.
   */
  readonly provedAt: () => Promise<number | null>;
  /** Leaves the page, which is no longer its person's. */
  readonly leave: () => void;
}

/** Only one small window of this name is ever open; opened again, it is the same one. */
const WINDOW_NAME = 'brix-identity-confirmation';
const WIDTH = 480;
const HEIGHT = 720;
/** No event tells a page that the window it has opened is closed. */
const LOOK_EVERY_MS = 500;
const ASK_AGAIN_MS = 3000;

interface Question {
  readonly answer: Promise<boolean>;
  readonly settle: (confirmed: boolean) => void;
  /** The proof that was not enough. */
  before?: number;
}

export function createIdentityConfirmation(
  { url, provedAt, leave }: IdentityConfirmationOptions,
): IdentityConfirmation {
  const listeners = new Set<() => void>();
  let step: ConfirmationStep | null = null;
  let question: Question | null = null;
  let small: Window | null = null;
  let isClosed = false;
  let watch: ReturnType<typeof setInterval> | undefined;
  let again: ReturnType<typeof setTimeout> | undefined;
  let looks: Promise<void> = Promise.resolve();

  function show(next: ConfirmationStep | null): void {
    if (next !== step) {
      step = next;
      for (const listener of listeners) {
        listener();
      }
    }
  }

  /** One after the other, so that the last one sees what was there when it was asked for. */
  function look(): void {
    looks = looks.then(lookNow);
  }

  async function lookNow(): Promise<void> {
    const asked = question;
    if (!asked) {
      return;
    }
    clearTimeout(again);
    // Before the BFF is asked: the window closes itself when the new session is there.
    const wasOpen = small !== null;
    const wasClosed = isClosed;
    let proved: number | null;
    try {
      proved = await provedAt();
    } catch {
      if (question === asked) {
        show('unavailable');
        again = setTimeout(look, ASK_AGAIN_MS);
      }
      return;
    }
    if (question !== asked) {
      return;
    }
    if (proved === null) {
      if (!wasOpen) {
        end(false);
        leave();
        return;
      }
      // The login in the small window ends one session and begins the next. What is true then, its closing shows.
    } else {
      // Another tab may have confirmed something since this page was loaded, and that was too long ago as well.
      asked.before ??= proved;
      if (proved > asked.before) {
        end(true);
        return;
      }
    }
    if (wasClosed) {
      show('not_confirmed');
    } else if (step === 'unavailable') {
      show(small ? 'waiting' : 'asked');
    }
  }

  function end(confirmed: boolean): void {
    const ended = question;
    question = null;
    window.removeEventListener('focus', look);
    clearInterval(watch);
    clearTimeout(again);
    small?.close();
    small = null;
    show(null);
    ended?.settle(confirmed);
  }

  return {
    step: () => step,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    ask: () => {
      if (!question) {
        let settle: (confirmed: boolean) => void = () => undefined;
        const answer = new Promise<boolean>((resolve) => {
          settle = resolve;
        });
        question = { answer, settle };
        isClosed = false;
        window.addEventListener('focus', look);
        show('asked');
        look();
      }
      return question.answer;
    },
    open: () => {
      if (!question) {
        return;
      }
      if (question.before === undefined) {
        look();
      }
      clearInterval(watch);
      isClosed = false;
      small = window.open(url, WINDOW_NAME, features());
      if (!small) {
        show('blocked');
        return;
      }
      small.focus();
      watch = setInterval(() => {
        if (small?.closed) {
          clearInterval(watch);
          small = null;
          isClosed = true;
          look();
        }
      }, LOOK_EVERY_MS);
      show('waiting');
    },
    cancel: () => end(false),
  };
}

/** In the middle of the console's window. */
function features(): string {
  const left = Math.round(window.screenX + Math.max(0, (window.outerWidth - WIDTH) / 2));
  const top = Math.round(window.screenY + Math.max(0, (window.outerHeight - HEIGHT) / 2));
  return `popup,width=${WIDTH},height=${HEIGHT},left=${left},top=${top}`;
}

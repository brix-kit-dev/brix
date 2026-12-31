import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createIdentityConfirmation, type ConfirmationStep } from './IdentityConfirmation';

const LONG_AGO = Date.parse('2026-12-31T01:00:00Z');
const JUST_NOW = Date.parse('2026-12-31T01:06:00Z');

/** The console's window, and the small one that it opens. */
function browser() {
  const small = { closed: false, focus: vi.fn(), close: vi.fn(() => { small.closed = true; }) };
  const comingBack = new Set<() => void>();
  const open = vi.fn((_url: string, _name: string, _features: string): typeof small | null => {
    small.closed = false;
    return small;
  });
  vi.stubGlobal('window', {
    screenX: 100, screenY: 50, outerWidth: 1280, outerHeight: 900, open,
    addEventListener: (type: string, listener: () => void) => type === 'focus' && comingBack.add(listener),
    removeEventListener: (type: string, listener: () => void) => type === 'focus' && comingBack.delete(listener),
  });
  return { small, open, comingBack, comeBack: () => comingBack.forEach((listener) => listener()) };
}

function confirmation(provedAt: () => Promise<number | null>) {
  const leave = vi.fn();
  const made = createIdentityConfirmation({ url: '/auth/platform/verify', provedAt, leave });
  const steps: (ConfirmationStep | null)[] = [];
  made.subscribe(() => steps.push(made.step()));
  return { made, steps, leave };
}

/** Lets the looks at the small window and the answers of the BFF happen. */
async function pass(ms = 1000): Promise<void> {
  await vi.advanceTimersByTimeAsync(ms);
}

describe('createIdentityConfirmation', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('asks once for everybody who waits, and has the answer when the small window has closed', async () => {
    const { small, open, comingBack } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO);
    const { made, steps } = confirmation(provedAt);
    expect(made.step()).toBeNull();

    const first = made.ask();
    const second = made.ask();
    await pass();
    expect(open, 'a browser would not let it open without a click').not.toHaveBeenCalled();

    made.open();
    expect(open.mock.calls).toEqual([
      ['/auth/platform/verify', 'brix-identity-confirmation', 'popup,width=480,height=720,left=500,top=140'],
    ]);
    await pass(60_000);
    expect(provedAt, 'nobody asks the BFF all the time').toHaveBeenCalledTimes(1);

    provedAt.mockResolvedValue(JUST_NOW);
    small.closed = true;
    await pass();

    expect(await Promise.all([first, second])).toEqual([true, true]);
    expect(steps).toEqual(['asked', 'waiting', null]);
    expect(comingBack.size, 'nothing of it is left').toBe(0);
    await pass(60_000);
    expect(provedAt).toHaveBeenCalledTimes(2);
  });

  it('says that nobody has confirmed when the small window was closed for nothing, and may open it again', async () => {
    const { small, open } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO);
    const { made, steps } = confirmation(provedAt);
    const answer = made.ask();
    made.open();
    small.closed = true;
    await pass();
    expect(made.step()).toBe('not_confirmed');

    made.open();
    provedAt.mockResolvedValue(JUST_NOW);
    small.closed = true;
    await pass();

    expect(await answer).toBe(true);
    expect(open).toHaveBeenCalledTimes(2);
    expect(steps).toEqual(['asked', 'waiting', 'not_confirmed', 'waiting', null]);
  });

  it('closes the small window itself when somebody comes back with a proof', async () => {
    const { small, comeBack } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO);
    const { made } = confirmation(provedAt);
    const answer = made.ask();
    made.open();
    await pass();
    comeBack();
    await pass();
    expect(made.step(), 'somebody looked back too early').toBe('waiting');
    expect(small.close).not.toHaveBeenCalled();

    provedAt.mockResolvedValue(JUST_NOW);
    comeBack();

    expect(await answer).toBe(true);
    expect(small.close).toHaveBeenCalledTimes(1);
  });

  it('answers a question in one tab with what was confirmed in another', async () => {
    const { open, comeBack } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO);
    const answer = confirmation(provedAt).made.ask();
    await pass();

    provedAt.mockResolvedValue(JUST_NOW);
    comeBack();

    expect(await answer).toBe(true);
    expect(open).not.toHaveBeenCalled();
  });

  it('says when the browser does not let the small window open', async () => {
    const { open } = browser();
    open.mockReturnValueOnce(null);
    const { made } = confirmation(async () => LONG_AGO);
    void made.ask();
    made.open();
    await pass();
    expect(made.step()).toBe('blocked');

    made.open();
    expect(made.step()).toBe('waiting');
  });

  it('is told no by whoever gives up, and leaves no window behind', async () => {
    const { small, comingBack } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO);
    const { made, steps } = confirmation(provedAt);
    const answer = made.ask();
    made.open();
    await pass();

    made.cancel();

    expect(await answer).toBe(false);
    expect(small.close).toHaveBeenCalledTimes(1);
    expect(steps).toEqual(['asked', 'waiting', null]);
    expect(comingBack.size).toBe(0);
    made.open();
    expect(made.step(), 'there is no question any more').toBeNull();

    provedAt.mockResolvedValue(JUST_NOW);
    void made.ask();
    await pass();
    expect(made.step(), 'the next question is a new one, and what the BFF says at its beginning was not enough')
      .toBe('asked');
  });

  it('does not take silence for an answer, and asks again until the BFF is back', async () => {
    const { small } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO);
    const { made } = confirmation(provedAt);
    const answer = made.ask();
    made.open();
    await pass();
    provedAt.mockClear();
    provedAt.mockRejectedValue(new Error('BFF_SESSION_UNAVAILABLE'));
    small.closed = true;
    await pass(10_000);
    expect(made.step()).toBe('unavailable');
    expect(provedAt, 'but not all the time').toHaveBeenCalledTimes(4);

    provedAt.mockResolvedValue(JUST_NOW);
    await pass(3000);
    expect(await answer).toBe(true);
  });

  it('shows how far it is again when only one look failed', async () => {
    browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO)
      .mockRejectedValueOnce(new Error('BFF_SESSION_UNAVAILABLE'));
    const { made, steps } = confirmation(provedAt);
    void made.ask();
    await pass(4000);

    expect(steps).toEqual(['asked', 'unavailable', 'asked']);
  });

  it('knows a new proof when the BFF had said nothing of the old one before the click', async () => {
    const { small } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO)
      .mockRejectedValueOnce(new Error('BFF_SESSION_UNAVAILABLE'));
    const { made } = confirmation(provedAt);
    const answer = made.ask();
    await pass(0);
    made.open();
    await pass();

    provedAt.mockResolvedValue(JUST_NOW);
    small.closed = true;
    await pass();

    expect(await answer).toBe(true);
  });

  it('asks nothing any more after somebody gave up while the BFF was silent', async () => {
    browser();
    const provedAt = vi.fn(async (): Promise<number | null> => { throw new Error('BFF_SESSION_UNAVAILABLE'); });
    const { made } = confirmation(provedAt);
    void made.ask();
    await pass();
    made.cancel();
    await pass(60_000);

    expect(provedAt).toHaveBeenCalledTimes(1);
    expect(made.step()).toBeNull();
  });

  it('leaves a page that is no longer its person\'s when the small window has closed', async () => {
    const { small } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO);
    const { made, leave } = confirmation(provedAt);
    const answer = made.ask();
    made.open();
    await pass();

    provedAt.mockResolvedValue(null);
    small.closed = true;
    await pass();

    expect(await answer).toBe(false);
    expect(made.step()).toBeNull();
    expect(leave).toHaveBeenCalledTimes(1);
  });

  it('leaves it at once when no small window was open', async () => {
    browser();
    const { made, leave } = confirmation(async () => null);

    expect(await made.ask()).toBe(false);
    expect(leave).toHaveBeenCalledTimes(1);
  });

  it('stays while the small window is open, where the next login may just begin', async () => {
    const { small, comeBack } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO);
    const { made, steps, leave } = confirmation(provedAt);
    const answer = made.ask();
    made.open();
    await pass();

    provedAt.mockRejectedValueOnce(new Error('BFF_SESSION_UNAVAILABLE')).mockResolvedValue(null);
    comeBack();
    await pass(4000);
    expect(steps, 'and says no longer that nobody knows').toEqual(['asked', 'waiting', 'unavailable', 'waiting']);
    expect(small.close).not.toHaveBeenCalled();

    provedAt.mockResolvedValue(JUST_NOW);
    small.closed = true;
    await pass();
    expect(await answer).toBe(true);
    expect(leave).not.toHaveBeenCalled();
  });

  it('takes an answer from before the small window closed for no answer about the time after', async () => {
    const { small, comeBack } = browser();
    const provedAt = vi.fn(async (): Promise<number | null> => LONG_AGO);
    const { made, leave } = confirmation(provedAt);
    const answer = made.ask();
    made.open();
    await pass();
    let late: (proved: number | null) => void = () => undefined;
    provedAt.mockImplementationOnce(() => new Promise((resolve) => { late = resolve; }));
    provedAt.mockResolvedValue(JUST_NOW);

    comeBack();
    await pass(0);
    small.closed = true;
    await pass();
    late(null);
    await pass();

    expect(await answer).toBe(true);
    expect(leave).not.toHaveBeenCalled();
  });
});

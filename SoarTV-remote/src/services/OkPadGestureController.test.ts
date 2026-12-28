import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  OK_PAD_DRAG_ACTIVATE_PX,
  OK_PAD_DRAG_STEP_PX,
  OK_PAD_HINT_DELAY_MS,
  OK_PAD_HOLD_OK_DELAY_MS,
  OK_PAD_HOLD_REPEAT_MS,
  OK_PAD_HOLD_REPEAT_THRESHOLD_PX,
  OkIdleHintSession,
  OkPadDirection,
  OkPadGestureController,
  OkPadVisualState,
  computeOkPadVisualOffset,
  resolveOkPadDirection,
} from './OkPadGestureController';

afterEach(() => {
  vi.useRealTimers();
});

describe('OkPadGestureController', () => {
  it('fires onTapOk on quick tap and on release during Stage 1 hint without sliding', () => {
    vi.useFakeTimers();
    const events: string[] = [];
    const visuals: OkPadVisualState[] = [];
    const ctrl = new OkPadGestureController({
      onTapOk: () => events.push('ok'),
      onHoldOk: () => events.push('hold_ok'),
      onDirection: (d) => events.push(d),
      onVisualStateChange: (v) => visuals.push(v),
    });

    // Quick tap (< 180ms)
    ctrl.onPointerDown(100, 100);
    vi.advanceTimersByTime(60);
    ctrl.onPointerUp();
    expect(events).toEqual(['ok']);
    expect(visuals[visuals.length - 1].pressed).toBe(false);

    // Stage 1 hold (hint blooms at 180ms, released at 320ms -> still counts as OK)
    events.length = 0;
    visuals.length = 0;
    ctrl.onPointerDown(100, 100);
    vi.advanceTimersByTime(OK_PAD_HINT_DELAY_MS + 10);
    expect(visuals.some((v) => v.hintActive)).toBe(true);
    expect(events).toEqual([]);
    vi.advanceTimersByTime(100);
    ctrl.onPointerUp();
    expect(events).toEqual(['ok']);
  });

  it('triggers Stage 2 hold_ok after 550ms without firing a duplicate tap OK on release', () => {
    vi.useFakeTimers();
    const events: string[] = [];
    const visuals: OkPadVisualState[] = [];
    const ctrl = new OkPadGestureController({
      onTapOk: () => events.push('ok'),
      onHoldOk: () => events.push('hold_ok'),
      onDirection: (d) => events.push(d),
      onVisualStateChange: (v) => visuals.push(v),
    });

    ctrl.onPointerDown(100, 100);
    vi.advanceTimersByTime(OK_PAD_HOLD_OK_DELAY_MS + 5);
    expect(events).toEqual(['hold_ok']);
    expect(visuals[visuals.length - 1].holdTriggered).toBe(true);

    // Sliding or releasing after Stage 2 must not fire extra OK or directions
    ctrl.onPointerMove(160, 100);
    ctrl.onPointerUp();
    expect(events).toEqual(['hold_ok']);
  });

  it('slides cleanly in all 4 directions, cancels hold timers, steps on drag, and repeats when held deflected', () => {
    vi.useFakeTimers();
    const dirs: OkPadDirection[] = [];
    const taps: string[] = [];
    const ctrl = new OkPadGestureController({
      onTapOk: () => taps.push('ok'),
      onHoldOk: () => taps.push('hold_ok'),
      onDirection: (d) => dirs.push(d),
    });

    // Slide right past activation + repeat threshold after Stage 1 hint bloomed
    ctrl.onPointerDown(100, 100);
    vi.advanceTimersByTime(OK_PAD_HINT_DELAY_MS + 20);
    ctrl.onPointerMove(100 + OK_PAD_HOLD_REPEAT_THRESHOLD_PX + 2, 100);
    expect(dirs).toEqual(['right']);

    // Continue dragging further right by one step
    ctrl.onPointerMove(100 + OK_PAD_HOLD_REPEAT_THRESHOLD_PX + 2 + OK_PAD_DRAG_STEP_PX, 100);
    expect(dirs).toEqual(['right', 'right']);

    // Hold deflected at the edge -> repeats every 220ms, never triggers hold_ok
    vi.advanceTimersByTime(OK_PAD_HOLD_REPEAT_MS * 2 + 10);
    expect(dirs).toEqual(['right', 'right', 'right', 'right']);
    expect(taps).toEqual([]);

    // Releasing after sliding never fires tap OK and stops repeat timer
    ctrl.onPointerUp();
    vi.advanceTimersByTime(OK_PAD_HOLD_REPEAT_MS * 3);
    expect(dirs).toEqual(['right', 'right', 'right', 'right']);
    expect(taps).toEqual([]);

    // Verify all 4 cardinal directions
    for (const [dx, dy, expected] of [
      [-OK_PAD_DRAG_ACTIVATE_PX - 4, 0, 'left'],
      [0, -OK_PAD_DRAG_ACTIVATE_PX - 4, 'up'],
      [0, OK_PAD_DRAG_ACTIVATE_PX + 4, 'down'],
    ] as Array<[number, number, OkPadDirection]>) {
      dirs.length = 0;
      ctrl.onPointerDown(200, 200);
      ctrl.onPointerMove(200 + dx, 200 + dy);
      ctrl.onPointerUp();
      expect(dirs).toEqual([expected]);
    }
  });

  it('stops edge repeat on recenter and cleanly aborts on pointer cancel', () => {
    vi.useFakeTimers();
    const events: string[] = [];
    const ctrl = new OkPadGestureController({
      onTapOk: () => events.push('ok'),
      onHoldOk: () => events.push('hold_ok'),
      onDirection: (d) => events.push(d),
    });

    ctrl.onPointerDown(100, 100);
    ctrl.onPointerMove(100 + OK_PAD_HOLD_REPEAT_THRESHOLD_PX + 5, 100);
    expect(events).toEqual(['right']);
    // Recenter finger -> stops edge auto-repeat
    ctrl.onPointerMove(104, 100);
    vi.advanceTimersByTime(OK_PAD_HOLD_REPEAT_MS * 3);
    expect(events).toEqual(['right']);
    ctrl.onPointerUp();
    expect(events).toEqual(['right']);

    // Pointer cancel aborts tap and hold cleanly
    events.length = 0;
    ctrl.onPointerDown(100, 100);
    ctrl.onPointerCancel();
    vi.advanceTimersByTime(1000);
    expect(events).toEqual([]);
    expect(resolveOkPadDirection(10, -2)).toBe('right');
    expect(computeOkPadVisualOffset(100, 0, 10)).toEqual({ offsetX: 10, offsetY: 0 });
  });

  it('tracks one-time per-app-usage dismissal of the OK idle chevron hint animation', () => {
    const session = new OkIdleHintSession();
    expect(session.isIdleAnimationActive()).toBe(true);
    expect(session.markRemoteUsed()).toBe(true);
    expect(session.isIdleAnimationActive()).toBe(false);
    // Repeated remote actions stay idempotent
    expect(session.markRemoteUsed()).toBe(false);
    expect(session.isIdleAnimationActive()).toBe(false);
  });
});

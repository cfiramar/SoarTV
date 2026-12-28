/**
 * Pure, DOM-free gesture state machine for the centered Liquid Glass OK-Pad orb.
 *
 * Why: Encapsulates all tap, directional slide, drag-step, edge hold-to-repeat, Stage-1
 * pad-hint animation, and Stage-2 Hold-OK (`hold_ok`) context-menu transitions with zero
 * DOM coupling so every timing and threshold rule is 100% deterministic in Vitest.
 */

export type OkPadDirection = 'up' | 'down' | 'left' | 'right';

export interface OkPadVisualState {
  pressed: boolean;
  hintActive: boolean;
  holdTriggered: boolean;
  activeDir: OkPadDirection | '';
  offsetX: number;
  offsetY: number;
}

export interface OkPadGestureCallbacks {
  onTapOk(): void;
  onHoldOk(): void;
  onDirection(direction: OkPadDirection): void;
  onVisualStateChange?(state: OkPadVisualState): void;
}

export interface OkPadGestureOptions {
  dragActivatePx?: number;
  dragStepPx?: number;
  holdRepeatThresholdPx?: number;
  holdRepeatMs?: number;
  hintDelayMs?: number;
  holdOkDelayMs?: number;
  maxVisualOffsetPx?: number;
}

export const OK_PAD_DRAG_ACTIVATE_PX = 20;
export const OK_PAD_DRAG_STEP_PX = 34;
export const OK_PAD_HOLD_REPEAT_THRESHOLD_PX = 30;
export const OK_PAD_HOLD_REPEAT_MS = 220;
export const OK_PAD_HINT_DELAY_MS = 180;
export const OK_PAD_HOLD_OK_DELAY_MS = 550;
export const OK_PAD_MAX_VISUAL_OFFSET_PX = 10;

const OK_PAD_RECENTER_STOP_PX = 20;

const IDLE_VISUAL_STATE: OkPadVisualState = {
  pressed: false,
  hintActive: false,
  holdTriggered: false,
  activeDir: '',
  offsetX: 0,
  offsetY: 0,
};

/**
 * Resolves the dominant cardinal direction from a delta vector `(dx, dy)`.
 */
export function resolveOkPadDirection(dx: number, dy: number): OkPadDirection {
  if (Math.abs(dx) >= Math.abs(dy)) {
    return dx >= 0 ? 'right' : 'left';
  }
  return dy >= 0 ? 'down' : 'up';
}

/**
 * Clamps a pointer delta into a smooth circular visual offset for tactile orb lean feedback.
 */
export function computeOkPadVisualOffset(
  dx: number,
  dy: number,
  maxOffsetPx: number = OK_PAD_MAX_VISUAL_OFFSET_PX
): { offsetX: number; offsetY: number } {
  const dist = Math.hypot(dx, dy);
  if (dist < 1 || maxOffsetPx <= 0) {
    return { offsetX: 0, offsetY: 0 };
  }
  const clamped = Math.min(dist, maxOffsetPx);
  const scale = clamped / dist;
  return {
    offsetX: Math.round(dx * scale * 10) / 10,
    offsetY: Math.round(dy * scale * 10) / 10,
  };
}

/**
 * Stateful hybrid tap / directional-pad / 2-stage-hold controller for the centered OK orb.
 */
export class OkPadGestureController {
  private readonly callbacks: OkPadGestureCallbacks;
  private readonly dragActivatePx: number;
  private readonly dragStepPx: number;
  private readonly holdRepeatThresholdPx: number;
  private readonly holdRepeatMs: number;
  private readonly hintDelayMs: number;
  private readonly holdOkDelayMs: number;
  private readonly maxVisualOffsetPx: number;

  private active = false;
  private startX = 0;
  private startY = 0;
  private lastStepX = 0;
  private lastStepY = 0;
  private sliding = false;
  private hintActive = false;
  private holdTriggered = false;
  private activeDir: OkPadDirection | '' = '';

  private hintTimer: ReturnType<typeof setTimeout> | null = null;
  private holdOkTimer: ReturnType<typeof setTimeout> | null = null;
  private repeatTimer: ReturnType<typeof setInterval> | null = null;

  public constructor(callbacks: OkPadGestureCallbacks, options: OkPadGestureOptions = {}) {
    this.callbacks = callbacks;
    this.dragActivatePx = options.dragActivatePx ?? OK_PAD_DRAG_ACTIVATE_PX;
    this.dragStepPx = options.dragStepPx ?? OK_PAD_DRAG_STEP_PX;
    this.holdRepeatThresholdPx = options.holdRepeatThresholdPx ?? OK_PAD_HOLD_REPEAT_THRESHOLD_PX;
    this.holdRepeatMs = options.holdRepeatMs ?? OK_PAD_HOLD_REPEAT_MS;
    this.hintDelayMs = options.hintDelayMs ?? OK_PAD_HINT_DELAY_MS;
    this.holdOkDelayMs = options.holdOkDelayMs ?? OK_PAD_HOLD_OK_DELAY_MS;
    this.maxVisualOffsetPx = options.maxVisualOffsetPx ?? OK_PAD_MAX_VISUAL_OFFSET_PX;
  }

  public isActive(): boolean {
    return this.active;
  }

  public onPointerDown(clientX: number, clientY: number): void {
    this.clearTimers();
    this.active = true;
    this.startX = clientX;
    this.startY = clientY;
    this.lastStepX = clientX;
    this.lastStepY = clientY;
    this.sliding = false;
    this.hintActive = false;
    this.holdTriggered = false;
    this.activeDir = '';

    this.emitVisual(0, 0);

    this.hintTimer = setTimeout(() => {
      this.hintTimer = null;
      if (!this.active || this.sliding || this.holdTriggered) return;
      this.hintActive = true;
      this.emitVisual(0, 0);
    }, this.hintDelayMs);

    this.holdOkTimer = setTimeout(() => {
      this.holdOkTimer = null;
      if (!this.active || this.sliding || this.holdTriggered) return;
      this.holdTriggered = true;
      this.hintActive = false;
      this.emitVisual(0, 0);
      this.callbacks.onHoldOk();
    }, this.holdOkDelayMs);
  }

  public onPointerMove(clientX: number, clientY: number): void {
    if (!this.active || this.holdTriggered) return;

    const totalDx = clientX - this.startX;
    const totalDy = clientY - this.startY;
    const totalDist = Math.hypot(totalDx, totalDy);

    if (!this.sliding) {
      if (totalDist < this.dragActivatePx) {
        this.emitVisual(totalDx * 0.25, totalDy * 0.25);
        return;
      }
      this.sliding = true;
      this.hintActive = false;
      this.clearHoldTimers();

      const initialDir = resolveOkPadDirection(totalDx, totalDy);
      this.activeDir = initialDir;
      this.lastStepX = clientX;
      this.lastStepY = clientY;
      this.emitVisual(totalDx, totalDy);
      this.callbacks.onDirection(initialDir);
      this.syncEdgeRepeat(totalDx, totalDy, totalDist);
      return;
    }

    const stepDx = clientX - this.lastStepX;
    const stepDy = clientY - this.lastStepY;
    if (Math.abs(stepDx) >= this.dragStepPx || Math.abs(stepDy) >= this.dragStepPx) {
      const nextDir = resolveOkPadDirection(stepDx, stepDy);
      this.activeDir = nextDir;
      this.lastStepX = clientX;
      this.lastStepY = clientY;
      this.callbacks.onDirection(nextDir);
    } else if (totalDist >= OK_PAD_RECENTER_STOP_PX) {
      this.activeDir = resolveOkPadDirection(totalDx, totalDy);
    } else {
      this.activeDir = '';
    }

    this.emitVisual(totalDx, totalDy);
    this.syncEdgeRepeat(totalDx, totalDy, totalDist);
  }

  public onPointerUp(): void {
    if (!this.active) return;
    const shouldTapOk = !this.sliding && !this.holdTriggered;
    this.resetInternal();
    if (shouldTapOk) {
      this.callbacks.onTapOk();
    }
  }

  public onPointerCancel(): void {
    if (!this.active) return;
    this.resetInternal();
  }

  public dispose(): void {
    this.resetInternal();
  }

  private syncEdgeRepeat(totalDx: number, totalDy: number, totalDist: number): void {
    if (totalDist >= this.holdRepeatThresholdPx) {
      this.activeDir = resolveOkPadDirection(totalDx, totalDy);
      if (!this.repeatTimer) {
        this.repeatTimer = setInterval(() => {
          if (!this.active || !this.sliding || !this.activeDir) {
            this.clearRepeatTimer();
            return;
          }
          this.callbacks.onDirection(this.activeDir);
        }, this.holdRepeatMs);
      }
    } else if (totalDist < OK_PAD_RECENTER_STOP_PX) {
      this.clearRepeatTimer();
    }
  }

  private emitVisual(rawDx: number, rawDy: number): void {
    if (!this.callbacks.onVisualStateChange) return;
    const { offsetX, offsetY } = computeOkPadVisualOffset(rawDx, rawDy, this.maxVisualOffsetPx);
    this.callbacks.onVisualStateChange({
      pressed: this.active,
      hintActive: this.hintActive,
      holdTriggered: this.holdTriggered,
      activeDir: this.activeDir,
      offsetX,
      offsetY,
    });
  }

  private clearHoldTimers(): void {
    if (this.hintTimer) {
      clearTimeout(this.hintTimer);
      this.hintTimer = null;
    }
    if (this.holdOkTimer) {
      clearTimeout(this.holdOkTimer);
      this.holdOkTimer = null;
    }
  }

  private clearRepeatTimer(): void {
    if (this.repeatTimer) {
      clearInterval(this.repeatTimer);
      this.repeatTimer = null;
    }
  }

  private clearTimers(): void {
    this.clearHoldTimers();
    this.clearRepeatTimer();
  }

  private resetInternal(): void {
    this.clearTimers();
    this.active = false;
    this.sliding = false;
    this.hintActive = false;
    this.holdTriggered = false;
    this.activeDir = '';
    this.callbacks.onVisualStateChange?.(IDLE_VISUAL_STATE);
  }
}

/**
 * In-memory per-app-usage state tracker for the subtle idle drag-hint chevron animation around OK.
 *
 * Why: Shows the gentle outward chevron motion on a fresh app launch so the user notices OK works
 * as a draggable D-pad, then stops the idle animation cleanly for the remainder of the app session
 * once the user interacts with the remote once.
 */
export class OkIdleHintSession {
  private dismissed = false;

  /** Returns true while the idle chevron drag-hint animation should still play in this app session. */
  public isIdleAnimationActive(): boolean {
    return !this.dismissed;
  }

  /**
   * Marks the remote as used once in the current app session.
   * Returns true on the first transition from active -> dismissed, false on subsequent calls.
   */
  public markRemoteUsed(): boolean {
    if (this.dismissed) return false;
    this.dismissed = true;
    return true;
  }
}

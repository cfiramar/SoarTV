/**
 * Pure, DOM-free context resolver, transition debouncer, and presentation helpers for the
 * SoarTV Companion Remote "Dynamic" tab.
 *
 * Why: Isolates Smart Priority context resolution, 350ms Top-Bar transition debouncing, Pin/Lock
 * freezing, conditional Gaming PC visibility, and "Ends at HH:mm" / search-history formatting
 * so every rule is 100% deterministic and unit-tested in Vitest.
 */

import type {
  DynamicSettingSearchItem,
  DynamicSettingSection,
  TvLiveState,
  TvPlaybackState,
  TvStatus,
} from './TvRemoteService';

export type DynamicContextKind =
  | 'modal'
  | 'focused_input'
  | 'game_stream'
  | 'reels_login'
  | 'reels_player'
  | 'media_video'
  | 'media_music'
  | 'soartv_search'
  | 'soartv_home'
  | 'soartv_gaming'
  | 'soartv_settings'
  | 'soartv_smarthome'
  | 'soartv_apps'
  | 'soartv_reels'
  | 'tv_standby'
  | 'fallback';

export interface ResolvedDynamicContext {
  kind: DynamicContextKind;
  label: string;
  subLabel: string;
  urgent: boolean;
  showBackgroundMiniPlayer: boolean;
}

export type GamingPcActionMode = 'hidden' | 'wake_only' | 'unlock_only' | 'wake_and_unlock';

export const DYNAMIC_TRANSITION_DEBOUNCE_MS = 350;
export const MAX_SEARCH_HISTORY_ITEMS = 12;

/**
 * Resolves the highest-priority Dynamic screen context from live TV state following Smart Priority:
 * 1) Active TV Modal
 * 2) Focused Text Input (outside SoarTV Search / Settings searchable leaf, which own dedicated inputs)
 * 3) Active PC Game Stream (`GameStreamActivity`)
 * 4) Foreground Video / Reels Playing
 * 5) Active SoarTV Launcher Screen (with optional background Now-Playing mini-bar)
 * 6) Foreground Music App (or background music when outside SoarTV)
 * 7) Standby / Fallback Quick Actions
 */
export function resolveDynamicContext(
  live: TvLiveState | null | undefined,
  enabledTabs?: TvStatus['enabledTabs']
): ResolvedDynamicContext {
  if (!live) {
    return {
      kind: 'fallback',
      label: 'Connecting to TV',
      subLabel: 'Waiting for live TV state',
      urgent: false,
      showBackgroundMiniPlayer: false,
    };
  }

  if (live.screenOn === false) {
    return {
      kind: 'tv_standby',
      label: 'TV Standby',
      subLabel: 'Screen is off',
      urgent: false,
      showBackgroundMiniPlayer: false,
    };
  }

  const ctx = live.tvContext;
  const playback = live.playback;
  const activeScreen = typeof live.activeScreen === 'number' ? live.activeScreen : 1;
  const hostAttached = ctx ? ctx.hostAttached !== false : true;
  const fgPkg = (ctx?.foregroundPackage || '').trim().toLowerCase();
  const fgCat = (ctx?.category || '').trim().toLowerCase();
  const reelsEnabled = enabledTabs ? enabledTabs.reels === true : false;
  const gamingEnabled = enabledTabs ? enabledTabs.gaming !== false : true;
  const smarthomeEnabled = enabledTabs ? enabledTabs.smarthome !== false : true;

  // 1. Active TV Modal (Trakt/Stremio QR, Hold-OK menu, Sleep Timer, Pairing approval)
  if (live.activeModal?.active) {
    return {
      kind: 'modal',
      label: live.activeModal.title || 'Action on TV',
      subLabel: 'TV prompt active',
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
  }

  // When HomeActivity is actively attached/resumed on TV (`hostAttached === true`),
  // SoarTV Launcher is authoritatively in the foreground even if an accessibility
  // snapshot file (`tv_context.json`) still holds a prior app (e.g. Android TV Settings).
  const isSoarTvLauncherFg =
    ctx && typeof ctx.hostAttached === 'boolean'
      ? ctx.hostAttached
      : !fgPkg || fgPkg === 'io.soartv' || fgCat === 'launcher';

  // 2. Focused Text Input in ANY app — except SoarTV Search (screen 0) and Settings Search (screen 6),
  //    which already embed specialized search boxes natively inside their Dynamic views.
  if (live.focusedInput?.active) {
    const inputPkg = (live.focusedInput.packageName || '').trim().toLowerCase();
    const isSoarTvSearchField =
      isSoarTvLauncherFg &&
      (activeScreen === 0 || (activeScreen === 6 && Boolean(ctx?.settingsSearchActive))) &&
      (!inputPkg || inputPkg === 'io.soartv');
    if (!isSoarTvSearchField) {
      return {
        kind: 'focused_input',
        label: live.focusedInput.appLabel ? `Typing · ${live.focusedInput.appLabel}` : 'TV Text Input',
        subLabel: live.focusedInput.isPassword ? 'Password field' : 'Live keyboard sync',
        urgent: true,
        showBackgroundMiniPlayer: false,
      };
    }
  }

  // 3. Active PC Game Stream (`GameStreamActivity`)
  if (live.activeGameStream?.active) {
    return {
      kind: 'game_stream',
      label: live.activeGameStream.title ? `Playing · ${live.activeGameStream.title}` : 'Playing PC Game',
      subLabel: 'Live Game Stream',
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
  }

  // 4a. Reels TV Sign-In or Full-Screen Reels Player
  if (reelsEnabled && live.reelsActive?.loginActive) {
    return {
      kind: 'reels_login',
      label: 'Reels TV Sign-In',
      subLabel: 'Account setup helper',
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
  }
  if (reelsEnabled && live.reelsActive?.playerActive) {
    return {
      kind: 'reels_player',
      label: 'Watching Reels',
      subLabel: 'Shared TV Feed',
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
  }

  const playbackRunning =
    Boolean(playback?.active) && (playback?.state === 'playing' || playback?.state === 'buffering');
  const playbackPresent =
    Boolean(playback?.active) &&
    (playback?.state === 'playing' || playback?.state === 'paused' || playback?.state === 'buffering');
  const playbackPkg = (playback?.packageName || '').trim().toLowerCase();
  const isForegroundVideoApp = !isSoarTvLauncherFg && (fgCat === 'video' || Boolean(ctx?.isStremio));
  const isForegroundMusicApp = !isSoarTvLauncherFg && fgCat === 'music';

  // 4b. Foreground Video Playing (or paused inside a video player app like Stremio / YouTube / Netflix)
  if (
    !isSoarTvLauncherFg &&
    ((playbackPresent && !playback?.isMusic && (isForegroundVideoApp || (fgPkg && fgPkg === playbackPkg))) ||
      (isForegroundVideoApp && playbackPresent))
  ) {
    const appName = playback?.appLabel || ctx?.appLabel || 'Video';
    return {
      kind: 'media_video',
      label: playback?.state === 'paused' ? `Paused · ${appName}` : `Playing · ${appName}`,
      subLabel: playback?.title || '',
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
  }

  // 5. Active SoarTV Launcher Screen (with compact background Now-Playing mini-bar if audio/media is running)
  if (isSoarTvLauncherFg) {
    const showMini = playbackRunning;
    if (ctx?.sideShelfOpen) {
      return {
        kind: 'soartv_apps',
        label: 'Favorite Apps Shelf',
        subLabel: 'Quick launch & manage',
        urgent: false,
        showBackgroundMiniPlayer: showMini,
      };
    }
    switch (activeScreen) {
      case 0:
        return {
          kind: 'soartv_search',
          label: 'Search',
          subLabel: 'Instant actions & media',
          urgent: false,
          showBackgroundMiniPlayer: showMini,
        };
      case 1:
        return {
          kind: 'soartv_home',
          label: ctx?.subTab === 1 ? 'Home · Movies' : 'Home · TV Shows',
          subLabel: 'Browse & launch in Stremio',
          urgent: false,
          showBackgroundMiniPlayer: showMini,
        };
      case 2:
        return {
          kind: 'soartv_apps',
          label: 'Apps',
          subLabel: 'Search & manage installed apps',
          urgent: false,
          showBackgroundMiniPlayer: showMini,
        };
      case 3:
        if (gamingEnabled) {
          return {
            kind: 'soartv_gaming',
            label: 'Gaming',
            subLabel: 'Controllers, PC & library',
            urgent: false,
            showBackgroundMiniPlayer: showMini,
          };
        }
        break;
      case 4:
        if (reelsEnabled) {
          return {
            kind: 'soartv_reels',
            label: 'Reels',
            subLabel: 'Shared social feed',
            urgent: false,
            showBackgroundMiniPlayer: showMini,
          };
        }
        break;
      case 5:
        if (smarthomeEnabled) {
          return {
            kind: 'soartv_smarthome',
            label: 'Smart Home',
            subLabel: 'Devices & routines',
            urgent: false,
            showBackgroundMiniPlayer: showMini,
          };
        }
        break;
      case 6:
        return {
          kind: 'soartv_settings',
          label: ctx?.settingsSearchActive && ctx.settingsSearchTitle
            ? `Settings · ${ctx.settingsSearchTitle}`
            : 'Settings',
          subLabel: 'Search & toggle TV settings',
          urgent: false,
          showBackgroundMiniPlayer: showMini,
        };
      default:
        break;
    }
    return {
      kind: 'soartv_home',
      label: 'Home',
      subLabel: 'Browse & launch in Stremio',
      urgent: false,
      showBackgroundMiniPlayer: showMini,
    };
  }

  // 6. Foreground Music App or Background Music/Media outside SoarTV
  if (isForegroundMusicApp || (playbackPresent && playback?.isMusic)) {
    const appName = playback?.appLabel || ctx?.appLabel || 'Music';
    return {
      kind: 'media_music',
      label: playback?.state === 'paused' ? `Paused · ${appName}` : `Listening · ${appName}`,
      subLabel: playback?.title || '',
      urgent: false,
      showBackgroundMiniPlayer: false,
    };
  }

  // Video app open in foreground even before playback session starts (e.g. browsing Stremio / YouTube)
  if (isForegroundVideoApp) {
    return {
      kind: 'media_video',
      label: ctx?.appLabel || 'Video App',
      subLabel: 'Playback & subtitle controls',
      urgent: false,
      showBackgroundMiniPlayer: false,
    };
  }

  // Native Android TV Settings foreground
  if (fgCat === 'settings') {
    return {
      kind: 'soartv_settings',
      label: 'TV Settings',
      subLabel: 'Search SoarTV Settings',
      urgent: false,
      showBackgroundMiniPlayer: playbackRunning,
    };
  }

  // 7. Fallback Quick Actions
  return {
    kind: 'fallback',
    label: ctx?.appLabel ? `Active · ${ctx.appLabel}` : 'Dynamic Remote',
    subLabel: 'Quick TV actions',
    urgent: false,
    showBackgroundMiniPlayer: playbackRunning,
  };
}

/**
 * Stateful debouncer preventing rapid TV Top-Bar flickers (`350ms` default), while letting
 * urgent contexts (`modal`, `focused_input`, `game_stream`, `media_video`) and Pin/Lock act immediately.
 */
export class DynamicContextDebouncer {
  private committed: ResolvedDynamicContext | null = null;
  private pendingKind: DynamicContextKind | null = null;
  private pendingSinceMs = 0;
  private pinned = false;
  private readonly debounceMs: number;

  public constructor(debounceMs: number = DYNAMIC_TRANSITION_DEBOUNCE_MS) {
    this.debounceMs = Math.max(0, debounceMs);
  }

  public isPinned(): boolean {
    return this.pinned;
  }

  public setPinned(nextPinned: boolean): void {
    this.pinned = nextPinned;
    if (!nextPinned) {
      this.pendingKind = null;
      this.pendingSinceMs = 0;
    }
  }

  public getCurrent(): ResolvedDynamicContext | null {
    return this.committed;
  }

  public update(candidate: ResolvedDynamicContext, nowMs: number = Date.now()): ResolvedDynamicContext {
    if (!this.committed) {
      this.committed = candidate;
      this.pendingKind = null;
      this.pendingSinceMs = 0;
      return this.committed;
    }

    if (this.pinned) {
      return this.committed;
    }

    if (candidate.kind === this.committed.kind) {
      this.committed = candidate;
      this.pendingKind = null;
      this.pendingSinceMs = 0;
      return this.committed;
    }

    if (candidate.urgent || this.debounceMs === 0) {
      this.committed = candidate;
      this.pendingKind = null;
      this.pendingSinceMs = 0;
      return this.committed;
    }

    if (this.pendingKind !== candidate.kind) {
      this.pendingKind = candidate.kind;
      this.pendingSinceMs = nowMs;
      return this.committed;
    }

    if (nowMs - this.pendingSinceMs >= this.debounceMs) {
      this.committed = candidate;
      this.pendingKind = null;
      this.pendingSinceMs = 0;
    }
    return this.committed;
  }
}

/**
 * Classifies which Gaming PC Wake / Unlock button(s) should be shown on the Gaming Dynamic screen.
 * Hides Wake/Unlock completely when the PC is already awake and unlocked.
 */
export function classifyGamingPcActionMode(
  awake?: boolean,
  locked?: boolean
): GamingPcActionMode {
  if (awake === false) {
    return locked === false ? 'wake_only' : 'wake_and_unlock';
  }
  if (awake === true && locked === true) {
    return 'unlock_only';
  }
  return 'hidden';
}

/**
 * Formats millisecond playback timestamps (`MM:SS` or `H:MM:SS`).
 */
export function formatMediaClock(ms: number): string {
  const safeSec = Math.max(0, Math.floor((ms || 0) / 1000));
  const h = Math.floor(safeSec / 3600);
  const m = Math.floor((safeSec % 3600) / 60);
  const s = safeSec % 60;
  const mm = String(m).padStart(2, '0');
  const ss = String(s).padStart(2, '0');
  return h > 0 ? `${h}:${mm}:${ss}` : `${m}:${ss}`;
}

/**
 * Computes percentage progress (`0..100`) from position and duration milliseconds.
 */
export function computeProgressPercent(positionMs: number, durationMs: number): number {
  if (!durationMs || durationMs <= 0) return 0;
  const pct = (Math.max(0, positionMs || 0) / durationMs) * 100;
  return Math.max(0, Math.min(100, Math.round(pct * 10) / 10));
}

/**
 * Formats projected finish clock time (`"Ends at 22:48"`) from remaining playback duration,
 * or `""` when duration is unknown or finished.
 */
export function formatEndsAtClock(
  positionMs: number,
  durationMs: number,
  nowMs: number = Date.now()
): string {
  if (!durationMs || durationMs <= 0) return '';
  const rem = durationMs - Math.max(0, positionMs || 0);
  if (rem < 15_000) return '';
  const endDate = new Date(nowMs + rem);
  const hh = String(endDate.getHours()).padStart(2, '0');
  const mm = String(endDate.getMinutes()).padStart(2, '0');
  return `Ends at ${hh}:${mm}`;
}

/**
 * Prepends a new query to search history with case-insensitive deduplication and max cap.
 */
export function mergeSearchHistory(
  existing: string[],
  rawQuery: string,
  maxItems: number = MAX_SEARCH_HISTORY_ITEMS
): string[] {
  const clean = (rawQuery || '').trim();
  if (clean.length < 2) return existing || [];
  const lower = clean.toLowerCase();
  const filtered = (existing || []).filter(
    (item) => typeof item === 'string' && item.trim().length > 0 && item.trim().toLowerCase() !== lower
  );
  return [clean, ...filtered].slice(0, Math.max(1, maxItems));
}

/**
 * Helper checking whether a playback snapshot represents active Stremio playback.
 */
export function isStremioPlayback(playback?: TvPlaybackState | null, ctxPkg?: string): boolean {
  if (playback?.isStremio) return true;
  const p = (playback?.packageName || ctxPkg || '').trim().toLowerCase();
  return p === 'com.stremio.one' || p === 'com.stremio.tv';
}

const SETTINGS_SECTION_FALLBACK_ORDER: Array<{ id: string; title: string; ids: Set<string> }> = [
  {
    id: 'sec_tv',
    title: 'TV & CONNECTIVITY',
    ids: new Set(['network_internet', 'display_sound', 'channels_inputs', 'remotes_accessories']),
  },
  {
    id: 'sec_soartv',
    title: 'SOARTV',
    ids: new Set(['home_appearance', 'gaming_settings', 'smarthome_settings']),
  },
  {
    id: 'sec_system',
    title: 'ACCOUNTS & SYSTEM',
    ids: new Set(['users', 'apps_privacy', 'system_settings', 'initial_setup']),
  },
];

/**
 * Groups top-level Settings items into the exact 3 TV Settings sections (`TV & CONNECTIVITY`,
 * `SOARTV`, `ACCOUNTS & SYSTEM`, plus `GET STARTED` when onboarding is incomplete).
 * Prefers server-provided `sections` and falls back deterministically by canonical node ID.
 */
export function groupSettingsIntoSections(
  items: DynamicSettingSearchItem[],
  serverSections?: DynamicSettingSection[]
): DynamicSettingSection[] {
  if (Array.isArray(serverSections) && serverSections.length > 0) {
    const valid = serverSections.filter((s) => s && Array.isArray(s.items) && s.items.length > 0);
    if (valid.length > 0) return valid;
  }
  if (!Array.isArray(items) || items.length === 0) return [];

  const buckets = new Map<string, DynamicSettingSection>();
  const ensureBucket = (id: string, title: string): DynamicSettingSection => {
    let existing = buckets.get(id);
    if (!existing) {
      existing = { id, title, items: [] };
      buckets.set(id, existing);
    }
    return existing;
  };

  for (const item of items) {
    if (item.sectionId && item.sectionTitle) {
      ensureBucket(item.sectionId, item.sectionTitle).items.push(item);
      continue;
    }
    const matched = SETTINGS_SECTION_FALLBACK_ORDER.find((sec) => sec.ids.has(item.id));
    if (matched) {
      ensureBucket(matched.id, matched.title).items.push(item);
    } else {
      ensureBucket('sec_system', 'ACCOUNTS & SYSTEM').items.push(item);
    }
  }

  const orderedIds = ['sec_setup', 'sec_tv', 'sec_soartv', 'sec_system'];
  const out: DynamicSettingSection[] = [];
  for (const id of orderedIds) {
    const sec = buckets.get(id);
    if (sec && sec.items.length > 0) {
      out.push(sec);
      buckets.delete(id);
    }
  }
  for (const extra of buckets.values()) {
    if (extra.items.length > 0) out.push(extra);
  }
  return out;
}

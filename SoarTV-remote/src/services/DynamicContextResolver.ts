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
  RemoteRole,
  TvLiveState,
  TvPlaybackState,
  TvStatus,
} from './TvRemoteService';

export type DynamicContextKind =
  | 'modal'
  | 'focused_input'
  | 'game_stream'
  | 'mirror_active'
  | 'stremio_streams'
  | 'media_video'
  | 'media_music'
  | 'soartv_search'
  | 'soartv_home'
  | 'soartv_gaming'
  | 'soartv_settings'
  | 'soartv_smarthome'
  | 'soartv_apps'
  | 'soartv_mirror'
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
 * 4) Foreground Video / Mirror Playing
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
  const mirrorEnabled = enabledTabs ? enabledTabs.mirror !== false : true;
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

  // 4a. Active Phone Mirroring or Cast Photo/Video Viewer (`PhoneMirrorActivity`)
  if (mirrorEnabled && live.mirrorActive?.active) {
    const mode = live.mirrorActive.mode || 'waiting';
    const label =
      mode === 'screen'
        ? `Mirroring · ${live.mirrorActive.deviceName || 'Phone'}`
        : mode === 'photo'
          ? live.mirrorActive.mediaTitle || 'Cast Photo'
          : mode === 'video'
            ? live.mirrorActive.mediaTitle || 'Cast Video'
            : 'Phone Mirroring Ready';
    return {
      kind: 'mirror_active',
      label,
      subLabel: mode === 'screen' ? 'Live Screen Mirroring' : 'TV Mirror Receiver Active',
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
  const isStremioFg = !isSoarTvLauncherFg && (Boolean(ctx?.isStremio) || fgPkg === 'com.stremio.one');
  const isForegroundVideoApp = !isSoarTvLauncherFg && (fgCat === 'video' || Boolean(ctx?.isStremio));
  const isForegroundMusicApp = !isSoarTvLauncherFg && fgCat === 'music';
  const stremioUi = live.stremioUi;
  const stremioMode = (stremioUi?.mode || '').trim().toLowerCase();
  const stremioInPlayerUi = stremioMode === 'player' || stremioMode === 'subtitles';
  const stremioStreamsVisible = !isSoarTvLauncherFg && stremioMode === 'streams';

  // 4a-bis. Stremio Torrent / Stream Selection Screen (before playback starts).
  // Also stay in `stremio_streams` while Stremio is opening/loading a detail page with no active
  // playback yet, avoiding a brief flash of a stuck "Browsing Stremio" media-playing screen.
  if ((stremioStreamsVisible && !playbackRunning) || (isStremioFg && !playbackPresent && !stremioInPlayerUi)) {
    return {
      kind: 'stremio_streams',
      label: stremioUi?.title || 'Loading Streams',
      subLabel: stremioUi?.episodeLabel || 'Loading available streams in Stremio',
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
  }

  // 4b. Foreground Video / Streaming App OR Active Video MediaSession outside SoarTV Launcher.
  //     Stays locked on `media_video` even if a system/vendor overlay daemon (e.g. TV Agent Service
  //     or Droidlogic System) briefly emits a window event while Stremio/Netflix/YouTube is playing.
  const isDifferentVideoApp =
    isForegroundVideoApp && Boolean(fgPkg) && Boolean(playbackPkg) && fgPkg !== playbackPkg;
  const activeNonMusicPlayback = playbackPresent && !playback?.isMusic && fgCat !== 'settings';
  if (!isSoarTvLauncherFg && (isForegroundVideoApp || activeNonMusicPlayback)) {
    const usePlayback = activeNonMusicPlayback && !isDifferentVideoApp;
    const appName = (usePlayback ? playback?.appLabel : '') || ctx?.appLabel || 'Video';
    return {
      kind: 'media_video',
      label: usePlayback
        ? playback?.state === 'paused'
          ? `Paused · ${appName}`
          : `Playing · ${appName}`
        : appName,
      subLabel: usePlayback ? playback?.title || '' : 'Playback, subtitles & room controls',
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
  }

  // 5. Active SoarTV Launcher Screen (with compact background Now-Playing mini-bar if audio/media is running)
  if (isSoarTvLauncherFg) {
    const showMini = playbackRunning;
    // Favorite Apps Side-Shelf lives exclusively on Home (activeScreen === 1);
    // opening the Gaming Settings Side-Shelf (activeScreen === 3) must keep Remote on Gaming.
    if (ctx?.sideShelfOpen && activeScreen === 1) {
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
        if (mirrorEnabled) {
          return {
            kind: 'soartv_mirror',
            label: 'Phone Mirroring',
            subLabel: 'Mirror Android & iPhone to TV',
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
 * Returns a new games array sorted by most recently played first (`lastPlayedAt` descending),
 * preserving the incoming TV order for unplayed or tied games.
 */
export function sortGamesByLastPlayed<T extends { lastPlayedAt?: number }>(games: readonly T[]): T[] {
  return games
    .map((item, idx) => ({ item, idx }))
    .sort((a, b) => {
      const ta = typeof a.item.lastPlayedAt === 'number' && Number.isFinite(a.item.lastPlayedAt) ? a.item.lastPlayedAt : 0;
      const tb = typeof b.item.lastPlayedAt === 'number' && Number.isFinite(b.item.lastPlayedAt) ? b.item.lastPlayedAt : 0;
      if (ta !== tb) return tb - ta;
      return a.idx - b.idx;
    })
    .map((entry) => entry.item);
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

export type UnifiedDockTabId = 'home' | 'apps' | 'gaming' | 'mirror' | 'smarthome' | 'settings';

export interface UnifiedTabTapDecision {
  targetTab: UnifiedDockTabId;
  closeSearchOverlay: boolean;
  openPhoneLocalSmartHome: boolean;
  closePhoneLocalSmartHome: boolean;
  sendTvKey?: 'home' | 'apps' | 'gaming' | 'mirror' | 'smarthome' | 'settings';
  forceRootView: boolean;
  dismissGameStreamHudOnly: boolean;
  restoreGameStreamHud: boolean;
  clearSettingsSearch: boolean;
  clearAppsFilter: boolean;
}

/**
 * Returns visible bottom nav-bar tabs in exact TV Top-Bar order:
 * `Home`, `Apps`, `Gaming` (optional), `Mirror` (default on, hideable), `Smart Home` (optional), `Settings` (non-Guest).
 */
export function resolveUnifiedDockTabs(
  enabledTabs?: TvStatus['enabledTabs'],
  role?: RemoteRole | ''
): UnifiedDockTabId[] {
  const gaming = enabledTabs ? enabledTabs.gaming !== false : true;
  const mirror = enabledTabs ? enabledTabs.mirror !== false : true;
  const smarthome = enabledTabs ? enabledTabs.smarthome !== false : true;

  const tabs: UnifiedDockTabId[] = ['home', 'apps'];
  if (gaming) tabs.push('gaming');
  if (mirror) tabs.push('mirror');
  if (smarthome) tabs.push('smarthome');
  if (role !== 'GUEST') tabs.push('settings');
  return tabs;
}

/**
 * Maps any resolved Dynamic TV context to the bottom dock tab that should be highlighted.
 * Transient overlays (`modal`, `focused_input`, `soartv_search`) preserve the caller's active tab.
 */
export function resolveDockTabForDynamicContext(
  kind: DynamicContextKind,
  fallbackTab: UnifiedDockTabId = 'home'
): UnifiedDockTabId {
  switch (kind) {
    case 'soartv_home':
    case 'stremio_streams':
    case 'media_video':
    case 'media_music':
    case 'tv_standby':
    case 'fallback':
      return 'home';
    case 'soartv_apps':
      return 'apps';
    case 'soartv_gaming':
    case 'game_stream':
      return 'gaming';
    case 'soartv_mirror':
    case 'mirror_active':
      return 'mirror';
    case 'soartv_smarthome':
      return 'smarthome';
    case 'soartv_settings':
      return 'settings';
    case 'modal':
    case 'focused_input':
    case 'soartv_search':
    default:
      return fallbackTab;
  }
}

/**
 * Computes what happens when the user taps a tab in the unified Dynamic bottom nav-bar:
 * - Tapping a different tab navigates the TV straight to that screen and shows its Dynamic view.
 * - Re-tapping the already active tab returns to its "root/basic" form (e.g., Home while playing
 *   a movie returns TV to Home + shows TV Shows/Movies selector; Gaming during an active PC game
 *   stream safely switches the phone to Gaming library without terminating the running game).
 */
export function resolveUnifiedTabTapDecision(opts: {
  tappedTab: UnifiedDockTabId;
  currentActiveTab: UnifiedDockTabId;
  currentContextKind: DynamicContextKind;
  remoteSearchOpen: boolean;
  gamingStreamHudDismissed: boolean;
  phoneLocalSmartHomeOpen?: boolean;
}): UnifiedTabTapDecision {
  const {
    tappedTab,
    currentActiveTab,
    currentContextKind,
    remoteSearchOpen,
    gamingStreamHudDismissed,
    phoneLocalSmartHomeOpen = false,
  } = opts;

  if (remoteSearchOpen && tappedTab === currentActiveTab) {
    return {
      targetTab: tappedTab,
      closeSearchOverlay: true,
      openPhoneLocalSmartHome: false,
      closePhoneLocalSmartHome: false,
      forceRootView: false,
      dismissGameStreamHudOnly: false,
      restoreGameStreamHud: false,
      clearSettingsSearch: false,
      clearAppsFilter: false,
    };
  }

  // Smart Home tab is strictly phone-local so turning on AC / lights NEVER interrupts
  // a movie, game, or app playing on the TV screen. Re-tapping Smart Home closes it cleanly.
  if (tappedTab === 'smarthome') {
    if (phoneLocalSmartHomeOpen && !remoteSearchOpen && currentContextKind !== 'soartv_smarthome') {
      return {
        targetTab: resolveDockTabForDynamicContext(currentContextKind, 'home'),
        closeSearchOverlay: true,
        openPhoneLocalSmartHome: false,
        closePhoneLocalSmartHome: true,
        forceRootView: false,
        dismissGameStreamHudOnly: false,
        restoreGameStreamHud: false,
        clearSettingsSearch: false,
        clearAppsFilter: false,
      };
    }
    return {
      targetTab: 'smarthome',
      closeSearchOverlay: true,
      openPhoneLocalSmartHome: true,
      closePhoneLocalSmartHome: false,
      forceRootView: false,
      dismissGameStreamHudOnly: false,
      restoreGameStreamHud: false,
      clearSettingsSearch: false,
      clearAppsFilter: false,
    };
  }

  const isRetap = !remoteSearchOpen && !phoneLocalSmartHomeOpen && tappedTab === currentActiveTab;

  if (tappedTab === 'gaming' && currentContextKind === 'game_stream') {
    if (isRetap && !gamingStreamHudDismissed) {
      return {
        targetTab: 'gaming',
        closeSearchOverlay: true,
        openPhoneLocalSmartHome: false,
        closePhoneLocalSmartHome: true,
        forceRootView: true,
        dismissGameStreamHudOnly: true,
        restoreGameStreamHud: false,
        clearSettingsSearch: false,
        clearAppsFilter: false,
      };
    }
    return {
      targetTab: 'gaming',
      closeSearchOverlay: true,
      openPhoneLocalSmartHome: false,
      closePhoneLocalSmartHome: true,
      forceRootView: false,
      dismissGameStreamHudOnly: false,
      restoreGameStreamHud: true,
      clearSettingsSearch: false,
      clearAppsFilter: false,
    };
  }

  // Returning from phone-local Smart Home to the currently active live TV tab (e.g. a playing movie
  // on Home) simply closes the phone overlay without kicking the TV back to Home!
  const liveDockTab = resolveDockTabForDynamicContext(currentContextKind, 'home');
  if (phoneLocalSmartHomeOpen && tappedTab === liveDockTab) {
    return {
      targetTab: tappedTab,
      closeSearchOverlay: true,
      openPhoneLocalSmartHome: false,
      closePhoneLocalSmartHome: true,
      forceRootView: false,
      dismissGameStreamHudOnly: false,
      restoreGameStreamHud: false,
      clearSettingsSearch: false,
      clearAppsFilter: false,
    };
  }

  return {
    targetTab: tappedTab,
    closeSearchOverlay: true,
    openPhoneLocalSmartHome: false,
    closePhoneLocalSmartHome: true,
    sendTvKey: tappedTab,
    forceRootView: isRetap || tappedTab === 'home',
    dismissGameStreamHudOnly: false,
    restoreGameStreamHud: false,
    clearSettingsSearch: tappedTab === 'settings',
    clearAppsFilter: tappedTab === 'apps',
  };
}

/**
 * Returns `true` when on-screen `-` / `+` volume buttons should be shown (mobile web browsers /
 * iPhone Safari PWA where physical hardware volume keys cannot be intercepted). Inside the native
 * Android APK, physical phone volume keys control the TV so on-screen `+/-` buttons stay hidden.
 */
export function shouldShowOnScreenVolumeSteppers(isNativeApk: boolean): boolean {
  return !isNativeApk;
}

export type ContextualThumbActionId =
  | 'toggle_home_subtab'
  | 'toggle_hidden_apps'
  | 'open_gaming_settings'
  | 'open_mirror_options'
  | 'open_smart_routines'
  | 'toggle_mute';

export type ContextualThumbIconId = 'tv' | 'film' | 'eye' | 'eye_off' | 'sliders' | 'clock' | 'mute' | 'unmute';

export interface ContextualThumbActionSpec {
  id: ContextualThumbActionId;
  label: string;
  icon: ContextualThumbIconId;
  active: boolean;
  ariaLabel: string;
}

/**
 * Resolves the single contextual action button shown opposite the Back orb next to the centered OK pad.
 * Returns `null` on views that do not need a secondary thumb action (e.g., Settings, Search, Standby).
 */
export function resolveContextualThumbAction(opts: {
  displayKind: DynamicContextKind;
  homeSubTab: 'tv' | 'movie';
  showHiddenApps: boolean;
  muted?: boolean;
}): ContextualThumbActionSpec | null {
  switch (opts.displayKind) {
    case 'media_video':
    case 'media_music':
    case 'stremio_streams':
    case 'game_stream': {
      const isMuted = Boolean(opts.muted);
      return {
        id: 'toggle_mute',
        label: isMuted ? 'Unmute' : 'Mute',
        icon: isMuted ? 'unmute' : 'mute',
        active: isMuted,
        ariaLabel: isMuted ? 'Unmute TV audio' : 'Mute TV audio',
      };
    }
    case 'soartv_home': {
      const isMovie = opts.homeSubTab === 'movie';
      return {
        id: 'toggle_home_subtab',
        label: isMovie ? 'Movies' : 'Shows',
        icon: isMovie ? 'film' : 'tv',
        active: false,
        ariaLabel: isMovie ? 'Showing Movies. Tap to switch to TV Shows' : 'Showing TV Shows. Tap to switch to Movies',
      };
    }
    case 'soartv_apps':
      return {
        id: 'toggle_hidden_apps',
        label: 'Hidden',
        icon: opts.showHiddenApps ? 'eye_off' : 'eye',
        active: opts.showHiddenApps,
        ariaLabel: opts.showHiddenApps ? 'Hide hidden apps' : 'Show hidden apps',
      };
    case 'soartv_gaming':
      return {
        id: 'open_gaming_settings',
        label: 'PC & Ctrl',
        icon: 'sliders',
        active: false,
        ariaLabel: 'PC and Controllers Settings',
      };
    case 'soartv_mirror':
    case 'mirror_active':
      return {
        id: 'open_mirror_options',
        label: 'Options',
        icon: 'sliders',
        active: false,
        ariaLabel: 'Phone Mirroring Options and AirPlay',
      };
    case 'soartv_smarthome':
      return {
        id: 'open_smart_routines',
        label: 'Routines',
        icon: 'clock',
        active: false,
        ariaLabel: 'Quick Smart Home Routines',
      };
    default:
      return null;
  }
}

/**
 * Parses a Stremio subtitle delay readout (e.g. `"0.0s"`, `"+0.3s"`, `"-1.2s"`, `"\u22120.5s"`,
 * `"-250ms"`) into exact integer tenths of a second (`0.1s` native step) to avoid IEEE-754
 * floating-point drift during rapid `+0.1s` / `-0.1s` taps.
 */
export function parseSubtitleDelayTenths(label: string | null | undefined): number {
  const clean = String(label ?? '')
    .trim()
    .replace(/\u2212/g, '-')
    .replace(/\s+/g, '');
  if (!clean) return 0;
  const msMatch = clean.match(/^([+-]?\d+(?:\.\d+)?)ms$/i);
  if (msMatch) {
    const ms = Number(msMatch[1]);
    return Number.isFinite(ms) ? Math.sign(ms) * Math.round(Math.abs(ms) / 100) || 0 : 0;
  }
  const secMatch = clean.match(/^([+-]?\d+(?:\.\d+)?)s?$/i);
  if (secMatch) {
    const sec = Number(secMatch[1]);
    return Number.isFinite(sec) ? Math.sign(sec) * Math.round(Math.abs(sec) * 10) || 0 : 0;
  }
  return 0;
}

/**
 * Formats integer tenths of a second into a consistent subtitle delay label:
 * `0 -> "0.0s"`, `3 -> "+0.3s"`, `-2 -> "-0.2s"`.
 */
export function formatSubtitleDelayTenths(tenths: number): string {
  const safe = Number.isFinite(tenths) ? Math.round(tenths) : 0;
  if (safe === 0) return '0.0s';
  const sign = safe > 0 ? '+' : '-';
  const absTenths = Math.abs(safe);
  const whole = Math.floor(absTenths / 10);
  const frac = absTenths % 10;
  return `${sign}${whole}.${frac}s`;
}

/**
 * Decides whether a downward swipe on a bottom-sheet modal (with a `.sheet-handle`) should
 * dismiss the modal based on total downward distance (`deltaY` px) and release velocity (`px/ms`).
 */
export function shouldDismissSheetSwipe(deltaY: number, velocityPxPerMs: number): boolean {
  if (!Number.isFinite(deltaY) || deltaY <= 0) return false;
  const vel = Number.isFinite(velocityPxPerMs) ? velocityPxPerMs : 0;
  return deltaY >= 68 || (deltaY >= 28 && vel >= 0.42);
}

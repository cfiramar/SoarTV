/**
 * Modular OOP Controller for the SoarTV Companion Remote "Dynamic" tab (`#tab-dynamic`).
 *
 * Why: Keeps all 11 context-aware Dynamic views, diff-signature rendering, touch long-press
 * handling, virtual mouse stream pad, Stremio subtitle/delay bridge, screenshot preview/save,
 * Home accordion/lazy-genre browser, unified action-completion search, Settings search/toggles,
 * and controller pairing/editing cleanly encapsulated away from `remoteApp.ts`.
 */

import type {
  DynamicControllerScanResponse,
  DynamicHomeCatalogResponse,
  DynamicHomeContinueItem,
  DynamicHomePickItem,
  DynamicInstalledAppItem,
  DynamicScreenshotResult,
  DynamicSearchResponse,
  DynamicSearchSuggestion,
  DynamicSettingSearchItem,
  DynamicSettingSection,
  DynamicSubtitleSnapshot,
  GamingControllerTelemetry,
  GamingStatus,
  RemoteRole,
  SmartHomeDevice,
  SmartHomeRoutineId,
  TvActiveModal,
  TvFocusedInput,
  TvLiveState,
  TvRemoteService,
  TvStatus,
} from '../services/TvRemoteService';
import {
  DynamicContextDebouncer,
  DynamicContextKind,
  ResolvedDynamicContext,
  classifyGamingPcActionMode,
  computeProgressPercent,
  formatEndsAtClock,
  formatMediaClock,
  groupSettingsIntoSections,
  isStremioPlayback,
  mergeSearchHistory,
  resolveDynamicContext,
} from '../services/DynamicContextResolver';

export interface DynamicHostBridge {
  getService(): TvRemoteService;
  getStatus(): TvStatus | null;
  getRole(): RemoteRole | '';
  getGamingStatus(): GamingStatus | null;
  getSmartHomeDevices(): SmartHomeDevice[];
  isDynamicTabActive(): boolean;
  sendKey(key: string): void;
  launchApp(pkg: string): void;
  toggleTvPower(): void;
  runSmartRoutine(routineId: SmartHomeRoutineId): void;
  toggleSmartDevice(deviceId: string): void;
  openSmartDeviceSheet(deviceId: string): void;
  wakeGamingLaptop(): void;
  openGamingPcSheet(): void;
  unlockWithBiometricOrSheet(): void;
  launchGamingItem(gameId: string, title: string): void;
  refreshGamingStatus(force?: boolean): Promise<GamingStatus | null>;
  triggerReelsAction(action: string): void;
  openTvModalExternalLink(): void;
  copyTvModalCode(): void;
  triggerTvModalAction(actionId: string): void;
  startVoiceSearch(onTranscript: (text: string) => void): void;
  showToast(message: string): void;
  saveScreenshotNative?(base64Png: string, filename: string): { ok: boolean; uri?: string; displayName?: string } | null;
  shareScreenshotNative?(uri: string): void;
  readStorage(key: string): string;
  writeStorage(key: string, val: string): void;
}

const DYN_STORAGE_SEARCH_HISTORY = 'soartv_dyn_search_history';

const DYN_ICONS = {
  pin: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="M12 17v5"/><path d="M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1z"/></svg>',
  back: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="M9 14 4 9l5-5"/><path d="M4 9h10.5a5.5 5.5 0 0 1 5.5 5.5v0a5.5 5.5 0 0 1-5.5 5.5H11"/></svg>',
  home: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="m3 9 9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/><polyline points="9 22 9 12 15 12 15 22"/></svg>',
  play: '<svg class="icon icon-lg" viewBox="0 0 24 24"><polygon points="6 4 20 12 6 20 6 4"/></svg>',
  pause: '<svg class="icon icon-lg" viewBox="0 0 24 24"><rect x="6" y="4" width="4" height="16" rx="1"/><rect x="14" y="4" width="4" height="16" rx="1"/></svg>',
  rewind: '<svg class="icon icon-md" viewBox="0 0 24 24"><polygon points="11 19 2 12 11 5 11 19"/><polygon points="22 19 13 12 22 5 22 19"/></svg>',
  forward: '<svg class="icon icon-md" viewBox="0 0 24 24"><polygon points="13 19 22 12 13 5 13 19"/><polygon points="2 19 11 12 2 5 2 19"/></svg>',
  prev: '<svg class="icon icon-md" viewBox="0 0 24 24"><polygon points="19 20 9 12 19 4 19 20"/><line x1="5" y1="19" x2="5" y2="5"/></svg>',
  next: '<svg class="icon icon-md" viewBox="0 0 24 24"><polygon points="5 4 15 12 5 20 5 4"/><line x1="19" y1="5" x2="19" y2="19"/></svg>',
  volDown: '<svg class="icon icon-sm" viewBox="0 0 24 24"><line x1="5" y1="12" x2="19" y2="12"/></svg>',
  volUp: '<svg class="icon icon-sm" viewBox="0 0 24 24"><line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/></svg>',
  mute: '<svg class="icon icon-sm" viewBox="0 0 24 24"><polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5"/><line x1="23" y1="9" x2="17" y2="15"/><line x1="17" y1="9" x2="23" y2="15"/></svg>',
  unmute: '<svg class="icon icon-sm" viewBox="0 0 24 24"><polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5"/><path d="M15.54 8.46a5 5 0 0 1 0 7.07"/><path d="M19.07 4.93a10 10 0 0 1 0 14.14"/></svg>',
  captions: '<svg class="icon icon-sm" viewBox="0 0 24 24"><rect x="2" y="5" width="20" height="14" rx="2"/><path d="M7 15h4"/><path d="M13 15h4"/><path d="M7 11h2"/><path d="M11 11h6"/></svg>',
  camera: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="M14.5 4h-5L7 7H4a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-3l-2.5-3z"/><circle cx="12" cy="13" r="3"/></svg>',
  moon: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z"/></svg>',
  clock: '<svg class="icon icon-sm" viewBox="0 0 24 24"><circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 16 14"/></svg>',
  search: '<svg class="icon icon-sm" viewBox="0 0 24 24"><circle cx="11" cy="11" r="7.5"/><line x1="20.5" y1="20.5" x2="16.4" y2="16.4"/></svg>',
  mic: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3Z"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><line x1="12" y1="19" x2="12" y2="22"/></svg>',
  sparkles: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="m12 3-1.912 5.813a2 2 0 0 1-1.275 1.275L3 12l5.813 1.912a2 2 0 0 1 1.275 1.275L12 21l1.912-5.813a2 2 0 0 1 1.275-1.275L21 12l-5.813-1.912a2 2 0 0 1-1.275-1.275L12 3Z"/></svg>',
  chevron: '<svg class="icon icon-sm" viewBox="0 0 24 24"><polyline points="6 9 12 15 18 9"/></svg>',
  gamepad: '<svg class="icon icon-sm" viewBox="0 0 24 24"><line x1="6" y1="12" x2="10" y2="12"/><line x1="8" y1="10" x2="8" y2="14"/><rect x="2" y="6" width="20" height="12" rx="4"/></svg>',
  power: '<svg class="icon icon-md" viewBox="0 0 24 24"><path d="M18.36 6.64a9 9 0 1 1-12.73 0"/><line x1="12" y1="2" x2="12" y2="12"/></svg>',
  bolt: '<svg class="icon icon-sm" viewBox="0 0 24 24"><polygon points="13 2 3 14 12 14 11 22 21 10 12 10 13 2"/></svg>',
  lock: '<svg class="icon icon-sm" viewBox="0 0 24 24"><rect x="3" y="11" width="18" height="11" rx="2"/><path d="M7 11V7a5 5 0 0 1 10 0v4"/></svg>',
  sliders: '<svg class="icon icon-sm" viewBox="0 0 24 24"><line x1="4" y1="21" x2="4" y2="14"/><line x1="4" y1="10" x2="4" y2="3"/><line x1="12" y1="21" x2="12" y2="12"/><line x1="12" y1="8" x2="12" y2="3"/><line x1="20" y1="21" x2="20" y2="16"/><line x1="20" y1="12" x2="20" y2="3"/><line x1="1" y1="14" x2="7" y2="14"/><line x1="9" y1="8" x2="15" y2="8"/><line x1="17" y1="16" x2="23" y2="16"/></svg>',
  apps: '<svg class="icon icon-sm" viewBox="0 0 24 24"><rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/></svg>',
  more: '<svg class="icon icon-sm" viewBox="0 0 24 24"><circle cx="12" cy="12" r="1.4"/><circle cx="19" cy="12" r="1.4"/><circle cx="5" cy="12" r="1.4"/></svg>',
  mouse: '<svg class="icon icon-sm" viewBox="0 0 24 24"><rect x="6" y="3" width="12" height="18" rx="6"/><line x1="12" y1="7" x2="12" y2="11"/></svg>',
  plus: '<svg class="icon icon-sm" viewBox="0 0 24 24"><line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/></svg>',
};

function dynEsc(raw?: string | null): string {
  return String(raw ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

export class DynamicTabController {
  private readonly bridge: DynamicHostBridge;
  private readonly debouncer = new DynamicContextDebouncer();

  private latestLive: TvLiveState | null = null;
  private currentContext: ResolvedDynamicContext | null = null;
  private lastEnteredKind: DynamicContextKind | '' = '';
  private lastRenderedKind: DynamicContextKind | '' = '';
  private lastBodySig = '';

  // Search view state
  private searchQuery = '';
  private searchHistory: string[] = [];
  private searchResponse: DynamicSearchResponse | null = null;
  private searchDebounceTimer: ReturnType<typeof setTimeout> | null = null;
  private searchMirrorTimer: ReturnType<typeof setTimeout> | null = null;

  // Home view state
  private homeSubTab: 'tv' | 'movie' = 'tv';
  private homeCatalog: DynamicHomeCatalogResponse | null = null;
  private homeCatalogLoading = false;
  private homeLastFetchedAt = 0;
  private homeExpandedSections: Record<string, boolean> = {
    continue: true,
    watchlist: false,
    recommended: false,
    trending: false,
    all: false,
  };
  private homeExpandedGenres: Record<string, boolean> = {};
  private homeGenreItems: Record<string, DynamicHomePickItem[]> = {};
  private homeGenreLoading: Record<string, boolean> = {};
  private activeHomeActionTarget: {
    rowType: string;
    key: string;
    title: string;
    watched: boolean;
    onWatchlist: boolean;
  } | null = null;

  // Media / Subtitles / Screenshot state
  private subtitleState: DynamicSubtitleSnapshot | null = null;
  private subtitlePollTimer: ReturnType<typeof setTimeout> | null = null;
  private lastScreenshotUrl = '';
  private lastScreenshotNativeUri = '';
  private lastScreenshotBlob: Blob | null = null;
  private screenshotBusy = false;

  // Settings view state
  private settingsQuery = '';
  private settingsResults: DynamicSettingSearchItem[] = [];
  private settingsSections: DynamicSettingSection[] = [];
  private settingsDebounceTimer: ReturnType<typeof setTimeout> | null = null;

  // Apps view state
  private appsFilter = '';
  private installedApps: DynamicInstalledAppItem[] = [];
  private appsLoadedAt = 0;
  private activeAppManageTarget: DynamicInstalledAppItem | null = null;

  // Gaming Controllers sheet state
  private controllerScanState: DynamicControllerScanResponse | null = null;
  private controllerScanTimer: ReturnType<typeof setInterval> | null = null;
  private editingController: GamingControllerTelemetry | null = null;
  private editingControllerColor = '#3B82F6';

  // Stream virtual mouse state
  private mouseLastX = 0;
  private mouseLastY = 0;
  private mouseDragging = false;
  private mouseMoved = false;
  private mousePendingDx = 0;
  private mousePendingDy = 0;
  private mouseFlushTimer: ReturnType<typeof setTimeout> | null = null;

  // Long-press helper
  private longPressTimer: ReturnType<typeof setTimeout> | null = null;
  private longPressTriggered = false;

  public constructor(bridge: DynamicHostBridge) {
    this.bridge = bridge;
    this.loadSearchHistory();
  }

  public isActiveAndHandlingModal(): boolean {
    return this.bridge.isDynamicTabActive() && this.currentContext?.kind === 'modal';
  }

  public isActiveAndHandlingFocusedInput(): boolean {
    return (
      this.bridge.isDynamicTabActive() &&
      (this.currentContext?.kind === 'focused_input' ||
        this.currentContext?.kind === 'soartv_search' ||
        this.currentContext?.kind === 'soartv_settings')
    );
  }

  public onTabActivated(): void {
    this.lastBodySig = '';
    this.lastEnteredKind = '';
    if (this.latestLive) {
      this.onLiveState(this.latestLive, true);
    } else {
      this.render();
    }
  }

  public onLiveState(live: TvLiveState, forceImmediate: boolean = false): void {
    this.latestLive = live;
    const status = this.bridge.getStatus();
    const candidate = resolveDynamicContext(live, status?.enabledTabs);
    const resolved = forceImmediate
      ? this.commitImmediate(candidate)
      : this.debouncer.update(candidate, Date.now());
    this.currentContext = resolved;

    if (live.tvContext && (live.tvContext.subTab === 0 || live.tvContext.subTab === 1)) {
      const tvSub: 'tv' | 'movie' = live.tvContext.subTab === 1 ? 'movie' : 'tv';
      if (tvSub !== this.homeSubTab && resolved.kind === 'soartv_home') {
        this.homeSubTab = tvSub;
        this.homeGenreItems = {};
        void this.loadHomeCatalog(true);
      }
    }

    if (!this.bridge.isDynamicTabActive()) {
      return;
    }

    if (resolved.kind !== this.lastEnteredKind) {
      this.lastEnteredKind = resolved.kind;
      this.onContextEntered(resolved.kind);
    }
    this.render();
  }

  private commitImmediate(candidate: ResolvedDynamicContext): ResolvedDynamicContext {
    if (this.debouncer.isPinned() && this.debouncer.getCurrent()) {
      return this.debouncer.getCurrent()!;
    }
    const prevPinned = this.debouncer.isPinned();
    this.debouncer.setPinned(false);
    const res = this.debouncer.update({ ...candidate, urgent: true }, Date.now());
    this.debouncer.setPinned(prevPinned);
    return res;
  }

  private onContextEntered(kind: DynamicContextKind): void {
    this.lastBodySig = '';
    if (kind === 'soartv_home') {
      void this.loadHomeCatalog(false);
    } else if (kind === 'soartv_gaming') {
      void this.bridge.refreshGamingStatus(false);
    } else if (kind === 'soartv_settings') {
      void this.fetchSettingsResults(this.settingsQuery);
    } else if (kind === 'soartv_apps') {
      void this.loadInstalledApps(false);
    } else if (kind === 'soartv_search') {
      const liveQ = this.latestLive?.focusedInput?.active ? this.latestLive.focusedInput.text : '';
      if (liveQ && !this.searchQuery) {
        this.searchQuery = liveQ;
        void this.fetchSearchSuggestions(liveQ, true);
      }
    } else if (kind === 'media_video') {
      if (isStremioPlayback(this.latestLive?.playback, this.latestLive?.tvContext?.foregroundPackage)) {
        void this.refreshSubtitleSnapshot();
      }
    }
  }

  public onExternalDataUpdated(): void {
    if (!this.bridge.isDynamicTabActive()) return;
    this.lastBodySig = '';
    this.render();
  }

  public openPlaybackFromMini(): void {
    const pb = this.latestLive?.playback;
    if (!pb?.active) return;
    const targetKind: DynamicContextKind =
      this.latestLive?.tvContext?.category === 'music' ? 'media_music' : 'media_video';
    this.debouncer.setPinned(true);
    this.currentContext = {
      kind: targetKind,
      label: pb.appLabel || 'Now Playing',
      subLabel: pb.title || '',
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
    this.lastBodySig = '';
    this.render();
  }

  public async toggleGamePause(): Promise<void> {
    const ok = await this.bridge.getService().toggleGamePause();
    this.bridge.showToast(ok ? 'Sent Pause / Resume (Esc)' : 'No active PC game to pause');
  }

  public closeControllersSheet(): void {
    document.getElementById('sheet-controllers')?.classList.remove('visible');
    this.stopControllerScanPolling();
  }

  public togglePin(): void {
    const next = !this.debouncer.isPinned();
    this.debouncer.setPinned(next);
    this.bridge.showToast(next ? 'Dynamic view pinned' : 'Auto-updating with TV');
    if (!next && this.latestLive) {
      this.onLiveState(this.latestLive, true);
    } else {
      this.renderHeaderOnly();
    }
  }

  public render(): void {
    const root = document.getElementById('tab-dynamic');
    if (!root) return;

    const ctx = this.currentContext || resolveDynamicContext(this.latestLive, this.bridge.getStatus()?.enabledTabs);
    this.currentContext = ctx;
    this.renderHeaderOnly();
    this.renderBackgroundMiniBar(ctx);

    const stage = document.getElementById('dynStage');
    if (!stage) return;

    const kind = ctx.kind;
    const isSameKind = kind === this.lastRenderedKind;

    // Preserve focused text inputs cleanly for interactive text screens
    if (isSameKind && (kind === 'soartv_search' || kind === 'soartv_settings' || kind === 'soartv_apps' || kind === 'focused_input')) {
      this.updateInteractiveSubView(kind);
      return;
    }

    const sig = this.computeViewSignature(kind);
    if (isSameKind && sig === this.lastBodySig) {
      return;
    }
    this.lastRenderedKind = kind;
    this.lastBodySig = sig;

    switch (kind) {
      case 'soartv_search':
        stage.innerHTML = this.renderSearchViewHtml();
        this.bindSearchViewEvents();
        break;
      case 'soartv_home':
        stage.innerHTML = this.renderHomeViewHtml();
        this.bindHomeLongPressEvents();
        break;
      case 'media_video':
        stage.innerHTML = this.renderMediaVideoViewHtml();
        break;
      case 'media_music':
        stage.innerHTML = this.renderMediaMusicViewHtml();
        break;
      case 'soartv_gaming':
        stage.innerHTML = this.renderGamingLibraryViewHtml();
        break;
      case 'game_stream':
        stage.innerHTML = this.renderGameStreamHudHtml();
        this.bindVirtualMousePadEvents();
        break;
      case 'soartv_settings':
        stage.innerHTML = this.renderSettingsViewHtml();
        this.bindSettingsViewEvents();
        break;
      case 'soartv_smarthome':
        stage.innerHTML = this.renderSmartHomeMirrorHtml();
        break;
      case 'soartv_apps':
        stage.innerHTML = this.renderAppsMirrorHtml();
        this.bindAppsViewEvents();
        break;
      case 'focused_input':
        stage.innerHTML = this.renderFocusedInputInlineHtml();
        this.bindFocusedInputEvents();
        break;
      case 'modal':
        stage.innerHTML = this.renderTvModalInlineHtml();
        break;
      case 'reels_player':
      case 'reels_login':
      case 'soartv_reels':
        stage.innerHTML = this.renderReelsDynamicHtml(kind);
        break;
      case 'tv_standby':
        stage.innerHTML = this.renderStandbyHtml();
        break;
      case 'fallback':
      default:
        stage.innerHTML = this.renderFallbackHtml();
        break;
    }
  }

  private renderHeaderOnly(): void {
    const labelEl = document.getElementById('dynContextLabel');
    const pinBtn = document.getElementById('dynPinBtn');
    const dotEl = document.getElementById('dynContextDot');
    const ctx = this.currentContext;
    if (labelEl && ctx) {
      labelEl.textContent = ctx.label;
    }
    const pinned = this.debouncer.isPinned();
    if (pinBtn) {
      pinBtn.classList.toggle('is-pinned', pinned);
      pinBtn.setAttribute('aria-pressed', pinned ? 'true' : 'false');
      pinBtn.setAttribute('title', pinned ? 'Unpin Dynamic View' : 'Pin Current View');
    }
    if (dotEl) {
      dotEl.classList.toggle('is-pinned', pinned);
    }
  }

  private renderBackgroundMiniBar(ctx: ResolvedDynamicContext): void {
    const el = document.getElementById('dynBgMiniBar');
    if (!el) return;
    const pb = this.latestLive?.playback;
    if (!ctx.showBackgroundMiniPlayer || !pb?.active) {
      el.style.display = 'none';
      return;
    }
    const isPlaying = pb.state === 'playing' || pb.state === 'buffering';
    el.style.display = 'flex';
    el.innerHTML = `
      <div class="dyn-mini-meta" onclick="dynOpenPlaybackFromMini()">
        <span class="dyn-mini-app">${dynEsc(pb.appLabel || 'Now Playing')}</span>
        <span class="dyn-mini-title">${dynEsc(pb.title || 'Playing')}</span>
      </div>
      <div class="dyn-mini-actions">
        <button type="button" class="dyn-mini-btn" onclick="dynMediaCmd('toggle')" aria-label="${isPlaying ? 'Pause' : 'Play'}">
          ${isPlaying ? DYN_ICONS.pause : DYN_ICONS.play}
        </button>
      </div>
    `;
  }

  private computeViewSignature(kind: DynamicContextKind): string {
    const live = this.latestLive;
    switch (kind) {
      case 'media_video':
      case 'media_music': {
        const pb = live?.playback;
        const au = live?.audio;
        const sl = live?.sleepTimer;
        return [
          kind,
          pb?.state,
          pb?.title,
          pb?.subtitle,
          pb?.packageName,
          Math.floor((pb?.positionMs || 0) / 1000),
          pb?.durationMs,
          au?.volumePercent,
          au?.muted,
          sl?.minutesLeft,
          this.subtitleState?.delayLabel,
          this.screenshotBusy,
        ].join('|');
      }
      case 'soartv_home':
        return JSON.stringify({
          sub: this.homeSubTab,
          loading: this.homeCatalogLoading,
          exp: this.homeExpandedSections,
          gExp: this.homeExpandedGenres,
          gKeys: Object.keys(this.homeGenreItems).map((k) => `${k}:${this.homeGenreItems[k].length}`),
          cw: this.homeCatalog?.continueWatching?.length ?? 0,
          wl: this.homeCatalog?.watchList?.length ?? 0,
          rec: this.homeCatalog?.recommended?.length ?? 0,
          tr: this.homeCatalog?.trending?.length ?? 0,
        });
      case 'soartv_gaming': {
        const g = this.bridge.getGamingStatus();
        return JSON.stringify({
          awake: g?.awake,
          locked: g?.locked,
          ctrls: (g?.allKnownControllers || g?.controllers || []).map((c) => `${c.descriptor}:${c.name}:${c.color}:${c.connected}:${c.batteryPercent}`),
          cp: (g?.continuePlaying || []).map((x) => x.id),
          games: (g?.games || []).filter((x) => !x.hidden && x.category !== 'system').length,
        });
      }
      case 'game_stream': {
        const g = this.bridge.getGamingStatus();
        return [
          live?.activeGameStream?.gameId,
          live?.activeGameStream?.title,
          live?.audio?.volumePercent,
          live?.audio?.muted,
          g?.batteryPercent,
          g?.controllers?.length,
          this.screenshotBusy,
        ].join('|');
      }
      case 'soartv_smarthome':
        return JSON.stringify(
          this.bridge.getSmartHomeDevices().map((d) => `${d.id}:${d.isOn}:${d.statusText}`)
        );
      case 'modal':
        return JSON.stringify(live?.activeModal || {});
      default:
        return `${kind}|${live?.tvContext?.appLabel || ''}|${live?.screenOn}`;
    }
  }

  private updateInteractiveSubView(kind: DynamicContextKind): void {
    if (kind === 'soartv_search') {
      const resultsEl = document.getElementById('dynSearchResults');
      if (resultsEl) resultsEl.innerHTML = this.renderSearchResultsInnerHtml();
    } else if (kind === 'soartv_settings') {
      const listEl = document.getElementById('dynSettingsResults');
      if (listEl) listEl.innerHTML = this.renderSettingsResultsInnerHtml();
      const subEl = document.getElementById('dynSettingsLeafBanner');
      if (subEl) {
        const leafActive = Boolean(this.latestLive?.tvContext?.settingsSearchActive);
        subEl.style.display = leafActive ? 'flex' : 'none';
        subEl.textContent = leafActive
          ? `Filtering TV list: ${this.latestLive?.tvContext?.settingsSearchTitle || 'Settings'}`
          : '';
      }
    } else if (kind === 'soartv_apps') {
      const gridEl = document.getElementById('dynAppsGrid');
      if (gridEl) gridEl.innerHTML = this.renderAppsGridInnerHtml();
    }
  }

  // ============================================================================
  // VIEW 1: UNIFIED SEARCH + DIRECT-EXECUTE ACTION COMPLETIONS
  // ============================================================================

  private renderSearchViewHtml(): string {
    return `
      <div class="dyn-section">
        <form class="dyn-search-bar lg-sm" onsubmit="event.preventDefault(); dynSubmitSearch();">
          <span class="dyn-search-icon">${DYN_ICONS.search}</span>
          <input id="dynSearchInput" class="dyn-search-input" type="search" inputmode="search"
            autocomplete="off" autocorrect="on" enterkeyhint="search"
            placeholder="Search apps, shows, movies, settings, games..."
            value="${dynEsc(this.searchQuery)}" />
          <button id="dynSearchClearBtn" type="button" class="dyn-icon-pill" style="display:${this.searchQuery ? 'inline-flex' : 'none'};" onclick="dynClearSearch()" aria-label="Clear">&times;</button>
          <button type="button" class="dyn-icon-pill" onclick="dynVoiceSearch()" aria-label="Voice search">${DYN_ICONS.mic}</button>
        </form>
        <div id="dynSearchResults" class="dyn-stack">${this.renderSearchResultsInnerHtml()}</div>
      </div>
    `;
  }

  private renderSearchResultsInnerHtml(): string {
    const q = this.searchQuery.trim();
    if (!q) {
      if (this.searchHistory.length === 0) {
        return `<div class="dyn-empty-card lg-sm">Start typing to launch apps, jump straight to TV settings, open shows in Stremio, launch PC games, or toggle Smart Home devices.</div>`;
      }
      return `
        <div class="dyn-group-label">
          <span>Recent Searches</span>
          <button type="button" class="dyn-text-link" onclick="dynClearSearchHistory()">Clear</button>
        </div>
        <div class="dyn-chips-wrap">
          ${this.searchHistory
            .map(
              (h) =>
                `<button type="button" class="dyn-history-chip lg-sm" onclick="dynPickHistory('${dynEsc(h)}')">${DYN_ICONS.clock}<span>${dynEsc(h)}</span></button>`
            )
            .join('')}
        </div>
      `;
    }

    const res = this.searchResponse;
    if (!res || res.query.toLowerCase() !== q.toLowerCase()) {
      return `<div class="dyn-empty-card lg-sm">Finding instant actions for "${dynEsc(q)}"...</div>`;
    }

    const groups: string[] = [];
    if (res.apps.length > 0) {
      groups.push(this.renderSuggestionGroup('Apps · 1-Tap Launch', res.apps));
    }
    if (res.media.length > 0) {
      groups.push(this.renderSuggestionGroup('Shows & Movies · Open in Stremio', res.media));
    }
    if (res.settings.length > 0) {
      groups.push(this.renderSuggestionGroup('Settings · Jump Directly', res.settings));
    }
    if (res.games.length > 0) {
      groups.push(this.renderSuggestionGroup('PC Games · Launch', res.games));
    }
    if (res.smarthome.length > 0) {
      groups.push(this.renderSuggestionGroup('Smart Home · Execute', res.smarthome));
    }

    const extras: string[] = [];
    if (res.youtube.length > 0) {
      extras.push(
        `<button type="button" class="btn" style="flex:1;" onclick="dynExecYoutube('${dynEsc(q)}')">YouTube: ${dynEsc(q)}</button>`
      );
    }
    if (res.geminiAvailable) {
      extras.push(
        `<button type="button" class="btn btn-blue" style="flex:1;" onclick="dynAskGemini('${dynEsc(q)}')">${DYN_ICONS.sparkles}<span>Ask Gemini</span></button>`
      );
    }
    if (extras.length > 0) {
      groups.push(`<div class="input-row" style="margin-top:4px;">${extras.join('')}</div>`);
    }

    if (groups.length === 0) {
      return `<div class="dyn-empty-card lg-sm">No direct matches yet. Press Search to run full search on TV.</div>`;
    }
    return groups.join('');
  }

  private renderSuggestionGroup(title: string, items: DynamicSearchSuggestion[]): string {
    const cards = items
      .map((item) => {
        const thumb = item.poster || item.imageUrl;
        const badgeIcon =
          item.type === 'app'
            ? DYN_ICONS.apps
            : item.type === 'setting'
              ? DYN_ICONS.sliders
              : item.type === 'game'
                ? DYN_ICONS.gamepad
                : item.type.startsWith('smarthome')
                  ? DYN_ICONS.bolt
                  : DYN_ICONS.play;
        const ctaLabel =
          item.type === 'app'
            ? 'Open'
            : item.type === 'media'
              ? 'Stremio'
              : item.type === 'setting'
                ? item.rowType === 'toggle'
                  ? item.checked
                    ? 'On'
                    : 'Off'
                  : 'Open'
                : item.type === 'game'
                  ? 'Play'
                  : 'Run';
        return `
          <button type="button" class="dyn-action-row lg-sm" onclick="dynExecuteSuggestion('${dynEsc(item.type)}','${dynEsc(item.id)}','${dynEsc(item.title)}','${dynEsc(item.stremioLink || '')}','${dynEsc(item.encodedPath || '')}','${dynEsc(item.kind || '')}','${dynEsc(item.imdbId || '')}','${dynEsc(item.rowType || '')}')">
            ${
              thumb
                ? `<img class="dyn-action-thumb" src="${dynEsc(thumb)}" alt="" loading="lazy" />`
                : `<span class="dyn-action-icon">${badgeIcon}</span>`
            }
            <span class="dyn-action-copy">
              <span class="dyn-action-title">${dynEsc(item.title)}</span>
              <span class="dyn-action-sub">${dynEsc(item.subtitle)}</span>
            </span>
            <span class="dyn-action-pill">${dynEsc(ctaLabel)}</span>
          </button>
        `;
      })
      .join('');
    return `<div class="dyn-group-label"><span>${dynEsc(title)}</span></div><div class="dyn-stack">${cards}</div>`;
  }

  private bindSearchViewEvents(): void {
    const input = document.getElementById('dynSearchInput') as HTMLInputElement | null;
    if (!input) return;
    input.addEventListener('input', () => {
      this.searchQuery = input.value;
      const clr = document.getElementById('dynSearchClearBtn');
      if (clr) clr.style.display = this.searchQuery ? 'inline-flex' : 'none';
      this.scheduleLiveSearch(this.searchQuery);
    });
  }

  private scheduleLiveSearch(q: string): void {
    const trimmed = q.trim();
    if (this.searchMirrorTimer) clearTimeout(this.searchMirrorTimer);
    this.searchMirrorTimer = setTimeout(() => {
      void this.bridge.getService().updateTvInputField(trimmed, false);
    }, 180);

    if (this.searchDebounceTimer) clearTimeout(this.searchDebounceTimer);
    if (!trimmed) {
      this.searchResponse = null;
      this.updateInteractiveSubView('soartv_search');
      return;
    }
    this.updateInteractiveSubView('soartv_search');
    // Fast local suggestions first (~15ms), then remote Cinemeta media (~220ms)
    this.searchDebounceTimer = setTimeout(() => {
      void this.fetchSearchSuggestions(trimmed, false).then(() => {
        if (this.searchQuery.trim() === trimmed && trimmed.length >= 2) {
          void this.fetchSearchSuggestions(trimmed, true);
        }
      });
    }, 140);
  }

  private async fetchSearchSuggestions(q: string, includeRemote: boolean): Promise<void> {
    try {
      const res = await this.bridge.getService().getSearchSuggestions(q, includeRemote);
      if (this.searchQuery.trim().toLowerCase() === q.trim().toLowerCase()) {
        this.searchResponse = res;
        this.updateInteractiveSubView('soartv_search');
      }
    } catch {
      // Keep UI calm on transient LAN error
    }
  }

  public submitSearch(): void {
    const q = this.searchQuery.trim();
    if (!q) return;
    this.recordSearchHistory(q);
    void this.bridge.getService().updateTvInputField(q, true);
    void this.fetchSearchSuggestions(q, true);
  }

  public clearSearch(): void {
    this.searchQuery = '';
    this.searchResponse = null;
    const input = document.getElementById('dynSearchInput') as HTMLInputElement | null;
    if (input) {
      input.value = '';
      input.focus();
    }
    const clr = document.getElementById('dynSearchClearBtn');
    if (clr) clr.style.display = 'none';
    void this.bridge.getService().updateTvInputField('', false);
    this.updateInteractiveSubView('soartv_search');
  }

  public pickSearchHistory(q: string): void {
    this.searchQuery = q;
    const input = document.getElementById('dynSearchInput') as HTMLInputElement | null;
    if (input) input.value = q;
    this.scheduleLiveSearch(q);
  }

  public clearSearchHistory(): void {
    this.searchHistory = [];
    this.bridge.writeStorage(DYN_STORAGE_SEARCH_HISTORY, '');
    this.updateInteractiveSubView('soartv_search');
  }

  public async executeSuggestion(
    type: string,
    id: string,
    title: string,
    stremioLink: string,
    encodedPath: string,
    kind: string,
    imdbId: string,
    rowType: string
  ): Promise<void> {
    if (this.searchQuery.trim()) this.recordSearchHistory(this.searchQuery.trim());
    if (type === 'app') {
      this.bridge.launchApp(id);
    } else if (type === 'media') {
      await this.bridge.getService().openHomeItem({
        rowType: 'search',
        key: id,
        uri: stremioLink,
        title,
        kind: kind || 'tv',
        imdbId,
      });
      this.bridge.showToast(`Opening ${title} in Stremio`);
    } else if (type === 'setting') {
      await this.bridge.getService().performSettingsAction(rowType === 'toggle' ? 'toggle' : 'jump', encodedPath);
      this.bridge.showToast(rowType === 'toggle' ? `Toggled ${title}` : `Opened ${title}`);
      if (rowType === 'toggle') void this.fetchSearchSuggestions(this.searchQuery, false);
    } else if (type === 'game') {
      this.bridge.launchGamingItem(id, title);
    } else if (type === 'smarthome_device') {
      this.bridge.toggleSmartDevice(id);
    } else if (type === 'smarthome_routine') {
      this.bridge.runSmartRoutine(id as SmartHomeRoutineId);
    }
  }

  public execYoutubeSearch(q: string): void {
    this.recordSearchHistory(q);
    void this.bridge.getService().sendMediaAction('youtube_search', { query: q });
    this.bridge.showToast(`Opening YouTube: ${q}`);
  }

  public async askGeminiFromDynamic(q: string): Promise<void> {
    this.recordSearchHistory(q);
    this.bridge.showToast('Asking Gemini AI...');
    try {
      const res = await this.bridge.getService().askGeminiAi(q, true);
      this.bridge.showToast(res.summary || 'Gemini result sent to TV');
    } catch {
      this.bridge.showToast('Gemini AI unavailable');
    }
  }

  public triggerVoiceSearch(): void {
    this.bridge.startVoiceSearch((transcript) => {
      this.searchQuery = transcript;
      const input = document.getElementById('dynSearchInput') as HTMLInputElement | null;
      if (input) input.value = transcript;
      this.recordSearchHistory(transcript);
      void this.bridge.getService().updateTvInputField(transcript, true);
      void this.fetchSearchSuggestions(transcript, true);
    });
  }

  private loadSearchHistory(): void {
    try {
      const raw = this.bridge.readStorage(DYN_STORAGE_SEARCH_HISTORY);
      const parsed = raw ? JSON.parse(raw) : [];
      this.searchHistory = Array.isArray(parsed) ? parsed.filter((x) => typeof x === 'string') : [];
    } catch {
      this.searchHistory = [];
    }
  }

  private recordSearchHistory(q: string): void {
    this.searchHistory = mergeSearchHistory(this.searchHistory, q);
    this.bridge.writeStorage(DYN_STORAGE_SEARCH_HISTORY, JSON.stringify(this.searchHistory));
  }

  // ============================================================================
  // VIEW 2: HOME SCREEN BROWSER (SYNCED TOGGLE + COLLAPSIBLE ROWS + GENRES)
  // ============================================================================

  public async loadHomeCatalog(force: boolean = false): Promise<void> {
    if (this.homeCatalogLoading) return;
    if (!force && this.homeCatalog && Date.now() - this.homeLastFetchedAt < 12_000) return;
    this.homeCatalogLoading = true;
    try {
      const res = await this.bridge.getService().getHomeCatalog(this.homeSubTab);
      if (res && res.ok) {
        this.homeCatalog = res;
        this.homeSubTab = res.subTab === 'movie' ? 'movie' : 'tv';
        this.homeLastFetchedAt = Date.now();
      }
    } catch {
      // Retain cached catalog on network hiccup
    } finally {
      this.homeCatalogLoading = false;
      this.lastBodySig = '';
      if (this.bridge.isDynamicTabActive() && this.currentContext?.kind === 'soartv_home') {
        this.render();
      }
    }
  }

  public setHomeSubTab(next: 'tv' | 'movie'): void {
    if (this.homeSubTab === next) return;
    this.homeSubTab = next;
    this.homeGenreItems = {};
    this.homeExpandedGenres = {};
    this.bridge.sendKey(next === 'movie' ? 'subtab_movie' : 'subtab_tv');
    this.lastBodySig = '';
    this.render();
    void this.loadHomeCatalog(true);
  }

  public toggleHomeSection(sectionKey: string): void {
    this.homeExpandedSections[sectionKey] = !this.homeExpandedSections[sectionKey];
    this.lastBodySig = '';
    this.render();
  }

  public async toggleHomeGenreRow(genreKey: string): Promise<void> {
    const nextOpen = !this.homeExpandedGenres[genreKey];
    this.homeExpandedGenres[genreKey] = nextOpen;
    this.lastBodySig = '';
    this.render();
    if (nextOpen && !this.homeGenreItems[genreKey] && !this.homeGenreLoading[genreKey]) {
      this.homeGenreLoading[genreKey] = true;
      try {
        const res = await this.bridge.getService().getHomeGenreRow(this.homeSubTab, genreKey, 24);
        this.homeGenreItems[genreKey] = Array.isArray(res.items) ? res.items : [];
      } catch {
        this.homeGenreItems[genreKey] = [];
      } finally {
        this.homeGenreLoading[genreKey] = false;
        this.lastBodySig = '';
        if (this.bridge.isDynamicTabActive() && this.currentContext?.kind === 'soartv_home') {
          this.render();
        }
      }
    }
  }

  private renderHomeViewHtml(): string {
    const cat = this.homeCatalog;
    const isTv = this.homeSubTab === 'tv';
    const toggleHtml = `
      <div class="dyn-segment lg-sm" role="tablist" aria-label="Media type">
        <button type="button" class="dyn-seg-btn${isTv ? ' active' : ''}" onclick="dynSetHomeSubTab('tv')">TV Shows</button>
        <button type="button" class="dyn-seg-btn${!isTv ? ' active' : ''}" onclick="dynSetHomeSubTab('movie')">Movies</button>
      </div>
    `;

    if (!cat && this.homeCatalogLoading) {
      return `${toggleHtml}<div class="dyn-empty-card lg-sm">Loading your Home screen rows...</div>`;
    }

    const cw = cat?.continueWatching || [];
    const wl = cat?.watchList || [];
    const rec = cat?.recommended || [];
    const tr = cat?.trending || [];
    const genres = cat?.genres || [];

    const sections = [
      this.renderAccordionSection(
        'continue',
        'Continue Watching',
        cw.length,
        cw.length > 0
          ? `<div class="dyn-poster-row">${cw.map((it) => this.renderContinueCardHtml(it)).join('')}</div>`
          : '<div class="dyn-row-empty">Nothing in progress yet.</div>'
      ),
      this.renderAccordionSection(
        'watchlist',
        'Watch List',
        wl.length,
        wl.length > 0
          ? `<div class="dyn-poster-row">${wl.map((p) => this.renderPickCardHtml(p, 'watchlist')).join('')}</div>`
          : '<div class="dyn-row-empty">Your Watch List is empty.</div>'
      ),
      this.renderAccordionSection(
        'recommended',
        'Recommended',
        rec.length,
        rec.length > 0
          ? `<div class="dyn-poster-row">${rec.map((p) => this.renderPickCardHtml(p, 'recommended')).join('')}</div>`
          : '<div class="dyn-row-empty">Recommendations warming up on TV...</div>'
      ),
      this.renderAccordionSection(
        'trending',
        'Trending',
        tr.length,
        tr.length > 0
          ? `<div class="dyn-poster-row">${tr.map((p) => this.renderPickCardHtml(p, 'trending')).join('')}</div>`
          : '<div class="dyn-row-empty">Trending items loading...</div>'
      ),
      this.renderAccordionSection(
        'all',
        'All Genres',
        genres.length,
        genres.length > 0
          ? `<div class="dyn-genres-stack">${genres
              .map((g) => {
                const open = Boolean(this.homeExpandedGenres[g.key]);
                const items = this.homeGenreItems[g.key];
                const loading = Boolean(this.homeGenreLoading[g.key]);
                const body = open
                  ? loading
                    ? '<div class="dyn-row-empty">Loading...</div>'
                    : items && items.length > 0
                      ? `<div class="dyn-poster-row">${items.map((p) => this.renderPickCardHtml(p, `genre:${g.key}`)).join('')}</div>`
                      : '<div class="dyn-row-empty">No items in this genre yet.</div>'
                  : '';
                return `
                  <div class="dyn-sub-genre">
                    <button type="button" class="dyn-genre-toggle${open ? ' open' : ''}" onclick="dynToggleHomeGenre('${dynEsc(g.key)}')">
                      <span>${dynEsc(g.label)}</span>
                      <span class="dyn-chev">${DYN_ICONS.chevron}</span>
                    </button>
                    ${body}
                  </div>
                `;
              })
              .join('')}</div>`
          : '<div class="dyn-row-empty">No genres configured.</div>'
      ),
    ];

    return `<div class="dyn-stack">${toggleHtml}${sections.join('')}</div>`;
  }

  private renderAccordionSection(key: string, title: string, count: number, contentHtml: string): string {
    const open = Boolean(this.homeExpandedSections[key]);
    return `
      <section class="dyn-accordion lg-sm${open ? ' open' : ''}">
        <button type="button" class="dyn-acc-head" onclick="dynToggleHomeSection('${dynEsc(key)}')">
          <span class="dyn-acc-title">${dynEsc(title)}</span>
          <span class="dyn-acc-right">
            <span class="dyn-acc-count">${count}</span>
            <span class="dyn-chev">${DYN_ICONS.chevron}</span>
          </span>
        </button>
        ${open ? `<div class="dyn-acc-body">${contentHtml}</div>` : ''}
      </section>
    `;
  }

  private renderContinueCardHtml(it: DynamicHomeContinueItem): string {
    const pct = it.progress > 0 ? Math.max(4, Math.min(100, Math.round(it.progress * 100))) : 0;
    return `
      <div class="dyn-poster-card"
        data-row-type="continue"
        data-item-key="${dynEsc(it.id)}"
        data-item-title="${dynEsc(it.title)}"
        data-item-uri="${dynEsc(it.uri)}"
        data-item-kind="${dynEsc(it.kind)}"
        data-item-imdb=""
        data-item-watched="0"
        data-item-wl="0">
        <div class="dyn-poster-frame">
          ${it.poster ? `<img src="${dynEsc(it.poster)}" alt="${dynEsc(it.title)}" loading="lazy" />` : `<div class="dyn-poster-fallback">${dynEsc(it.title)}</div>`}
          ${it.episodeLine ? `<div class="dyn-poster-ep">${dynEsc(it.episodeLine)}</div>` : ''}
          ${pct > 0 ? `<div class="dyn-poster-prog"><span style="width:${pct}%"></span></div>` : ''}
        </div>
        <div class="dyn-poster-title">${dynEsc(it.title)}</div>
      </div>
    `;
  }

  private renderPickCardHtml(p: DynamicHomePickItem, rowType: string): string {
    return `
      <div class="dyn-poster-card${p.watched ? ' is-watched' : ''}"
        data-row-type="${dynEsc(rowType)}"
        data-item-key="${dynEsc(p.key)}"
        data-item-title="${dynEsc(p.title)}"
        data-item-uri="${dynEsc(p.stremioLink)}"
        data-item-kind="${dynEsc(p.kind)}"
        data-item-imdb="${dynEsc(p.imdbId)}"
        data-item-watched="${p.watched ? '1' : '0'}"
        data-item-wl="${p.onWatchlist || rowType === 'watchlist' ? '1' : '0'}">
        <div class="dyn-poster-frame">
          ${p.poster ? `<img src="${dynEsc(p.poster)}" alt="${dynEsc(p.title)}" loading="lazy" />` : `<div class="dyn-poster-fallback">${dynEsc(p.title)}</div>`}
          ${p.rating ? `<div class="dyn-poster-rating">${dynEsc(p.rating)}</div>` : ''}
        </div>
        <div class="dyn-poster-title">${dynEsc(p.title)}</div>
      </div>
    `;
  }

  private bindHomeLongPressEvents(): void {
    const cards = document.querySelectorAll('#dynStage .dyn-poster-card');
    cards.forEach((el) => {
      const card = el as HTMLElement;
      const startHold = () => {
        this.longPressTriggered = false;
        if (this.longPressTimer) clearTimeout(this.longPressTimer);
        this.longPressTimer = setTimeout(() => {
          this.longPressTriggered = true;
          this.openHomeItemActionSheet(card);
        }, 480);
      };
      const cancelHold = () => {
        if (this.longPressTimer) {
          clearTimeout(this.longPressTimer);
          this.longPressTimer = null;
        }
      };
      card.addEventListener('pointerdown', startHold);
      card.addEventListener('pointerup', cancelHold);
      card.addEventListener('pointercancel', cancelHold);
      card.addEventListener('pointermove', cancelHold);
      card.addEventListener('contextmenu', (ev) => {
        ev.preventDefault();
        this.openHomeItemActionSheet(card);
      });
      card.addEventListener('click', () => {
        if (this.longPressTriggered) {
          this.longPressTriggered = false;
          return;
        }
        const rowType = card.dataset.rowType || '';
        const key = card.dataset.itemKey || '';
        const title = card.dataset.itemTitle || '';
        const uri = card.dataset.itemUri || '';
        const kind = card.dataset.itemKind || this.homeSubTab;
        const imdbId = card.dataset.itemImdb || '';
        void this.bridge.getService().openHomeItem({ rowType, key, uri, title, kind, imdbId });
        this.bridge.showToast(`Opening ${title} in Stremio`);
      });
    });
  }

  private openHomeItemActionSheet(card: HTMLElement): void {
    const target = {
      rowType: card.dataset.rowType || '',
      key: card.dataset.itemKey || '',
      title: card.dataset.itemTitle || 'Item',
      watched: card.dataset.itemWatched === '1',
      onWatchlist: card.dataset.itemWl === '1',
    };
    this.activeHomeActionTarget = target;
    const titleEl = document.getElementById('homeItemActionTitle');
    const bodyEl = document.getElementById('homeItemActionList');
    const sheet = document.getElementById('sheet-home-item-actions');
    if (!titleEl || !bodyEl || !sheet) return;
    titleEl.textContent = target.title;

    const canMutate = this.bridge.getRole() !== 'GUEST';
    const buttons: string[] = [];
    if (target.rowType === 'continue') {
      if (canMutate) {
        buttons.push(`<button type="button" class="btn btn-danger" onclick="dynRunHomeItemAction('hide', 0)">Hide from Continue Watching</button>`);
      }
    } else if (canMutate) {
      if (target.rowType === 'watchlist') {
        buttons.push(`
          <div class="input-row">
            <button type="button" class="btn" style="flex:1;" onclick="dynRunHomeItemAction('reorder', -1)">Move Left</button>
            <button type="button" class="btn" style="flex:1;" onclick="dynRunHomeItemAction('reorder', 1)">Move Right</button>
          </div>
        `);
        buttons.push(`<button type="button" class="btn" onclick="dynRunHomeItemAction('sort_similarity', 0)">Sort Watch List by Similarity</button>`);
      }
      buttons.push(`<button type="button" class="btn" onclick="dynRunHomeItemAction('toggle_watched', 0)">${target.watched ? 'Mark as Unwatched' : 'Mark as Watched'}</button>`);
      buttons.push(`
        <div class="input-row">
          <button type="button" class="btn pill-focus" style="flex:1;" onclick="dynRunHomeItemAction('vote_up', 0)">Thumbs Up</button>
          <button type="button" class="btn" style="flex:1;" onclick="dynRunHomeItemAction('vote_down', 0)">Thumbs Down</button>
        </div>
      `);
      buttons.push(
        target.onWatchlist
          ? `<button type="button" class="btn btn-danger" onclick="dynRunHomeItemAction('watchlist_remove', 0)">Remove from Watch List</button>`
          : `<button type="button" class="btn btn-blue" onclick="dynRunHomeItemAction('watchlist_add', 0)">Add to Watch List</button>`
      );
    } else {
      buttons.push('<div class="tv-row-sub">Guest remotes can browse &amp; launch items. Editing Watch List requires Household or Admin access.</div>');
    }

    bodyEl.innerHTML = buttons.join('');
    sheet.classList.add('visible');
  }

  public async runHomeItemAction(action: string, delta: number): Promise<void> {
    const t = this.activeHomeActionTarget;
    document.getElementById('sheet-home-item-actions')?.classList.remove('visible');
    if (!t) return;
    await this.bridge.getService().performHomeItemAction({
      rowType: t.rowType,
      subTab: this.homeSubTab,
      key: t.key,
      action,
      delta,
    });
    this.bridge.showToast('Updated on TV');
    setTimeout(() => void this.loadHomeCatalog(true), 350);
  }

  // ============================================================================
  // VIEW 3 & 4: MEDIA PLAYING (VIDEO + SUBTITLES + SCREENSHOT + COMFORT) & MUSIC
  // ============================================================================

  private renderMediaVideoViewHtml(): string {
    const pb = this.latestLive?.playback;
    const au = this.latestLive?.audio;
    const sl = this.latestLive?.sleepTimer;
    const isPlaying = pb?.state === 'playing' || pb?.state === 'buffering';
    const stremio = isStremioPlayback(pb, this.latestLive?.tvContext?.foregroundPackage);
    const endsAt = formatEndsAtClock(pb?.positionMs || 0, pb?.durationMs || 0);
    const muted = Boolean(au?.muted);
    const volPct = typeof au?.volumePercent === 'number' ? au.volumePercent : 0;
    const smarthomeEnabled = this.bridge.getStatus()?.enabledTabs?.smarthome !== false;

    const progressHtml =
      pb && pb.durationMs > 0
        ? `
          <div class="dyn-progress-wrap">
            <input type="range" class="dyn-seek-slider" min="0" max="${Math.floor(pb.durationMs)}"
              value="${Math.floor(pb.positionMs)}"
              onchange="dynSeekToMs(Number(this.value))" aria-label="Playback position" />
            <div class="dyn-time-row">
              <span>${formatMediaClock(pb.positionMs)}</span>
              ${endsAt ? `<span class="dyn-ends-at">${dynEsc(endsAt)}</span>` : ''}
              <span>-${formatMediaClock(Math.max(0, pb.durationMs - pb.positionMs))}</span>
            </div>
          </div>
        `
        : '';

    const subtitleCardHtml = stremio
      ? `
        <div class="dyn-card lg-sm">
          <div class="dyn-card-head">
            <span class="dyn-card-label">Stremio Subtitles</span>
            <span class="dyn-card-meta">${dynEsc(this.subtitleState?.delayLabel || 'Delay sync')}</span>
          </div>
          <div class="dyn-sub-row">
            <button type="button" class="btn" style="flex:1;" onclick="dynOpenSubtitlesSheet()">${DYN_ICONS.captions}<span>Subtitles</span></button>
            <button type="button" class="btn" onclick="dynSubtitleDelay(-1)" aria-label="Subtitle delay earlier">-0.25s</button>
            <button type="button" class="btn" onclick="dynSubtitleDelay(1)" aria-label="Subtitle delay later">+0.25s</button>
          </div>
        </div>
      `
      : `
        <div class="input-row">
          <button type="button" class="btn" style="flex:1;" onclick="dynMediaCmd('captions')">${DYN_ICONS.captions}<span>Subtitles / Captions</span></button>
          <button type="button" class="btn" style="flex:1;" onclick="dynCaptureScreenshot()" ${this.screenshotBusy ? 'disabled' : ''}>${DYN_ICONS.camera}<span>${this.screenshotBusy ? 'Capturing...' : 'Screenshot'}</span></button>
        </div>
      `;

    const sleepBadge = sl && sl.minutesLeft > 0 ? `Sleep ${sl.minutesLeft}m (${sl.sleepAtLabel})` : 'Sleep Timer';
    const remMs = pb && pb.durationMs > pb.positionMs ? pb.durationMs - pb.positionMs : 0;

    return `
      <div class="dyn-stack">
        <div class="dyn-card lg">
          <div class="dyn-now-app">${dynEsc(pb?.appLabel || this.latestLive?.tvContext?.appLabel || 'Playing')}</div>
          <div class="dyn-now-title">${dynEsc(pb?.title || 'Media Playing on TV')}</div>
          ${pb?.subtitle ? `<div class="dyn-now-sub">${dynEsc(pb.subtitle)}</div>` : ''}
          ${progressHtml}
          <div class="dyn-transport-row">
            <button type="button" class="dyn-transport-orb lg-sm" onclick="dynMediaCmd('rewind')" aria-label="Rewind 10 seconds">${DYN_ICONS.rewind}</button>
            <button type="button" class="dyn-transport-primary" onclick="dynMediaCmd('toggle')" aria-label="${isPlaying ? 'Pause' : 'Play'}">${isPlaying ? DYN_ICONS.pause : DYN_ICONS.play}</button>
            <button type="button" class="dyn-transport-orb lg-sm" onclick="dynMediaCmd('fast_forward')" aria-label="Fast forward 10 seconds">${DYN_ICONS.forward}</button>
          </div>
        </div>

        <div class="dyn-card lg-sm">
          <div class="dyn-card-head">
            <span class="dyn-card-label">Volume</span>
            <span class="dyn-card-meta">${muted ? 'Muted' : `${volPct}%`}</span>
          </div>
          <div class="dyn-vol-bar">
            <button type="button" class="btn input-icon-btn" onclick="sendKey('vol_down')" aria-label="Volume down">${DYN_ICONS.volDown}</button>
            <button type="button" class="btn${muted ? ' pill-focus' : ''}" style="flex:1;" onclick="sendKey('mute')">${muted ? DYN_ICONS.unmute : DYN_ICONS.mute}<span>${muted ? 'Unmute' : 'Mute'}</span></button>
            <button type="button" class="btn input-icon-btn" onclick="sendKey('vol_up')" aria-label="Volume up">${DYN_ICONS.volUp}</button>
          </div>
        </div>

        ${subtitleCardHtml}

        ${
          stremio
            ? `<button type="button" class="btn lg-sm" style="width:100%;" onclick="dynCaptureScreenshot()" ${this.screenshotBusy ? 'disabled' : ''}>${DYN_ICONS.camera}<span>${this.screenshotBusy ? 'Capturing TV Screen...' : 'Take TV Screenshot & Save to Phone'}</span></button>`
            : ''
        }

        <div class="dyn-card lg-sm">
          <div class="dyn-card-head">
            <span class="dyn-card-label">Living-Room Comfort</span>
            <span class="dyn-card-meta">${dynEsc(sleepBadge)}</span>
          </div>
          <div class="dyn-chips-wrap">
            ${smarthomeEnabled ? `<button type="button" class="btn btn-chip" onclick="runSmartRoutine('movie_time')">${DYN_ICONS.sparkles}<span>Movie Time</span></button>` : ''}
            ${smarthomeEnabled ? `<button type="button" class="btn btn-chip" onclick="dynToggleRoomLights()">Lights</button>` : ''}
            <button type="button" class="btn btn-chip" onclick="dynSetSleepTimer('set', 30)">${DYN_ICONS.moon}<span>30m</span></button>
            <button type="button" class="btn btn-chip" onclick="dynSetSleepTimer('add', 5)">+5m</button>
            ${remMs > 60_000 ? `<button type="button" class="btn btn-chip" onclick="dynSetSleepTimer('end_of_show', ${Math.floor(remMs)})">End of Show</button>` : ''}
            ${sl && sl.minutesLeft > 0 ? `<button type="button" class="btn btn-chip btn-danger" onclick="dynSetSleepTimer('off', 0)">Timer Off</button>` : ''}
          </div>
        </div>
      </div>
    `;
  }

  private renderMediaMusicViewHtml(): string {
    const pb = this.latestLive?.playback;
    const au = this.latestLive?.audio;
    const isPlaying = pb?.state === 'playing' || pb?.state === 'buffering';
    const muted = Boolean(au?.muted);
    const volPct = typeof au?.volumePercent === 'number' ? au.volumePercent : 0;

    return `
      <div class="dyn-stack">
        <div class="dyn-card lg">
          <div class="dyn-now-app">${dynEsc(pb?.appLabel || 'Music')}</div>
          <div class="dyn-now-title">${dynEsc(pb?.title || 'Music Playing')}</div>
          ${pb?.subtitle ? `<div class="dyn-now-sub">${dynEsc(pb.subtitle)}</div>` : ''}
          <div class="dyn-transport-row">
            <button type="button" class="dyn-transport-orb lg-sm" onclick="dynMediaCmd('prev')" aria-label="Previous track">${DYN_ICONS.prev}</button>
            <button type="button" class="dyn-transport-primary" onclick="dynMediaCmd('toggle')" aria-label="${isPlaying ? 'Pause' : 'Play'}">${isPlaying ? DYN_ICONS.pause : DYN_ICONS.play}</button>
            <button type="button" class="dyn-transport-orb lg-sm" onclick="dynMediaCmd('next')" aria-label="Next track">${DYN_ICONS.next}</button>
          </div>
        </div>

        <div class="dyn-card lg-sm">
          <div class="dyn-card-head">
            <span class="dyn-card-label">Volume</span>
            <span class="dyn-card-meta">${muted ? 'Muted' : `${volPct}%`}</span>
          </div>
          <div class="dyn-vol-bar">
            <button type="button" class="btn input-icon-btn" onclick="sendKey('vol_down')" aria-label="Volume down">${DYN_ICONS.volDown}</button>
            <button type="button" class="btn${muted ? ' pill-focus' : ''}" style="flex:1;" onclick="sendKey('mute')">${muted ? DYN_ICONS.unmute : DYN_ICONS.mute}<span>${muted ? 'Unmute' : 'Mute'}</span></button>
            <button type="button" class="btn input-icon-btn" onclick="sendKey('vol_up')" aria-label="Volume up">${DYN_ICONS.volUp}</button>
          </div>
        </div>

        <div class="input-row">
          <button type="button" class="btn" style="flex:1;" onclick="dynMediaCmd('dim_screensaver')">${DYN_ICONS.moon}<span>Dim to Screensaver</span></button>
          <button type="button" class="btn" style="flex:1;" onclick="toggleTvPower()">${DYN_ICONS.power}<span>Screen Off</span></button>
        </div>
      </div>
    `;
  }

  public async sendMediaCommand(action: string, extra: Record<string, unknown> = {}): Promise<void> {
    await this.bridge.getService().sendMediaAction(action, extra);
  }

  public async subtitleDelay(dir: -1 | 1): Promise<void> {
    const cmd = dir < 0 ? 'sub_delay_minus' : 'sub_delay_plus';
    await this.bridge.getService().sendMediaAction(cmd, { tryHotkey: false });
    this.bridge.showToast(dir < 0 ? 'Subtitle delay -0.25s' : 'Subtitle delay +0.25s');
    if (this.subtitlePollTimer) clearTimeout(this.subtitlePollTimer);
    this.subtitlePollTimer = setTimeout(() => void this.refreshSubtitleSnapshot(), 450);
  }

  public async openSubtitlesSheet(): Promise<void> {
    const sheet = document.getElementById('sheet-subtitles');
    const body = document.getElementById('subtitlesTracksList');
    if (sheet) sheet.classList.add('visible');
    if (body) body.innerHTML = '<div class="tv-row-sub">Reading Stremio subtitle tracks from TV...</div>';
    await this.bridge.getService().sendMediaAction('sub_list_tracks');
    setTimeout(() => void this.refreshSubtitleSnapshot(true), 520);
  }

  public async refreshSubtitleSnapshot(updateSheet: boolean = false): Promise<void> {
    try {
      const snap = await this.bridge.getService().getSubtitleState();
      this.subtitleState = snap;
      if (updateSheet) {
        const body = document.getElementById('subtitlesTracksList');
        const delayEl = document.getElementById('subtitlesDelayReadout');
        if (delayEl) delayEl.textContent = snap.delayLabel || '0.00s';
        if (body) {
          if (snap.tracks.length === 0) {
            body.innerHTML = `<div class="tv-row-sub">${dynEsc(snap.message || 'Subtitles menu opened on TV. Use D-pad if tracks are still loading.')}</div>`;
          } else {
            body.innerHTML = snap.tracks
              .map(
                (tr) =>
                  `<button type="button" class="btn${tr.selected ? ' pill-focus' : ''}" style="justify-content:flex-start;" onclick="dynSelectSubtitleTrack(${tr.index}, '${dynEsc(tr.label)}')">${dynEsc(tr.label)}</button>`
              )
              .join('');
          }
        }
      }
      this.lastBodySig = '';
      if (this.bridge.isDynamicTabActive() && this.currentContext?.kind === 'media_video') {
        this.render();
      }
    } catch {
      // Ignore transient errors
    }
  }

  public async selectSubtitleTrack(index: number, label: string): Promise<void> {
    await this.bridge.getService().sendMediaAction('sub_select_track', { trackIndex: index, trackLabel: label });
    document.getElementById('sheet-subtitles')?.classList.remove('visible');
    this.bridge.showToast(`Subtitle: ${label}`);
  }

  public async setSleepTimer(action: 'set' | 'add' | 'end_of_show' | 'off', value: number): Promise<void> {
    const extra =
      action === 'set'
        ? { minutes: value }
        : action === 'add'
          ? { deltaMinutes: value }
          : action === 'end_of_show'
            ? { remainingMs: value }
            : {};
    const res = await this.bridge.getService().setSleepTimer(action, extra);
    if (res.ok) {
      this.bridge.showToast(
        res.minutesLeft > 0 ? `Sleep timer: ${res.minutesLeft} min (${res.sleepAtLabel})` : 'Sleep timer off'
      );
    }
  }

  public toggleRoomLights(): void {
    const devs = this.bridge.getSmartHomeDevices();
    const light = devs.find((d) => (d.protocol || '').toUpperCase() === 'WIZ_LIGHT');
    if (light) {
      this.bridge.toggleSmartDevice(light.id);
    } else {
      this.bridge.showToast('No WiZ lights connected');
    }
  }

  public async captureScreenshot(): Promise<void> {
    if (this.screenshotBusy) return;
    this.screenshotBusy = true;
    this.lastBodySig = '';
    this.render();
    try {
      const shot: DynamicScreenshotResult = await this.bridge.getService().captureTvScreenshot();
      if (!shot.ok || !shot.blob) {
        this.bridge.showToast(shot.error || 'Could not capture TV screenshot');
        return;
      }
      this.lastScreenshotBlob = shot.blob;
      if (this.lastScreenshotUrl) URL.revokeObjectURL(this.lastScreenshotUrl);
      this.lastScreenshotUrl = URL.createObjectURL(shot.blob);
      const filename = `SoarTV_${new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19)}.png`;

      let savedNote = 'Tap Save / Share to keep on your phone';
      this.lastScreenshotNativeUri = '';
      if (this.bridge.saveScreenshotNative) {
        const b64 = await this.blobToBase64(shot.blob);
        const saved = this.bridge.saveScreenshotNative(b64, filename);
        if (saved?.ok) {
          this.lastScreenshotNativeUri = saved.uri || '';
          savedNote = `Saved to Photos (${saved.displayName || filename})`;
          this.bridge.showToast('Screenshot saved to Photos');
        }
      }

      const img = document.getElementById('screenshotPreviewImg') as HTMLImageElement | null;
      const noteEl = document.getElementById('screenshotStatusNote');
      const drmEl = document.getElementById('screenshotDrmNotice');
      const dlEl = document.getElementById('screenshotDownloadLink') as HTMLAnchorElement | null;
      if (img) img.src = this.lastScreenshotUrl;
      if (noteEl) noteEl.textContent = savedNote;
      if (drmEl) drmEl.style.display = shot.drmWarning ? 'block' : 'none';
      if (dlEl) {
        dlEl.href = this.lastScreenshotUrl;
        dlEl.download = filename;
      }
      document.getElementById('sheet-screenshot')?.classList.add('visible');
    } catch {
      this.bridge.showToast('Screenshot capture failed');
    } finally {
      this.screenshotBusy = false;
      this.lastBodySig = '';
      this.render();
    }
  }

  public async shareLastScreenshot(): Promise<void> {
    if (this.lastScreenshotNativeUri && this.bridge.shareScreenshotNative) {
      this.bridge.shareScreenshotNative(this.lastScreenshotNativeUri);
      return;
    }
    if (this.lastScreenshotBlob && typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
      try {
        const file = new File([this.lastScreenshotBlob], 'SoarTV-screenshot.png', { type: 'image/png' });
        await navigator.share({ files: [file], title: 'SoarTV Screenshot' });
        return;
      } catch {
        // Fall through to download link
      }
    }
    document.getElementById('screenshotDownloadLink')?.click();
  }

  private blobToBase64(blob: Blob): Promise<string> {
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onloadend = () => {
        const res = String(reader.result || '');
        const comma = res.indexOf(',');
        resolve(comma >= 0 ? res.slice(comma + 1) : res);
      };
      reader.onerror = reject;
      reader.readAsDataURL(blob);
    });
  }

  // ============================================================================
  // VIEW 5: GAMING LIBRARY (CONTROLLERS + CONDITIONAL WAKE/UNLOCK + GAMES)
  // ============================================================================

  private renderGamingLibraryViewHtml(): string {
    const g = this.bridge.getGamingStatus();
    const pcMode = classifyGamingPcActionMode(g?.awake, g?.locked);
    const knownCtrls = g?.allKnownControllers || g?.controllers || [];
    const continuePlaying = g?.continuePlaying || [];
    const games = (g?.games || []).filter((x) => !x.hidden && x.category !== 'system');
    const isAdmin = this.bridge.getRole() === 'ADMIN';

    let pcBannerHtml = '';
    if (pcMode === 'wake_and_unlock') {
      pcBannerHtml = `
        <div class="dyn-card lg-sm">
          <div class="dyn-card-head">
            <span class="dyn-card-label">Gaming PC Standby</span>
            <span class="dyn-card-meta">Action needed</span>
          </div>
          <div class="input-row">
            <button type="button" class="btn btn-blue" style="flex:1;" onclick="wakeGamingLaptop()">${DYN_ICONS.bolt}<span>Wake PC</span></button>
            ${isAdmin ? `<button type="button" class="btn pill-focus" style="flex:1;" onclick="dynUnlockPc()">${DYN_ICONS.lock}<span>Unlock PC</span></button>` : ''}
          </div>
        </div>
      `;
    } else if (pcMode === 'wake_only') {
      pcBannerHtml = `
        <button type="button" class="btn btn-blue" style="width:100%;" onclick="wakeGamingLaptop()">${DYN_ICONS.bolt}<span>Wake Gaming PC</span></button>
      `;
    } else if (pcMode === 'unlock_only' && isAdmin) {
      pcBannerHtml = `
        <button type="button" class="btn pill-focus" style="width:100%;" onclick="dynUnlockPc()">${DYN_ICONS.lock}<span>Unlock Gaming PC</span></button>
      `;
    }

    const ctrlPills = knownCtrls.length
      ? knownCtrls
          .map((c) => {
            const swatch = dynEsc(c.color || '#64748B');
            const sub = c.connected
              ? c.batteryPercent >= 0
                ? `${c.batteryPercent}%${c.charging ? ' · Charging' : ''}`
                : c.charging
                  ? 'Charging'
                  : 'Connected'
              : 'Paired';
            return `
              <button type="button" class="dyn-ctrl-chip${c.connected ? ' connected' : ''}" onclick="dynOpenControllerEdit('${dynEsc(c.descriptor)}')">
                <span class="dyn-ctrl-dot" style="background:${swatch};"></span>
                <span class="dyn-ctrl-name">${dynEsc(c.name)}</span>
                <span class="dyn-ctrl-sub">${dynEsc(sub)}</span>
              </button>
            `;
          })
          .join('')
      : '<div class="dyn-row-empty">No controllers paired yet. Tap + Add to scan Bluetooth.</div>';

    const cpHtml = continuePlaying.length
      ? `
        <div class="dyn-group-label"><span>Last Played</span></div>
        <div class="dyn-games-horiz">
          ${continuePlaying
            .map(
              (gm) => `
              <button type="button" class="dyn-game-card lg-sm" onclick="launchGamingItem('${dynEsc(gm.id)}','${dynEsc(gm.title)}')">
                ${gm.imageUrl ? `<img src="${dynEsc(gm.imageUrl)}" alt="" loading="lazy" />` : ''}
                <span class="dyn-game-title">${dynEsc(gm.title)}</span>
              </button>
            `
            )
            .join('')}
        </div>
      `
      : '';

    const allGamesHtml = games.length
      ? `<div class="grid-2">${games
          .map(
            (gm) => `
            <button type="button" class="dyn-game-card lg-sm" onclick="launchGamingItem('${dynEsc(gm.id)}','${dynEsc(gm.title)}')">
              ${gm.imageUrl ? `<img src="${dynEsc(gm.imageUrl)}" alt="" loading="lazy" />` : ''}
              <span class="dyn-game-title">${dynEsc(gm.title)}</span>
            </button>
          `
          )
          .join('')}</div>`
      : '<div class="dyn-empty-card lg-sm">No PC games synced yet.</div>';

    return `
      <div class="dyn-stack">
        ${pcBannerHtml}
        <div class="dyn-card lg-sm">
          <div class="dyn-card-head">
            <span class="dyn-card-label">Controllers</span>
            <button type="button" class="btn btn-chip pill-focus" onclick="dynOpenControllerScanner()">${DYN_ICONS.plus}<span>Add</span></button>
          </div>
          <div class="dyn-chips-wrap">${ctrlPills}</div>
        </div>
        ${cpHtml}
        <div class="dyn-group-label">
          <span>All Games (${games.length})</span>
          <button type="button" class="dyn-text-link" onclick="dynToggleGamePause()">Pause / Resume (Esc)</button>
        </div>
        ${allGamesHtml}
      </div>
    `;
  }

  public async openControllerScanner(): Promise<void> {
    this.editingController = null;
    document.getElementById('sheet-controllers')?.classList.add('visible');
    this.renderControllerSheetMode('scan');
    try {
      this.controllerScanState = await this.bridge.getService().controllerScanAction('controllers_scan_start');
      this.renderControllerSheetMode('scan');
      if (this.controllerScanTimer) clearInterval(this.controllerScanTimer);
      this.controllerScanTimer = setInterval(async () => {
        if (!document.getElementById('sheet-controllers')?.classList.contains('visible')) {
          this.stopControllerScanPolling();
          return;
        }
        try {
          this.controllerScanState = await this.bridge.getService().controllerScanAction('controllers_scan_status');
          this.renderControllerSheetMode('scan');
          if (this.controllerScanState.lastPaired) {
            this.bridge.showToast(`Paired ${this.controllerScanState.lastPaired}`);
            void this.bridge.refreshGamingStatus(false);
          }
        } catch {
          // Ignore poll hiccup
        }
      }, 1400);
    } catch {
      this.bridge.showToast('Could not start Bluetooth controller scan');
    }
  }

  public stopControllerScanPolling(): void {
    if (this.controllerScanTimer) {
      clearInterval(this.controllerScanTimer);
      this.controllerScanTimer = null;
    }
    void this.bridge.getService().controllerScanAction('controllers_scan_stop').catch(() => {});
  }

  public async pairDiscoveredController(address: string): Promise<void> {
    this.bridge.showToast('Pairing controller (auto-confirming on TV)...');
    try {
      this.controllerScanState = await this.bridge.getService().controllerScanAction('controller_pair', { address });
      this.renderControllerSheetMode('scan');
    } catch {
      this.bridge.showToast('Controller pairing request failed');
    }
  }

  public openControllerEdit(descriptor: string): void {
    const g = this.bridge.getGamingStatus();
    const all = g?.allKnownControllers || g?.controllers || [];
    const found = all.find((c) => c.descriptor === descriptor);
    if (!found) return;
    this.stopControllerScanPolling();
    this.editingController = found;
    this.editingControllerColor = found.color || '#3B82F6';
    document.getElementById('sheet-controllers')?.classList.add('visible');
    this.renderControllerSheetMode('edit');
  }

  public pickControllerEditColor(hex: string): void {
    this.editingControllerColor = hex;
    document.querySelectorAll('#controllersSheetBody .dyn-swatch-btn').forEach((btn) => {
      const el = btn as HTMLElement;
      el.classList.toggle('active', (el.dataset.hex || '').toLowerCase() === hex.toLowerCase());
    });
  }

  public async saveControllerEdit(): Promise<void> {
    if (!this.editingController) return;
    const input = document.getElementById('dynCtrlNameInput') as HTMLInputElement | null;
    const name = (input?.value || '').trim();
    await this.bridge.getService().manageController('controller_edit', {
      descriptor: this.editingController.descriptor,
      customName: name,
      color: this.editingControllerColor,
    });
    document.getElementById('sheet-controllers')?.classList.remove('visible');
    this.bridge.showToast('Controller updated');
    await this.bridge.refreshGamingStatus(false);
    this.lastBodySig = '';
    this.render();
  }

  public async resetControllerTag(): Promise<void> {
    if (!this.editingController) return;
    await this.bridge.getService().manageController('controller_reset', {
      descriptor: this.editingController.descriptor,
    });
    document.getElementById('sheet-controllers')?.classList.remove('visible');
    this.bridge.showToast('Controller reset');
    await this.bridge.refreshGamingStatus(false);
    this.lastBodySig = '';
    this.render();
  }

  public async unpairController(): Promise<void> {
    if (!this.editingController) return;
    const desc = this.editingController.descriptor;
    const mac = desc.startsWith('bt:') ? desc.slice(3) : desc;
    await this.bridge.getService().manageController('controller_unpair', {
      descriptor: desc,
      address: mac,
    });
    document.getElementById('sheet-controllers')?.classList.remove('visible');
    this.bridge.showToast('Controller removed');
    await this.bridge.refreshGamingStatus(false);
    this.lastBodySig = '';
    this.render();
  }

  private renderControllerSheetMode(mode: 'scan' | 'edit'): void {
    const titleEl = document.getElementById('controllersSheetTitle');
    const bodyEl = document.getElementById('controllersSheetBody');
    if (!titleEl || !bodyEl) return;

    if (mode === 'scan') {
      titleEl.textContent = 'Pair Bluetooth Controller';
      const st = this.controllerScanState;
      const list = st?.discovered || [];
      bodyEl.innerHTML = `
        <div class="tv-row-sub">${dynEsc(st?.statusMessage || 'Put your controller in pairing mode...')}</div>
        ${st?.lastError ? `<div class="tv-row-sub" style="color:var(--danger);">${dynEsc(st.lastError)}</div>` : ''}
        <div class="dyn-stack">
          ${
            list.length > 0
              ? list
                  .map(
                    (d) => `
                  <button type="button" class="dyn-action-row lg-sm" onclick="dynPairController('${dynEsc(d.address)}')">
                    <span class="dyn-action-icon">${DYN_ICONS.gamepad}</span>
                    <span class="dyn-action-copy">
                      <span class="dyn-action-title">${dynEsc(d.name || d.address)}</span>
                      <span class="dyn-action-sub">${d.bonded ? 'Already paired' : `Signal ${d.rssi} dBm`}</span>
                    </span>
                    <span class="dyn-action-pill">${d.bonded ? 'Connect' : 'Pair'}</span>
                  </button>
                `
                  )
                  .join('')
              : '<div class="dyn-empty-card lg-sm">Scanning nearby Bluetooth controllers...</div>'
          }
        </div>
      `;
      return;
    }

    const ctrl = this.editingController;
    if (!ctrl) return;
    titleEl.textContent = `Edit ${ctrl.name}`;
    const palette = this.controllerScanState?.palette || [
      { name: 'Red', hex: '#EF4444' },
      { name: 'Orange', hex: '#F97316' },
      { name: 'Gold', hex: '#EAB308' },
      { name: 'Green', hex: '#22C55E' },
      { name: 'Sky Blue', hex: '#38BDF8' },
      { name: 'Blue', hex: '#3B82F6' },
      { name: 'Indigo', hex: '#6366F1' },
      { name: 'Purple', hex: '#A855F7' },
      { name: 'Pink', hex: '#EC4899' },
      { name: 'White', hex: '#F8FAFC' },
      { name: 'Gray', hex: '#64748B' },
    ];
    const isBt = ctrl.descriptor.startsWith('bt:');
    bodyEl.innerHTML = `
      <input id="dynCtrlNameInput" class="text-input" type="text" maxlength="32" value="${dynEsc(ctrl.customName || ctrl.name)}" placeholder="Controller name..." />
      <div class="dyn-swatches-grid">
        ${palette
          .map(
            (c) =>
              `<button type="button" class="dyn-swatch-btn${c.hex.toLowerCase() === this.editingControllerColor.toLowerCase() ? ' active' : ''}" data-hex="${dynEsc(c.hex)}" style="background:${dynEsc(c.hex)};" title="${dynEsc(c.name)}" onclick="dynPickControllerColor('${dynEsc(c.hex)}')"></button>`
          )
          .join('')}
      </div>
      <button type="button" class="btn pill-focus" onclick="dynSaveControllerEdit()">Save Changes</button>
      <div class="input-row">
        <button type="button" class="btn" style="flex:1;" onclick="dynResetControllerTag()">Reset</button>
        ${isBt ? '<button type="button" class="btn btn-danger" style="flex:1;" onclick="dynUnpairController()">Unpair</button>' : ''}
      </div>
    `;
  }

  // ============================================================================
  // VIEW 6: ACTIVE PC GAME STREAM HUD
  // ============================================================================

  private renderGameStreamHudHtml(): string {
    const st = this.latestLive?.activeGameStream;
    const au = this.latestLive?.audio;
    const g = this.bridge.getGamingStatus();
    const muted = Boolean(au?.muted);
    const volPct = typeof au?.volumePercent === 'number' ? au.volumePercent : 0;

    return `
      <div class="dyn-stack">
        <div class="dyn-card lg">
          <div class="dyn-now-app">Live PC Stream</div>
          <div class="dyn-now-title">${dynEsc(st?.title || 'PC Game')}</div>
          ${typeof g?.batteryPercent === 'number' ? `<div class="dyn-now-sub">Laptop ${g.batteryPercent}%${g.batteryCharging ? ' · Charging' : ''}</div>` : ''}
          <div class="input-row" style="margin-top:12px;">
            <button type="button" class="btn pill-focus" style="flex:1; padding:13px;" onclick="dynStreamCmd('pause_toggle')">${DYN_ICONS.pause}<span>Pause / Resume (Esc)</span></button>
          </div>
        </div>

        <div class="dyn-card lg-sm">
          <div class="dyn-card-head">
            <span class="dyn-card-label">${DYN_ICONS.mouse}<span>PC Virtual Mouse</span></span>
            <span class="dyn-card-meta">Drag to move · Tap click</span>
          </div>
          <div id="dynStreamMousePad" class="dyn-mouse-pad">Touchpad Area</div>
          <div class="input-row" style="margin-top:8px;">
            <button type="button" class="btn" style="flex:1;" onclick="dynStreamCmd('mouse_click', { button: 'left' })">Left Click</button>
            <button type="button" class="btn" style="flex:1;" onclick="dynStreamCmd('mouse_click', { button: 'right' })">Right Click</button>
          </div>
        </div>

        <form class="input-row" onsubmit="event.preventDefault(); dynSendStreamText();">
          <input id="dynStreamKeyInput" class="text-input" type="text" placeholder="Type text into PC game..." />
          <button type="submit" class="btn pill-focus">Send</button>
        </form>

        <div class="dyn-vol-bar">
          <button type="button" class="btn input-icon-btn" onclick="sendKey('vol_down')">${DYN_ICONS.volDown}</button>
          <button type="button" class="btn${muted ? ' pill-focus' : ''}" style="flex:1;" onclick="sendKey('mute')">${muted ? DYN_ICONS.unmute : DYN_ICONS.mute}<span>${muted ? 'Unmute' : `Vol ${volPct}%`}</span></button>
          <button type="button" class="btn input-icon-btn" onclick="sendKey('vol_up')">${DYN_ICONS.volUp}</button>
        </div>

        <div class="input-row">
          <button type="button" class="btn" style="flex:1;" onclick="dynStreamCmd('toggle_stats')">Stats HUD</button>
          <button type="button" class="btn" style="flex:1;" onclick="dynCaptureScreenshot()">${DYN_ICONS.camera}<span>Screenshot</span></button>
          <button type="button" class="btn btn-danger" onclick="dynQuitGameStream()">Quit</button>
        </div>
      </div>
    `;
  }

  private bindVirtualMousePadEvents(): void {
    const pad = document.getElementById('dynStreamMousePad');
    if (!pad) return;
    pad.addEventListener('pointerdown', (e) => {
      pad.setPointerCapture(e.pointerId);
      this.mouseDragging = true;
      this.mouseMoved = false;
      this.mouseLastX = e.clientX;
      this.mouseLastY = e.clientY;
    });
    pad.addEventListener('pointermove', (e) => {
      if (!this.mouseDragging) return;
      const dx = Math.round((e.clientX - this.mouseLastX) * 2.2);
      const dy = Math.round((e.clientY - this.mouseLastY) * 2.2);
      this.mouseLastX = e.clientX;
      this.mouseLastY = e.clientY;
      if (Math.abs(dx) > 0 || Math.abs(dy) > 0) {
        this.mouseMoved = true;
        this.mousePendingDx += dx;
        this.mousePendingDy += dy;
        if (!this.mouseFlushTimer) {
          this.mouseFlushTimer = setTimeout(() => {
            const sendDx = this.mousePendingDx;
            const sendDy = this.mousePendingDy;
            this.mousePendingDx = 0;
            this.mousePendingDy = 0;
            this.mouseFlushTimer = null;
            if (sendDx !== 0 || sendDy !== 0) {
              void this.bridge.getService().sendStreamCommand('mouse_move', { dx: sendDx, dy: sendDy });
            }
          }, 28);
        }
      }
    });
    pad.addEventListener('pointerup', () => {
      const wasTap = this.mouseDragging && !this.mouseMoved;
      this.mouseDragging = false;
      if (wasTap) {
        void this.bridge.getService().sendStreamCommand('mouse_click', { button: 'left' });
      }
    });
  }

  public sendStreamText(): void {
    const input = document.getElementById('dynStreamKeyInput') as HTMLInputElement | null;
    const text = (input?.value || '').trim();
    if (!text) return;
    void this.bridge.getService().sendStreamCommand('text', { text, submit: true });
    if (input) input.value = '';
    this.bridge.showToast('Sent text to PC game');
  }

  public quitGameStream(): void {
    void this.bridge.getService().sendStreamCommand('quit_game');
    this.bridge.showToast('Closing PC game...');
  }

  // ============================================================================
  // VIEW 7: SETTINGS SEARCH (SETTINGS-ONLY SEARCH + JUMP + INLINE TOGGLES)
  // ============================================================================

  private renderSettingsViewHtml(): string {
    const leafActive = Boolean(this.latestLive?.tvContext?.settingsSearchActive);
    return `
      <div class="dyn-stack">
        <div id="dynSettingsLeafBanner" class="dyn-leaf-banner" style="display:${leafActive ? 'flex' : 'none'};">
          ${leafActive ? `Filtering TV list: ${dynEsc(this.latestLive?.tvContext?.settingsSearchTitle || 'Settings')}` : ''}
        </div>
        <form class="dyn-search-bar lg-sm" onsubmit="event.preventDefault();">
          <span class="dyn-search-icon">${DYN_ICONS.search}</span>
          <input id="dynSettingsSearchInput" class="dyn-search-input" type="search" inputmode="search"
            autocomplete="off" placeholder="Search deep in Settings (e.g. mac, hdr, bluetooth)..."
            value="${dynEsc(this.settingsQuery)}" />
          <button id="dynSettingsClearBtn" type="button" class="dyn-icon-pill" style="display:${this.settingsQuery ? 'inline-flex' : 'none'};" onclick="dynClearSettingsSearch()" aria-label="Clear">&times;</button>
        </form>
        <div id="dynSettingsResults" class="dyn-stack">${this.renderSettingsResultsInnerHtml()}</div>
      </div>
    `;
  }

  private renderSettingRowHtml(item: DynamicSettingSearchItem, showBreadcrumb: boolean): string {
    const isToggle = item.rowType === 'toggle';
    const subParts = showBreadcrumb
      ? [item.sectionTitle && item.breadcrumb === 'Settings' ? item.sectionTitle : item.breadcrumb, item.value].filter(Boolean)
      : [item.subtitle].filter(Boolean);
    const sub = subParts.join(' · ');
    const pillLabel = item.isExternal ? 'System' : 'Open';
    return `
      <div class="dyn-setting-row lg-sm">
        <button type="button" class="dyn-setting-main" onclick="dynSettingAction('jump','${dynEsc(item.encodedPath)}','${dynEsc(item.title)}')">
          <span class="dyn-setting-title-row">
            <span class="dyn-action-title">${dynEsc(item.title)}</span>
            ${!showBreadcrumb && item.value ? `<span class="dyn-setting-val">${dynEsc(item.value)}</span>` : ''}
          </span>
          ${sub ? `<span class="dyn-action-sub">${dynEsc(sub)}</span>` : ''}
        </button>
        ${
          isToggle
            ? `<button type="button" class="dyn-toggle-pill${item.checked ? ' on' : ''}" onclick="dynSettingAction('toggle','${dynEsc(item.encodedPath)}','${dynEsc(item.title)}')" aria-pressed="${item.checked ? 'true' : 'false'}">${item.checked ? 'On' : 'Off'}</button>`
            : `<button type="button" class="dyn-action-pill" onclick="dynSettingAction('jump','${dynEsc(item.encodedPath)}','${dynEsc(item.title)}')">${pillLabel}</button>`
        }
      </div>
    `;
  }

  private renderSettingsResultsInnerHtml(): string {
    if (this.bridge.getRole() === 'GUEST') {
      return '<div class="dyn-empty-card lg-sm">TV Settings search requires Household or Admin access.</div>';
    }
    const q = this.settingsQuery.trim();
    if (!q) {
      const grouped = groupSettingsIntoSections(this.settingsResults, this.settingsSections);
      if (grouped.length === 0) {
        return '<div class="dyn-empty-card lg-sm">Loading TV Settings sections...</div>';
      }
      return grouped
        .map(
          (sec) => `
            <div class="dyn-settings-section">
              <div class="dyn-settings-section-title">${dynEsc(sec.title)}</div>
              <div class="dyn-settings-list">
                ${sec.items.map((item) => this.renderSettingRowHtml(item, false)).join('')}
              </div>
            </div>
          `
        )
        .join('');
    }
    if (this.settingsResults.length === 0) {
      return `<div class="dyn-empty-card lg-sm">No matching settings found for "${dynEsc(q)}".</div>`;
    }
    return this.settingsResults.map((item) => this.renderSettingRowHtml(item, true)).join('');
  }

  private bindSettingsViewEvents(): void {
    const input = document.getElementById('dynSettingsSearchInput') as HTMLInputElement | null;
    if (!input) return;
    input.addEventListener('input', () => {
      this.settingsQuery = input.value;
      const clr = document.getElementById('dynSettingsClearBtn');
      if (clr) clr.style.display = this.settingsQuery ? 'inline-flex' : 'none';
      if (this.latestLive?.tvContext?.settingsSearchActive) {
        void this.bridge.getService().updateTvInputField(this.settingsQuery, false);
      }
      if (this.settingsDebounceTimer) clearTimeout(this.settingsDebounceTimer);
      this.settingsDebounceTimer = setTimeout(() => void this.fetchSettingsResults(this.settingsQuery), 130);
    });
  }

  public clearSettingsSearch(): void {
    this.settingsQuery = '';
    const input = document.getElementById('dynSettingsSearchInput') as HTMLInputElement | null;
    if (input) {
      input.value = '';
      input.focus();
    }
    const clr = document.getElementById('dynSettingsClearBtn');
    if (clr) clr.style.display = 'none';
    if (this.latestLive?.tvContext?.settingsSearchActive) {
      void this.bridge.getService().updateTvInputField('', false);
    }
    void this.fetchSettingsResults('');
  }

  private async fetchSettingsResults(q: string): Promise<void> {
    if (this.bridge.getRole() === 'GUEST') return;
    try {
      const res = await this.bridge.getService().searchSettings(q);
      if (this.settingsQuery === q) {
        this.settingsResults = res.results || [];
        this.settingsSections = Array.isArray(res.sections) ? res.sections : [];
        this.updateInteractiveSubView('soartv_settings');
      }
    } catch {
      // Keep previous list on error
    }
  }

  public async performSettingsAction(action: 'jump' | 'toggle', encodedPath: string, title: string): Promise<void> {
    await this.bridge.getService().performSettingsAction(action, encodedPath);
    this.bridge.showToast(action === 'toggle' ? `Toggled ${title}` : `Opened ${title}`);
    if (action === 'toggle') {
      setTimeout(() => void this.fetchSettingsResults(this.settingsQuery), 220);
    }
  }

  // ============================================================================
  // VIEW 8, 9, 10, 11: SMART-HOME, APPS, FOCUSED INPUT, TV MODAL, REELS, FALLBACK
  // ============================================================================

  private renderSmartHomeMirrorHtml(): string {
    const devices = this.bridge.getSmartHomeDevices();
    const tiles = devices.length
      ? devices
          .map(
            (d) => `
          <div class="sh-tile-wrap">
            <button type="button" class="sh-tile${d.isOn ? ' is-on' : ''}" onclick="dynToggleSmartDevice('${dynEsc(d.id)}')" oncontextmenu="event.preventDefault(); dynTuneSmartDevice('${dynEsc(d.id)}');">
              <span class="sh-tile-name">${dynEsc(d.name)}</span>
              <span class="sh-tile-status">${dynEsc(d.statusText || (d.isOn ? 'On' : 'Off'))}</span>
            </button>
            <button type="button" class="dyn-text-link" onclick="dynTuneSmartDevice('${dynEsc(d.id)}')">Tune</button>
          </div>
        `
          )
          .join('')
      : '<div class="dyn-empty-card lg-sm">No smart-home devices loaded yet.</div>';

    return `
      <div class="dyn-stack">
        <div class="dyn-group-label"><span>Living-Room Devices</span></div>
        <div class="sh-tiles-grid">${tiles}</div>
        <div class="dyn-group-label"><span>Quick Routines</span></div>
        <div class="dyn-chips-wrap">
          <button type="button" class="btn btn-chip" onclick="runSmartRoutine('movie_time')">Movie Time</button>
          <button type="button" class="btn btn-chip" onclick="runSmartRoutine('good_night')">Good Night</button>
          <button type="button" class="btn btn-chip" onclick="runSmartRoutine('all_lights_bright')">Lights 100%</button>
        </div>
      </div>
    `;
  }

  private async loadInstalledApps(force: boolean): Promise<void> {
    if (!force && this.installedApps.length > 0 && Date.now() - this.appsLoadedAt < 20_000) return;
    try {
      this.installedApps = await this.bridge.getService().getAllApps();
      this.appsLoadedAt = Date.now();
      this.updateInteractiveSubView('soartv_apps');
    } catch {
      // Keep cached list
    }
  }

  private renderAppsMirrorHtml(): string {
    return `
      <div class="dyn-stack">
        <form class="dyn-search-bar lg-sm" onsubmit="event.preventDefault();">
          <span class="dyn-search-icon">${DYN_ICONS.search}</span>
          <input id="dynAppsFilterInput" class="dyn-search-input" type="search"
            autocomplete="off" placeholder="Filter installed TV apps..."
            value="${dynEsc(this.appsFilter)}" />
        </form>
        <div id="dynAppsGrid" class="apps-grid">${this.renderAppsGridInnerHtml()}</div>
      </div>
    `;
  }

  private renderAppsGridInnerHtml(): string {
    const q = this.appsFilter.trim().toLowerCase();
    const filtered = this.installedApps.filter(
      (a) => !q || a.label.toLowerCase().includes(q) || a.pkg.toLowerCase().includes(q)
    );
    if (filtered.length === 0) {
      return '<div class="dyn-empty-card lg-sm" style="grid-column:1/-1;">Loading installed apps...</div>';
    }
    return filtered
      .map(
        (a) => `
        <div class="dyn-app-card lg-sm${a.hidden ? ' is-watched' : ''}">
          <button type="button" class="dyn-app-launch" onclick="launchApp('${dynEsc(a.pkg)}')">
            <span class="dyn-action-title">${dynEsc(a.label)}</span>
            <span class="dyn-action-sub">${a.favorite ? 'Pinned' : a.hidden ? 'Hidden' : 'Tap to open'}</span>
          </button>
          ${this.bridge.getRole() !== 'GUEST' ? `<button type="button" class="dyn-icon-pill" onclick="dynOpenAppManage('${dynEsc(a.pkg)}')" aria-label="Manage ${dynEsc(a.label)}">${DYN_ICONS.more}</button>` : ''}
        </div>
      `
      )
      .join('');
  }

  private bindAppsViewEvents(): void {
    const input = document.getElementById('dynAppsFilterInput') as HTMLInputElement | null;
    if (!input) return;
    input.addEventListener('input', () => {
      this.appsFilter = input.value;
      this.updateInteractiveSubView('soartv_apps');
    });
  }

  public openAppManageSheet(pkg: string): void {
    const app = this.installedApps.find((a) => a.pkg === pkg);
    if (!app) return;
    this.activeAppManageTarget = app;
    const titleEl = document.getElementById('homeItemActionTitle');
    const bodyEl = document.getElementById('homeItemActionList');
    const sheet = document.getElementById('sheet-home-item-actions');
    if (!titleEl || !bodyEl || !sheet) return;
    titleEl.textContent = app.label;
    bodyEl.innerHTML = `
      <button type="button" class="btn pill-focus" onclick="dynManageApp('launch')">Open App</button>
      <button type="button" class="btn" onclick="dynManageApp('${app.favorite ? 'unfavorite' : 'favorite'}')">${app.favorite ? 'Unpin from Side-Shelf' : 'Pin to Side-Shelf'}</button>
      <button type="button" class="btn" onclick="dynManageApp('${app.hidden ? 'unhide' : 'hide'}')">${app.hidden ? 'Unhide App' : 'Hide App'}</button>
      ${app.canUninstall ? '<button type="button" class="btn btn-danger" onclick="dynManageApp(\'uninstall\')">Uninstall App</button>' : ''}
    `;
    sheet.classList.add('visible');
  }

  public async runAppManage(action: string): Promise<void> {
    const app = this.activeAppManageTarget;
    document.getElementById('sheet-home-item-actions')?.classList.remove('visible');
    if (!app) return;
    await this.bridge.getService().manageApp(app.pkg, action);
    this.bridge.showToast(`Updated ${app.label}`);
    setTimeout(() => void this.loadInstalledApps(true), 350);
  }

  private renderFocusedInputInlineHtml(): string {
    const fi: TvFocusedInput | undefined = this.latestLive?.focusedInput;
    const isPwd = Boolean(fi?.isPassword);
    const kind = (fi?.inputKind || 'text').toLowerCase();
    const isEmail = kind === 'email' || kind === 'username';
    const isSearch = kind === 'search';
    return `
      <div class="dyn-card lg">
        <div class="dyn-now-app">${dynEsc(fi?.appLabel || 'TV Text Field')}</div>
        <div class="dyn-now-sub">${dynEsc(fi?.hint || (isPwd ? 'Enter password securely' : 'Live two-way keyboard sync'))}</div>
        <form class="remote-text-form" style="margin-top:10px;" onsubmit="event.preventDefault(); dynSubmitInlineInput(true);">
          <input id="dynInlineInput" class="text-input"
            type="${isPwd ? 'password' : isEmail ? 'email' : isSearch ? 'search' : 'text'}"
            autocomplete="${isPwd ? 'current-password' : isEmail ? 'email' : 'on'}"
            autocorrect="${isPwd || isEmail ? 'off' : 'on'}"
            autocapitalize="${isPwd || isEmail ? 'none' : 'sentences'}"
            placeholder="${dynEsc(fi?.hint || 'Type here...')}"
            value="${isPwd ? '' : dynEsc(fi?.text || '')}" />
          ${
            isEmail
              ? `<div class="email-domain-bar">
                  ${['@gmail.com', '@outlook.com', '@hotmail.com', '@icloud.com', '@yahoo.com']
                    .map((d) => `<button type="button" class="email-chip" onclick="dynAppendEmailDomain('${d}')">${d}</button>`)
                    .join('')}
                </div>`
              : ''
          }
          <div class="input-row">
            <button type="submit" class="btn pill-focus" style="flex:1;">${isSearch ? 'Search' : 'Done'}</button>
            <button type="button" class="btn" onclick="dynClearInlineInput()">Clear</button>
          </div>
        </form>
      </div>
    `;
  }

  private bindFocusedInputEvents(): void {
    const input = document.getElementById('dynInlineInput') as HTMLInputElement | null;
    if (!input) return;
    input.addEventListener('input', () => {
      if (!this.latestLive?.focusedInput?.isPassword) {
        void this.bridge.getService().updateTvInputField(input.value, false);
      }
    });
    setTimeout(() => input.focus(), 40);
  }

  public submitInlineInput(submit: boolean): void {
    const input = document.getElementById('dynInlineInput') as HTMLInputElement | null;
    if (!input) return;
    void this.bridge.getService().updateTvInputField(input.value, submit);
    if (this.latestLive?.focusedInput?.isPassword) input.value = '';
    this.bridge.showToast(submit ? 'Submitted to TV' : 'Updated TV field');
  }

  public clearInlineInput(): void {
    const input = document.getElementById('dynInlineInput') as HTMLInputElement | null;
    if (input) input.value = '';
    void this.bridge.getService().updateTvInputField('', false);
  }

  public appendEmailDomain(domain: string): void {
    const input = document.getElementById('dynInlineInput') as HTMLInputElement | null;
    if (!input) return;
    const raw = input.value.trim();
    const at = raw.lastIndexOf('@');
    input.value = at >= 0 ? `${raw.slice(0, at)}${domain}` : `${raw}${domain}`;
    void this.bridge.getService().updateTvInputField(input.value, false);
  }

  private renderTvModalInlineHtml(): string {
    const modal: TvActiveModal | undefined = this.latestLive?.activeModal;
    if (!modal?.active) return this.renderFallbackHtml();
    const actionsHtml = (modal.actions || [])
      .map(
        (act) =>
          `<button type="button" class="btn ${act.style === 'primary' ? 'pill-focus' : act.style === 'blue' ? 'btn-blue' : act.style === 'danger' ? 'btn-danger' : ''}" onclick="triggerTvModalAction('${dynEsc(act.id)}')">${dynEsc(act.label)}</button>`
      )
      .join('');
    return `
      <div class="dyn-card lg">
        <div class="dyn-now-app">Active TV Prompt</div>
        <div class="dyn-now-title">${dynEsc(modal.title || 'Action Required')}</div>
        ${modal.subtitle ? `<div class="dyn-now-sub">${dynEsc(modal.subtitle)}</div>` : ''}
        ${
          modal.code
            ? `<div class="tv-modal-code-row" style="margin-top:10px;">
                <div class="tv-modal-code">${dynEsc(modal.code)}</div>
                <button type="button" class="btn btn-chip" onclick="copyTvModalCode()">Copy Code</button>
              </div>`
            : ''
        }
        ${
          modal.url
            ? `<button type="button" class="btn pill-focus" style="width:100%; margin-top:10px;" onclick="openTvModalExternalLink()">${dynEsc(modal.primaryUrlLabel || 'Open Link on Phone')}</button>`
            : ''
        }
        <div class="dyn-stack" style="margin-top:10px;">${actionsHtml}</div>
      </div>
    `;
  }

  private renderReelsDynamicHtml(kind: DynamicContextKind): string {
    if (kind === 'reels_login') {
      return `
        <div class="dyn-card lg">
          <div class="dyn-now-app">Reels TV Account Sign-In</div>
          <div class="dyn-now-sub">Use the Reels tab's TV Sign-In Helper or type directly into the TV field.</div>
          <button type="button" class="btn pill-focus" style="width:100%; margin-top:10px;" onclick="switchTab('cast')">Open Reels Sign-In Helper</button>
        </div>
      `;
    }
    return `
      <div class="dyn-stack">
        <div class="dyn-card lg">
          <div class="dyn-now-app">Shared Reels Feed</div>
          <div class="dyn-transport-row">
            <button type="button" class="dyn-transport-orb lg-sm" onclick="triggerReelsAction('prev')" aria-label="Previous reel">${DYN_ICONS.prev}</button>
            <button type="button" class="dyn-transport-primary" onclick="triggerReelsAction('play_pause')" aria-label="Play or Pause">${DYN_ICONS.play}</button>
            <button type="button" class="dyn-transport-orb lg-sm" onclick="triggerReelsAction('next')" aria-label="Next reel">${DYN_ICONS.next}</button>
          </div>
        </div>
        <div class="input-row">
          <button type="button" class="btn" style="flex:1;" onclick="triggerReelsAction('watch_later')">Save Watch Later</button>
          <button type="button" class="btn pill-focus" style="flex:1;" onclick="triggerReelsAction('done_watching')">Done Watching</button>
        </div>
      </div>
    `;
  }

  private renderStandbyHtml(): string {
    return `
      <div class="dyn-card lg" style="text-align:center;">
        <div class="dyn-now-app">TV Is in Standby</div>
        <div class="dyn-now-title">Wake Your TV</div>
        <button type="button" class="btn pill-focus" style="width:100%; margin-top:14px; padding:14px;" onclick="toggleTvPower()">${DYN_ICONS.power}<span>Turn TV On</span></button>
      </div>
    `;
  }

  private renderFallbackHtml(): string {
    return `
      <div class="dyn-card lg-sm">
        <div class="dyn-now-app">${dynEsc(this.latestLive?.tvContext?.appLabel || 'SoarTV')}</div>
        <div class="dyn-now-sub">Switch screens on TV and this view updates automatically.</div>
        <div class="input-row" style="margin-top:12px;">
          <button type="button" class="btn pill-focus" style="flex:1;" onclick="sendKey('home')">${DYN_ICONS.home}<span>TV Home</span></button>
          <button type="button" class="btn" style="flex:1;" onclick="sendKey('search')">${DYN_ICONS.search}<span>TV Search</span></button>
        </div>
        <div class="input-row" style="margin-top:8px;">
          <button type="button" class="btn" style="flex:1;" onclick="dynCaptureScreenshot()">${DYN_ICONS.camera}<span>Screenshot</span></button>
          <button type="button" class="btn" style="flex:1;" onclick="switchTab('remote')">Open Remote</button>
        </div>
      </div>
    `;
  }
}

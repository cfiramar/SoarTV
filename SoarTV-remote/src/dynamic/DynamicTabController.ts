/**
 * Modular OOP Controller for the SoarTV Companion Remote "Dynamic" tab (`#tab-dynamic`).
 *
 * Why: Keeps all 11 context-aware Dynamic views, diff-signature rendering, touch long-press
 * handling, virtual mouse stream pad, Stremio subtitle/delay bridge, screenshot preview/save,
 * Home accordion/lazy-genre browser, unified action-completion search, Settings search/toggles,
 * and controller pairing/editing cleanly encapsulated away from `remoteApp.ts`.
 */

import type {
  CastZoomTransform,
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
  GamingGameItem,
  GamingStatus,
  LocalCastAlbumState,
  PhoneMirrorStatusResponse,
  RemoteRole,
  SmartHomeDevice,
  SmartHomeIconKind,
  SmartHomeRoutineId,
  TvActiveModal,
  TvFocusedInput,
  TvLiveState,
  TvRemoteService,
  TvStatus,
} from '../services/TvRemoteService';
import {
  clampCastZoomTransform,
  computePinchZoomStep,
  formatGameSubtitle,
  resolveCastSwipeDirection,
  resolveSmartHomeIconKind,
} from '../services/TvRemoteService';
import {
  ContextualThumbIconId,
  DynamicContextDebouncer,
  DynamicContextKind,
  ResolvedDynamicContext,
  UnifiedDockTabId,
  computeProgressPercent,
  formatEndsAtClock,
  formatMediaClock,
  formatSubtitleDelayTenths,
  groupSettingsIntoSections,
  isStremioPlayback,
  mergeSearchHistory,
  parseSubtitleDelayTenths,
  resolveContextualThumbAction,
  resolveDockTabForDynamicContext,
  resolveDynamicContext,
  resolveUnifiedTabTapDecision,
  shouldShowOnScreenVolumeSteppers,
  sortGamesByLastPlayed,
} from '../services/DynamicContextResolver';

export interface DynamicHostBridge {
  getService(): TvRemoteService;
  getStatus(): TvStatus | null;
  getRole(): RemoteRole | '';
  getGamingStatus(): GamingStatus | null;
  getShowHiddenGames(): boolean;
  getSmartHomeDevices(): SmartHomeDevice[];
  getSmartHomeLoadState(): 'idle' | 'loading' | 'ready' | 'error';
  refreshSmartHome(showFeedback: boolean): void;
  getMirrorStatus(): PhoneMirrorStatusResponse | null;
  refreshMirrorState(): void;
  isNativeScreenMirrorSupported?(): boolean;
  isNativeMirrorRunning?(): boolean;
  isNotificationPrivacyGranted?(): boolean;
  getMirrorQuality?(): string;
  getMirrorAudioEnabled?(): boolean;
  getLocalCastAlbumState?(): LocalCastAlbumState | null;
  navigateCastAlbum?(delta: number): void;
  jumpToCastAlbumIndex?(index: number): void;
  toggleCastSlideshow?(): void;
  seekCastVideoToMs?(positionMs: number): void;
  sendCastZoom?(scale: number, panX: number, panY: number): void;
  openMirrorOptionsSheet?(): void;
  isNativeApk(): boolean;
  isDynamicTabActive(): boolean;
  onActiveDockTabChanged?(tab: UnifiedDockTabId): void;
  onRemoteSearchStateChanged?(open: boolean): void;
  sendKey(key: string): void;
  launchApp(pkg: string): void;
  toggleTvPower(): void;
  runSmartRoutine(routineId: SmartHomeRoutineId): void;
  toggleSmartDevice(deviceId: string): void;
  openSmartDeviceSheet(deviceId: string): void;
  wakeGamingLaptop(): void;
  openGamingPcSheet(): void;
  openSmartRoutinesSheet?(): void;
  getLocalAppIconDataUri?(tvPkg: string, appLabel: string): string;
  unlockWithBiometricOrSheet(): void;
  launchGamingItem(gameId: string, title: string): void;
  refreshGamingStatus(force?: boolean): Promise<GamingStatus | null>;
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
  routineClock: '<svg class="icon icon-md" viewBox="0 0 24 24"><path d="M21 12a9 9 0 1 1-2.64-6.36"/><polyline points="21 3 21 8 16 8"/><polyline points="12 7 12 12 15.5 14"/></svg>',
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
  refresh: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="M21 12a9 9 0 0 0-9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"/><path d="M3 3v5h5"/><path d="M3 12a9 9 0 0 0 9 9 9.75 9.75 0 0 0 6.74-2.74L21 16"/><path d="M16 16h5v5"/></svg>',
  wifi: '<svg class="icon sh-tile-icon" viewBox="0 0 24 24"><path d="M5 12.55a11 11 0 0 1 14.08 0"/><path d="M1.42 9a16 16 0 0 1 21.16 0"/><path d="M8.53 16.11a6 6 0 0 1 6.95 0"/><line x1="12" y1="20" x2="12.01" y2="20"/></svg>',
  bulbTile: '<svg class="icon sh-tile-icon" viewBox="0 0 24 24"><path d="M9 18h6"/><path d="M10 22h4"/><path d="M15.09 14c.18-.98.65-1.74 1.41-2.5A4.65 4.65 0 0 0 18 8 6 6 0 0 0 6 8c0 1 .23 2.23 1.5 3.5A4.61 4.61 0 0 1 8.91 14"/></svg>',
  moonTile: '<svg class="icon sh-tile-icon" viewBox="0 0 24 24"><path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z"/></svg>',
  sparklesTile: '<svg class="icon sh-tile-icon" viewBox="0 0 24 24"><path d="m12 3-1.912 5.813a2 2 0 0 1-1.275 1.275L3 12l5.813 1.912a2 2 0 0 1 1.275 1.275L12 21l1.912-5.813a2 2 0 0 1 1.275-1.275L21 12l-5.813-1.912a2 2 0 0 1-1.275-1.275L12 3Z"/></svg>',
  micTile: '<svg class="icon sh-tile-icon" viewBox="0 0 24 24"><path d="M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3Z"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><line x1="12" y1="19" x2="12" y2="22"/></svg>',
  monitor: '<svg class="icon icon-sm" viewBox="0 0 24 24"><rect x="2" y="3" width="20" height="14" rx="2"/><line x1="8" y1="21" x2="16" y2="21"/><line x1="12" y1="17" x2="12" y2="21"/></svg>',
  film: '<svg class="icon icon-sm" viewBox="0 0 24 24"><rect x="2" y="4" width="20" height="16" rx="2"/><line x1="7" y1="4" x2="7" y2="20"/><line x1="17" y1="4" x2="17" y2="20"/><line x1="2" y1="9" x2="7" y2="9"/><line x1="2" y1="15" x2="7" y2="15"/><line x1="17" y1="9" x2="22" y2="9"/><line x1="17" y1="15" x2="22" y2="15"/></svg>',
  eye: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Z"/><circle cx="12" cy="12" r="3"/></svg>',
  eyeOff: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="M9.88 9.88a3 3 0 1 0 4.24 4.24"/><path d="M10.73 5.08A10.43 10.43 0 0 1 12 5c7 0 10 7 10 7a13.16 13.16 0 0 1-1.67 2.68"/><path d="M6.61 6.61A13.526 13.526 0 0 0 2 12s3 7 10 7a9.74 9.74 0 0 0 5.39-1.61"/><line x1="2" y1="2" x2="22" y2="22"/></svg>',
  chevronRight: '<svg class="icon icon-sm" viewBox="0 0 24 24"><polyline points="9 18 15 12 9 6"/></svg>',
  chevronLeft: '<svg class="icon icon-sm" viewBox="0 0 24 24"><polyline points="15 18 9 12 15 6"/></svg>',
  rotateCw: '<svg class="icon icon-sm" viewBox="0 0 24 24"><path d="M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8"/><path d="M21 3v5h-5"/></svg>',
  playSm: '<svg class="icon icon-sm" viewBox="0 0 24 24"><polygon points="6 4 20 12 6 20 6 4"/></svg>',
  pauseSm: '<svg class="icon icon-sm" viewBox="0 0 24 24"><rect x="6" y="4" width="4" height="16" rx="1"/><rect x="14" y="4" width="4" height="16" rx="1"/></svg>',
  images: '<svg class="icon icon-sm" viewBox="0 0 24 24"><rect x="3" y="5" width="14" height="12" rx="2"/><path d="m7 14 2.5-2.5L12 14l2-2 3 3"/><path d="M21 9v10a2 2 0 0 1-2 2H8"/></svg>',
  send: '<svg class="icon icon-sm" viewBox="0 0 24 24"><line x1="22" y1="2" x2="11" y2="13"/><polygon points="22 2 15 22 11 13 2 9 22 2"/></svg>',
  check: '<svg class="icon icon-sm" viewBox="0 0 24 24"><polyline points="20 6 9 17 4 12"/></svg>',
  close: '<svg class="icon icon-sm" viewBox="0 0 24 24"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>',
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

  // Unified bottom dock & remote-only overlays (Search + Phone-Local Smart Home)
  private activeDockTab: UnifiedDockTabId = 'home';
  private remoteSearchOverlayOpen = false;
  private phoneSmartHomeOpen = false;
  private gamingStreamHudDismissed = false;
  private optimisticRootKind: DynamicContextKind | '' = '';
  private optimisticRootUntilMs = 0;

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
  private lastHomeCatalogRevision = '';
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
  private subtitlesPollTimers: Array<ReturnType<typeof setTimeout>> = [];
  private subtitlesRequestSentAtMs = 0;
  private subtitlesOpenBusyUntil = 0;
  private optimisticDelayTenths: number | null = null;
  private optimisticDelayQuietUntilMs = 0;
  private subtitleDelayPendingCount = 0;
  private subtitleDelayQueue: Promise<void> = Promise.resolve();
  private lastMediaVideoKey = '';
  private pendingStremioLaunch: { title: string; subtitle: string; startedAtMs: number; untilMs: number } | null = null;
  private pendingStreamPlayback: { title: string; subtitle: string; startedAtMs: number; untilMs: number } | null = null;
  private isSeekingSlider = false;
  private isZoomGesturing = false;
  private castZoomMediaKey = '';
  private castZoom: CastZoomTransform = { scale: 1, panX: 0, panY: 0 };
  private castZoomLastSentAtMs = 0;
  private castZoomFlushTimer: ReturnType<typeof setTimeout> | null = null;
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
  private showHiddenApps = false;
  private activeAppManageTarget: DynamicInstalledAppItem | null = null;
  private appLongPressTimer: ReturnType<typeof setTimeout> | null = null;
  private appLongPressTriggered = false;
  private appLongPressStartX = 0;
  private appLongPressStartY = 0;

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

  public getActiveDockTab(): UnifiedDockTabId {
    return this.activeDockTab;
  }

  public isRemoteSearchOpen(): boolean {
    return this.remoteSearchOverlayOpen;
  }

  /** Resets all cached TV-specific catalog, playback, and context state cleanly on TV switch. */
  public resetForTvSwitch(): void {
    this.latestLive = null;
    this.currentContext = null;
    this.lastEnteredKind = '';
    this.lastRenderedKind = '';
    this.lastBodySig = '';
    this.optimisticRootKind = '';
    this.optimisticRootUntilMs = 0;
    this.gamingStreamHudDismissed = false;
    this.phoneSmartHomeOpen = false;
    this.homeCatalog = null;
    this.homeLastFetchedAt = 0;
    this.lastHomeCatalogRevision = '';
    this.homeGenreItems = {};
    this.homeGenreLoading = {};
    this.installedApps = [];
    this.appsLoadedAt = 0;
    this.clearSubtitlePollTimers();
    this.subtitlesRequestSentAtMs = 0;
    this.optimisticDelayTenths = null;
    this.optimisticDelayQuietUntilMs = 0;
    this.subtitleDelayPendingCount = 0;
    this.lastMediaVideoKey = '';
    this.pendingStremioLaunch = null;
    this.pendingStreamPlayback = null;
    this.subtitleState = null;
    this.isSeekingSlider = false;
    this.activeDockTab = 'home';
    this.bridge.onActiveDockTabChanged?.('home');
    this.render();
  }

  public isActiveAndHandlingModal(): boolean {
    return (
      this.bridge.isDynamicTabActive() &&
      !this.remoteSearchOverlayOpen &&
      this.currentContext?.kind === 'modal'
    );
  }

  public isActiveAndHandlingFocusedInput(): boolean {
    const kind = this.currentContext?.kind;
    return (
      this.bridge.isDynamicTabActive() &&
      (this.remoteSearchOverlayOpen ||
        kind === 'focused_input' ||
        kind === 'soartv_search' ||
        kind === 'soartv_settings')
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

  public toggleRemoteSearch(): void {
    const next = !this.remoteSearchOverlayOpen;
    this.remoteSearchOverlayOpen = next;
    this.bridge.onRemoteSearchStateChanged?.(next);
    this.lastBodySig = '';
    this.lastRenderedKind = '';
    this.render();
    if (next) {
      setTimeout(() => {
        const input = document.getElementById('dynSearchInput') as HTMLInputElement | null;
        if (input) {
          input.focus();
          try {
            const len = input.value.length;
            input.setSelectionRange(len, len);
          } catch {
            // Ignore input selection errors on older WebViews
          }
        }
      }, 40);
    }
  }

  public closeRemoteSearch(): void {
    if (!this.remoteSearchOverlayOpen) return;
    this.remoteSearchOverlayOpen = false;
    this.bridge.onRemoteSearchStateChanged?.(false);
    this.lastBodySig = '';
    this.lastRenderedKind = '';
    this.render();
  }

  public returnToLiveGameStream(): void {
    this.gamingStreamHudDismissed = false;
    this.optimisticRootKind = '';
    this.optimisticRootUntilMs = 0;
    this.lastBodySig = '';
    this.lastRenderedKind = '';
    this.render();
  }

  private mapDockTabToRootKind(tab: UnifiedDockTabId): DynamicContextKind {
    switch (tab) {
      case 'apps':
        return 'soartv_apps';
      case 'gaming':
        return 'soartv_gaming';
      case 'mirror':
        return 'soartv_mirror';
      case 'smarthome':
        return 'soartv_smarthome';
      case 'settings':
        return 'soartv_settings';
      case 'home':
      default:
        return 'soartv_home';
    }
  }

  private buildOptimisticContext(kind: DynamicContextKind): ResolvedDynamicContext {
    const labels: Partial<Record<DynamicContextKind, string>> = {
      soartv_home: 'Home',
      soartv_apps: 'Apps',
      soartv_gaming: 'Gaming',
      soartv_mirror: 'Mirror',
      soartv_smarthome: 'Smart Home',
      soartv_settings: 'Settings',
      media_video: this.latestLive?.playback?.appLabel || 'Now Playing',
      media_music: this.latestLive?.playback?.appLabel || 'Music',
    };
    const pb = this.latestLive?.playback;
    const playbackRunning =
      Boolean(pb?.active) && (pb?.state === 'playing' || pb?.state === 'buffering');
    return {
      kind,
      label: labels[kind] || 'SoarTV',
      subLabel: '',
      urgent: true,
      showBackgroundMiniPlayer: playbackRunning && kind !== 'media_video' && kind !== 'media_music',
    };
  }

  public handleDockTabTap(tab: UnifiedDockTabId): void {
    const liveKind = this.currentContext?.kind || this.mapDockTabToRootKind(this.activeDockTab);
    const decision = resolveUnifiedTabTapDecision({
      tappedTab: tab,
      currentActiveTab: this.activeDockTab,
      currentContextKind: liveKind,
      remoteSearchOpen: this.remoteSearchOverlayOpen,
      gamingStreamHudDismissed: this.gamingStreamHudDismissed,
      phoneLocalSmartHomeOpen: this.phoneSmartHomeOpen,
    });

    if (decision.closeSearchOverlay && this.remoteSearchOverlayOpen) {
      this.remoteSearchOverlayOpen = false;
      this.bridge.onRemoteSearchStateChanged?.(false);
    }

    if (decision.openPhoneLocalSmartHome) {
      this.phoneSmartHomeOpen = true;
      this.activeDockTab = 'smarthome';
      this.bridge.onActiveDockTabChanged?.('smarthome');
      this.optimisticRootKind = '';
      this.optimisticRootUntilMs = 0;
      this.lastEnteredKind = 'soartv_smarthome';
      this.onContextEntered('soartv_smarthome');
      this.lastBodySig = '';
      this.lastRenderedKind = '';
      this.render();
      return;
    }

    if (decision.closePhoneLocalSmartHome && this.phoneSmartHomeOpen) {
      this.phoneSmartHomeOpen = false;
    }

    this.activeDockTab = decision.targetTab;
    this.bridge.onActiveDockTabChanged?.(decision.targetTab);

    if (decision.dismissGameStreamHudOnly) {
      this.gamingStreamHudDismissed = true;
      this.optimisticRootKind = '';
      this.optimisticRootUntilMs = 0;
      this.lastBodySig = '';
      this.lastRenderedKind = '';
      void this.bridge.refreshGamingStatus(false);
      this.render();
      return;
    }

    if (decision.restoreGameStreamHud) {
      this.gamingStreamHudDismissed = false;
      this.optimisticRootKind = '';
      this.optimisticRootUntilMs = 0;
      this.lastBodySig = '';
      this.lastRenderedKind = '';
      this.render();
      return;
    }

    if (decision.clearSettingsSearch) {
      this.settingsQuery = '';
      const input = document.getElementById('dynSettingsSearchInput') as HTMLInputElement | null;
      if (input) input.value = '';
      void this.fetchSettingsResults('');
    }

    if (decision.clearAppsFilter) {
      this.appsFilter = '';
      const input = document.getElementById('dynAppsFilterInput') as HTMLInputElement | null;
      if (input) input.value = '';
    }

    if (decision.sendTvKey) {
      this.pendingStremioLaunch = null;
      this.pendingStreamPlayback = null;
      this.bridge.sendKey(decision.sendTvKey);
      const targetKind = this.mapDockTabToRootKind(decision.targetTab);
      this.optimisticRootKind = targetKind;
      this.optimisticRootUntilMs = Date.now() + 2600;
      this.currentContext = this.buildOptimisticContext(targetKind);
      this.lastEnteredKind = targetKind;
      this.onContextEntered(targetKind);
      this.lastBodySig = '';
      this.lastRenderedKind = '';
      this.render();
      return;
    }

    this.lastBodySig = '';
    this.lastRenderedKind = '';
    this.render();
  }

  public onLiveState(live: TvLiveState, forceImmediate: boolean = false): void {
    this.latestLive = live;
    if (!live.activeGameStream?.active) {
      this.gamingStreamHudDismissed = false;
    }
    const status = this.bridge.getStatus();
    const candidate = resolveDynamicContext(live, status?.enabledTabs);
    const resolved = forceImmediate
      ? this.commitImmediate(candidate)
      : this.debouncer.update(candidate, Date.now());

    // Clear pending Stremio streams/playback intents once TV catches up or timeout expires
    const nowMs = Date.now();
    const playbackActiveNow =
      Boolean(live.playback?.active) &&
      (live.playback?.state === 'playing' || live.playback?.state === 'paused' || live.playback?.state === 'buffering');
    if (playbackActiveNow && live.playback?.title) {
      const mediaKey = `${(live.playback.packageName || '').trim().toLowerCase()}|${live.playback.title.trim()}`;
      if (this.lastMediaVideoKey && this.lastMediaVideoKey !== mediaKey) {
        this.subtitleState = null;
        this.resetOptimisticSubtitleDelay();
        this.subtitleDelayPendingCount = 0;
      }
      this.lastMediaVideoKey = mediaKey;
    }
    if (this.pendingStremioLaunch) {
      const hasRealStreams = live.stremioUi?.mode === 'streams' && (live.stremioUi.streams?.length || 0) > 0;
      const returnedToHome = Boolean(live.tvContext?.hostAttached) && nowMs - this.pendingStremioLaunch.startedAtMs > 2200;
      if (nowMs >= this.pendingStremioLaunch.untilMs || hasRealStreams || playbackActiveNow || returnedToHome) {
        this.pendingStremioLaunch = null;
      }
    }
    if (this.pendingStreamPlayback) {
      const hasLiveTimeline = playbackActiveNow && (live.playback?.durationMs || 0) > 0;
      const returnedToHome = Boolean(live.tvContext?.hostAttached) && nowMs - this.pendingStreamPlayback.startedAtMs > 2200;
      if (nowMs >= this.pendingStreamPlayback.untilMs || hasLiveTimeline || returnedToHome) {
        this.pendingStreamPlayback = null;
      }
    }

    // Clear optimistic dock transition once TV catches up or timeout expires
    if (this.optimisticRootKind) {
      const keepPendingStreams =
        this.optimisticRootKind === 'stremio_streams' && Boolean(this.pendingStremioLaunch) && !playbackActiveNow;
      const keepPendingPlayback =
        this.optimisticRootKind === 'media_video' && Boolean(this.pendingStreamPlayback);
      if (
        (!keepPendingStreams && !keepPendingPlayback && resolved.kind === this.optimisticRootKind) ||
        nowMs >= this.optimisticRootUntilMs ||
        (this.optimisticRootKind === 'stremio_streams' && playbackActiveNow)
      ) {
        this.optimisticRootKind = '';
        this.optimisticRootUntilMs = 0;
      }
    }

    let effectiveCtx = this.optimisticRootKind
      ? this.buildOptimisticContext(this.optimisticRootKind)
      : resolved;
    if (
      !this.optimisticRootKind &&
      this.pendingStremioLaunch &&
      effectiveCtx.kind !== 'modal' &&
      effectiveCtx.kind !== 'focused_input' &&
      !playbackActiveNow
    ) {
      effectiveCtx = {
        kind: 'stremio_streams',
        label: this.pendingStremioLaunch.title || 'Loading Streams',
        subLabel: this.pendingStremioLaunch.subtitle || 'Loading available streams in Stremio',
        urgent: true,
        showBackgroundMiniPlayer: false,
      };
    } else if (
      !this.optimisticRootKind &&
      this.pendingStreamPlayback &&
      effectiveCtx.kind === 'stremio_streams'
    ) {
      effectiveCtx = {
        kind: 'media_video',
        label: 'Starting · Stremio',
        subLabel: this.pendingStreamPlayback.title,
        urgent: true,
        showBackgroundMiniPlayer: false,
      };
    }
    this.currentContext = effectiveCtx;

    // Sync bottom dock active pill to match TV screen (keep Smart Home active while phone-local overlay is open)
    const nextDock: UnifiedDockTabId = this.phoneSmartHomeOpen
      ? 'smarthome'
      : resolveDockTabForDynamicContext(effectiveCtx.kind, this.activeDockTab);
    if (nextDock !== this.activeDockTab) {
      this.activeDockTab = nextDock;
      this.bridge.onActiveDockTabChanged?.(nextDock);
    }

    if (live.tvContext && (live.tvContext.subTab === 0 || live.tvContext.subTab === 1)) {
      const tvSub: 'tv' | 'movie' = live.tvContext.subTab === 1 ? 'movie' : 'tv';
      if (tvSub !== this.homeSubTab && effectiveCtx.kind === 'soartv_home') {
        this.homeSubTab = tvSub;
        this.homeGenreItems = {};
        void this.loadHomeCatalog(true);
      }
    }

    // Automatically refresh Home Continue Watching / Watch List whenever TV's catalog revision changes
    const nextCatRev = (live.tvContext?.homeCatalogRevision || '').trim();
    if (nextCatRev && nextCatRev !== this.lastHomeCatalogRevision) {
      const hadPrevRev = Boolean(this.lastHomeCatalogRevision);
      this.lastHomeCatalogRevision = nextCatRev;
      if (hadPrevRev && (effectiveCtx.kind === 'soartv_home' || this.homeCatalog !== null)) {
        void this.loadHomeCatalog(true);
      }
    }

    if (document.getElementById('sheet-comfort')?.classList.contains('visible')) {
      this.renderComfortSheetBody();
    }

    if (!this.bridge.isDynamicTabActive()) {
      return;
    }

    const displayKind = this.resolveDisplayKind(effectiveCtx);
    if (displayKind !== this.lastEnteredKind) {
      this.lastEnteredKind = displayKind;
      this.onContextEntered(displayKind);
    }
    this.render();
  }

  private resolveDisplayKind(ctx: ResolvedDynamicContext): DynamicContextKind {
    if (this.remoteSearchOverlayOpen) {
      return 'soartv_search';
    }
    if (this.phoneSmartHomeOpen) {
      return 'soartv_smarthome';
    }
    if (ctx.kind === 'game_stream' && this.gamingStreamHudDismissed) {
      return 'soartv_gaming';
    }
    return ctx.kind;
  }

  private commitImmediate(candidate: ResolvedDynamicContext): ResolvedDynamicContext {
    this.debouncer.setPinned(false);
    return this.debouncer.update({ ...candidate, urgent: true }, Date.now());
  }

  private onContextEntered(kind: DynamicContextKind): void {
    this.lastBodySig = '';
    if (kind === 'soartv_home') {
      void this.loadHomeCatalog(false);
    } else if (kind === 'soartv_gaming') {
      void this.bridge.refreshGamingStatus(false);
    } else if (kind === 'soartv_smarthome') {
      if (
        this.bridge.getSmartHomeDevices().length === 0 ||
        this.bridge.getSmartHomeLoadState() === 'error'
      ) {
        this.bridge.refreshSmartHome(false);
      }
    } else if (kind === 'soartv_settings') {
      void this.fetchSettingsResults(this.settingsQuery);
    } else if (kind === 'soartv_apps') {
      void this.loadInstalledApps(false);
    } else if (kind === 'soartv_mirror' || kind === 'mirror_active') {
      this.bridge.refreshMirrorState();
    } else if (kind === 'soartv_search') {
      const liveQ =
        !this.remoteSearchOverlayOpen && this.latestLive?.focusedInput?.active
          ? this.latestLive.focusedInput.text
          : '';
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
    if (document.getElementById('sheet-gaming-pc')?.classList.contains('visible')) {
      this.syncGamingPcControllersSheet();
    }
    if (document.getElementById('sheet-mirror-options')?.classList.contains('visible')) {
      this.renderMirrorOptionsSheetBody();
    }
    if (document.getElementById('sheet-comfort')?.classList.contains('visible')) {
      this.renderComfortSheetBody();
    }
    if (!this.bridge.isDynamicTabActive()) return;
    this.lastBodySig = '';
    this.render();
  }

  public openPlaybackFromMini(): void {
    const pb = this.latestLive?.playback;
    if (!pb?.active) return;
    const targetKind: DynamicContextKind =
      this.latestLive?.tvContext?.category === 'music' ? 'media_music' : 'media_video';
    this.remoteSearchOverlayOpen = false;
    this.phoneSmartHomeOpen = false;
    this.bridge.onRemoteSearchStateChanged?.(false);
    this.activeDockTab = 'home';
    this.bridge.onActiveDockTabChanged?.('home');
    this.optimisticRootKind = targetKind;
    this.optimisticRootUntilMs = Date.now() + 8000;
    this.currentContext = this.buildOptimisticContext(targetKind);
    this.lastBodySig = '';
    this.lastRenderedKind = '';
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

  public render(): void {
    const root = document.getElementById('tab-dynamic');
    if (!root) return;

    const ctx = this.currentContext || resolveDynamicContext(this.latestLive, this.bridge.getStatus()?.enabledTabs);
    this.currentContext = ctx;
    const kind = this.resolveDisplayKind(ctx);
    this.renderHeaderOnly();
    this.renderContextualThumbAction(kind);
    this.renderBackgroundMiniBar(ctx);

    const stage = document.getElementById('dynStage');
    if (!stage) return;

    const isSameKind = kind === this.lastRenderedKind;

    // Preserve focused text inputs cleanly for interactive text screens
    if (isSameKind && (kind === 'soartv_search' || kind === 'soartv_settings' || kind === 'soartv_apps' || kind === 'focused_input')) {
      this.updateInteractiveSubView(kind);
      return;
    }

    // Preserve Cast URL inputs when user is actively typing a link on the Mirror screen
    if (isSameKind && (kind === 'soartv_mirror' || kind === 'mirror_active')) {
      const activeId = (document.activeElement as HTMLElement | null)?.id || '';
      if (activeId === 'castUrlInput' || activeId === 'castTitleInput') {
        return;
      }
    }

    // Avoid clobbering playback sliders or active pinch-to-zoom gestures mid-interaction
    if (
      isSameKind &&
      (((kind === 'media_video' || kind === 'mirror_active' || kind === 'soartv_mirror') && this.isSeekingSlider) ||
        ((kind === 'mirror_active' || kind === 'soartv_mirror') && this.isZoomGesturing))
    ) {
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
      case 'stremio_streams':
        stage.innerHTML = this.renderStremioStreamsViewHtml();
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
      case 'mirror_active':
      case 'soartv_mirror':
        stage.innerHTML = this.renderMirrorDynamicHtml(kind);
        this.bindMirrorMediaStageEvents();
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
    const searchBtn = document.getElementById('openSearchSheetBtn');
    if (searchBtn) {
      searchBtn.classList.toggle('is-active', this.remoteSearchOverlayOpen);
      searchBtn.setAttribute('aria-pressed', this.remoteSearchOverlayOpen ? 'true' : 'false');
    }
  }

  private renderThumbActionIconSvg(icon: ContextualThumbIconId): string {
    switch (icon) {
      case 'tv':
        return DYN_ICONS.monitor;
      case 'film':
        return DYN_ICONS.film;
      case 'eye':
        return DYN_ICONS.eye;
      case 'eye_off':
        return DYN_ICONS.eyeOff;
      case 'clock':
        return DYN_ICONS.routineClock;
      case 'mute':
        return DYN_ICONS.mute;
      case 'unmute':
        return DYN_ICONS.unmute;
      case 'sliders':
      default:
        return DYN_ICONS.sliders;
    }
  }

  private renderContextualThumbAction(displayKind: DynamicContextKind): void {
    const spec = resolveContextualThumbAction({
      displayKind,
      homeSubTab: this.homeSubTab,
      showHiddenApps: this.showHiddenApps,
      muted: Boolean(this.latestLive?.audio?.muted),
    });
    const ids = ['thumbActionBtnLeft', 'thumbActionBtnRight'];
    for (const id of ids) {
      const btn = document.getElementById(id) as HTMLButtonElement | null;
      if (!btn) continue;
      if (!spec) {
        btn.classList.add('is-empty');
        btn.classList.remove('is-active');
        btn.setAttribute('aria-hidden', 'true');
        btn.tabIndex = -1;
        continue;
      }
      btn.classList.remove('is-empty');
      btn.classList.toggle('is-active', spec.active);
      btn.setAttribute('aria-hidden', 'false');
      btn.setAttribute('aria-label', spec.ariaLabel);
      btn.setAttribute('title', spec.ariaLabel);
      btn.tabIndex = 0;
      const html = this.renderThumbActionIconSvg(spec.icon);
      if (btn.innerHTML !== html) {
        btn.innerHTML = html;
      }
    }
  }

  public triggerContextualThumbAction(): void {
    const ctx = this.currentContext || resolveDynamicContext(this.latestLive, this.bridge.getStatus()?.enabledTabs);
    const kind = this.resolveDisplayKind(ctx);
    const spec = resolveContextualThumbAction({
      displayKind: kind,
      homeSubTab: this.homeSubTab,
      showHiddenApps: this.showHiddenApps,
      muted: Boolean(this.latestLive?.audio?.muted),
    });
    if (!spec) return;
    if (typeof navigator !== 'undefined' && navigator.vibrate) {
      try {
        navigator.vibrate(12);
      } catch {
        // Ignore vibration failures
      }
    }
    switch (spec.id) {
      case 'toggle_mute':
        this.bridge.sendKey('mute');
        break;
      case 'toggle_home_subtab': {
        const next: 'tv' | 'movie' = this.homeSubTab === 'movie' ? 'tv' : 'movie';
        this.setHomeSubTab(next);
        this.bridge.showToast(next === 'movie' ? 'Movies' : 'TV Shows');
        break;
      }
      case 'toggle_hidden_apps': {
        const hiddenCount = this.installedApps.filter((a) => a.hidden).length;
        if (!this.showHiddenApps && hiddenCount === 0 && this.installedApps.length > 0) {
          this.bridge.showToast('No hidden apps');
          return;
        }
        this.showHiddenApps = !this.showHiddenApps;
        this.renderContextualThumbAction(kind);
        this.updateInteractiveSubView('soartv_apps');
        this.bridge.showToast(this.showHiddenApps ? `Showing ${hiddenCount} hidden apps` : 'Hidden apps hidden');
        break;
      }
      case 'open_gaming_settings':
        this.bridge.openGamingPcSheet();
        this.syncGamingPcControllersSheet();
        break;
      case 'open_mirror_options':
        this.bridge.openMirrorOptionsSheet?.();
        this.renderMirrorOptionsSheetBody();
        break;
      case 'open_smart_routines':
        this.bridge.openSmartRoutinesSheet?.();
        break;
    }
  }

  private renderBackgroundMiniBar(ctx: ResolvedDynamicContext): void {
    const el = document.getElementById('dynBgMiniBar');
    if (!el) return;
    const pb = this.latestLive?.playback;
    const showForPhoneSmartHome = this.phoneSmartHomeOpen && Boolean(pb?.active);
    if (this.remoteSearchOverlayOpen || (!ctx.showBackgroundMiniPlayer && !showForPhoneSmartHome) || !pb?.active) {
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
      case 'stremio_streams': {
        const su = live?.stremioUi;
        return JSON.stringify({
          mode: su?.mode,
          title: su?.title || this.pendingStremioLaunch?.title || '',
          ep: su?.episodeLabel || this.pendingStremioLaunch?.subtitle || '',
          l: su?.canScrollLeft,
          r: su?.canScrollRight,
          addons: (su?.addons || []).map((a) => `${a.label}:${a.selected ? 1 : 0}`),
          streams: (su?.streams || []).map((s) => `${s.index}:${s.signature}:${s.focused ? 1 : 0}`),
        });
      }
      case 'media_video':
      case 'media_music': {
        const pb = live?.playback;
        const sl = live?.sleepTimer;
        return [
          kind,
          live?.tvContext?.foregroundPackage,
          live?.tvContext?.appLabel,
          pb?.state,
          pb?.title || this.pendingStreamPlayback?.title || '',
          pb?.subtitle || this.pendingStreamPlayback?.subtitle || '',
          pb?.packageName,
          Math.floor((pb?.positionMs || 0) / 1000),
          pb?.durationMs,
          sl?.minutesLeft,
          this.getDisplayedSubtitleDelayLabel(),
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
          cw: (this.homeCatalog?.continueWatching || []).map(
            (x) => `${x.id}:${x.episodeLine || ''}:${Math.round((x.progress || 0) * 100)}`
          ),
          wl: (this.homeCatalog?.watchList || []).map((x) => `${x.key}:${x.watched ? 1 : 0}`),
          rec: this.homeCatalog?.recommended?.length ?? 0,
          tr: this.homeCatalog?.trending?.length ?? 0,
        });
      case 'soartv_gaming': {
        const g = this.bridge.getGamingStatus();
        return JSON.stringify({
          showHidden: this.bridge.getShowHiddenGames(),
          streamActive: Boolean(live?.activeGameStream?.active),
          streamTitle: live?.activeGameStream?.title || '',
          dismissedHud: this.gamingStreamHudDismissed,
          games: sortGamesByLastPlayed(g?.games || []).map(
            (x) => `${x.id}:${x.hidden ? 1 : 0}:${x.lastPlayedAt || 0}:${x.imageUrl || ''}`
          ),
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
          this.bridge.isNativeApk(),
        ].join('|');
      }
      case 'soartv_smarthome':
        return JSON.stringify({
          loadState: this.bridge.getSmartHomeLoadState(),
          devices: this.bridge.getSmartHomeDevices().map((d) => `${d.id}:${d.isOn || d.on ? 1 : 0}:${d.statusText || d.status || ''}:${d.name}`),
        });
      case 'soartv_mirror':
      case 'mirror_active': {
        const alb = this.bridge.getLocalCastAlbumState?.();
        return JSON.stringify({
          kind,
          mirror: this.bridge.getMirrorStatus(),
          nativeRunning: Boolean(this.bridge.isNativeMirrorRunning?.()),
          quality: this.bridge.getMirrorQuality?.() || '1080p',
          audio: this.bridge.getMirrorAudioEnabled?.() !== false,
          album: alb
            ? {
                batchId: alb.batchId,
                idx: alb.currentIndex,
                slide: alb.slideshowActive,
                up: alb.uploadedCount,
                tot: alb.totalCount,
                items: alb.items.map((x) => `${x.id}:${x.uploaded ? 1 : 0}:${x.uploading ? 1 : 0}:${x.failed ? 1 : 0}`),
              }
            : null,
        });
      }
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
      const wrapEl = document.getElementById('dynAppsContent');
      if (wrapEl) wrapEl.innerHTML = this.renderAppsContentInnerHtml();
    }
  }

  // ============================================================================
  // VIEW 1: UNIFIED SEARCH + DIRECT-EXECUTE ACTION COMPLETIONS
  // ============================================================================

  private shouldMirrorSearchKeystrokesToTv(): boolean {
    if (this.latestLive?.focusedInput?.active) return true;
    if (!this.remoteSearchOverlayOpen && this.latestLive?.activeScreen === 0) return true;
    return false;
  }

  private renderSearchViewHtml(): string {
    const headerHtml = this.remoteSearchOverlayOpen
      ? `
        <div class="dyn-search-head">
          <span class="dyn-search-title">Quick Search</span>
          <button type="button" class="btn btn-chip" onclick="dynCloseRemoteSearch()">${DYN_ICONS.close}<span>Done</span></button>
        </div>
      `
      : '';
    return `
      <div class="dyn-section">
        ${headerHtml}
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
        const thumb =
          item.poster ||
          item.imageUrl ||
          (item.type === 'app' ? this.resolveAppIconSrc(item.pkg || item.id, item.title) : '');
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
                ? `<img class="dyn-action-thumb${item.type === 'app' ? ' is-square' : ''}" src="${dynEsc(thumb)}" alt="" loading="lazy" />`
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
    if (this.shouldMirrorSearchKeystrokesToTv()) {
      this.searchMirrorTimer = setTimeout(() => {
        if (this.shouldMirrorSearchKeystrokesToTv()) {
          void this.bridge.getService().updateTvInputField(trimmed, false);
        }
      }, 180);
    }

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
    if (this.shouldMirrorSearchKeystrokesToTv()) {
      void this.bridge.getService().updateTvInputField(q, true);
    } else {
      void this.bridge.getService().sendText(q, true);
      this.bridge.showToast(`Searching TV: ${q}`);
    }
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
    if (this.shouldMirrorSearchKeystrokesToTv()) {
      void this.bridge.getService().updateTvInputField('', false);
    }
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
      if (this.remoteSearchOverlayOpen) this.closeRemoteSearch();
    } else if (type === 'media') {
      this.beginPendingStremioStreams(title, '');
      await this.bridge.getService().openHomeItem({
        rowType: 'search',
        key: id,
        uri: stremioLink,
        title,
        kind: kind || 'tv',
        imdbId,
      });
      this.bridge.showToast(`Opening ${title} in Stremio`);
      if (this.remoteSearchOverlayOpen) this.closeRemoteSearch();
    } else if (type === 'setting') {
      await this.bridge.getService().performSettingsAction(rowType === 'toggle' ? 'toggle' : 'jump', encodedPath);
      this.bridge.showToast(rowType === 'toggle' ? `Toggled ${title}` : `Opened ${title}`);
      if (rowType === 'toggle') {
        void this.fetchSearchSuggestions(this.searchQuery, false);
      } else if (this.remoteSearchOverlayOpen) {
        this.closeRemoteSearch();
      }
    } else if (type === 'game') {
      this.bridge.launchGamingItem(id, title);
      if (this.remoteSearchOverlayOpen) this.closeRemoteSearch();
    } else if (type === 'smarthome_device') {
      this.bridge.toggleSmartDevice(id);
    } else if (type === 'smarthome_routine') {
      this.bridge.runSmartRoutine(id as SmartHomeRoutineId);
      if (this.remoteSearchOverlayOpen) this.closeRemoteSearch();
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
      const clr = document.getElementById('dynSearchClearBtn');
      if (clr) clr.style.display = transcript ? 'inline-flex' : 'none';
      this.recordSearchHistory(transcript);
      if (this.shouldMirrorSearchKeystrokesToTv()) {
        void this.bridge.getService().updateTvInputField(transcript, true);
      }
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

    if (!cat && this.homeCatalogLoading) {
      const posterSkeletons = Array.from({ length: 4 })
        .map(
          () => `
            <div class="dyn-poster-card" aria-hidden="true">
              <div class="dyn-poster-frame dyn-shimmer"></div>
              <div class="dyn-skel-line dyn-shimmer" style="width:78%;height:11px;margin-top:4px;"></div>
            </div>
          `
        )
        .join('');
      return `
        <div class="dyn-stack">
          <section class="dyn-accordion lg-sm open">
            <div class="dyn-acc-head" style="pointer-events:none;">
              <span class="dyn-acc-title">Continue Watching</span>
            </div>
            <div class="dyn-acc-body">
              <div class="dyn-poster-row">${posterSkeletons}</div>
            </div>
          </section>
        </div>
      `;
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
        cw.length > 0
          ? `<div class="dyn-poster-row">${cw.map((it) => this.renderContinueCardHtml(it)).join('')}</div>`
          : '<div class="dyn-row-empty">Nothing in progress yet.</div>'
      ),
      this.renderAccordionSection(
        'watchlist',
        'Watch List',
        wl.length > 0
          ? `<div class="dyn-poster-row">${wl.map((p) => this.renderPickCardHtml(p, 'watchlist')).join('')}</div>`
          : '<div class="dyn-row-empty">Your Watch List is empty.</div>'
      ),
      this.renderAccordionSection(
        'recommended',
        'Recommended',
        rec.length > 0
          ? `<div class="dyn-poster-row">${rec.map((p) => this.renderPickCardHtml(p, 'recommended')).join('')}</div>`
          : '<div class="dyn-row-empty">Recommendations warming up on TV...</div>'
      ),
      this.renderAccordionSection(
        'trending',
        'Trending',
        tr.length > 0
          ? `<div class="dyn-poster-row">${tr.map((p) => this.renderPickCardHtml(p, 'trending')).join('')}</div>`
          : '<div class="dyn-row-empty">Trending items loading...</div>'
      ),
      this.renderAccordionSection(
        'all',
        'All Genres',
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

    return `<div class="dyn-stack">${sections.join('')}</div>`;
  }

  private renderAccordionSection(key: string, title: string, contentHtml: string): string {
    const open = Boolean(this.homeExpandedSections[key]);
    return `
      <section class="dyn-accordion lg-sm${open ? ' open' : ''}">
        <button type="button" class="dyn-acc-head" onclick="dynToggleHomeSection('${dynEsc(key)}')">
          <span class="dyn-acc-title">${dynEsc(title)}</span>
          <span class="dyn-acc-right">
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
        const epEl = card.querySelector('.dyn-poster-ep');
        const epLine = epEl ? (epEl.textContent || '').trim() : '';
        this.beginPendingStremioStreams(title, epLine);
        void this.bridge.getService().openHomeItem({ rowType, key, uri, title, kind, imdbId });
        this.bridge.showToast(`Opening ${title} in Stremio`);
      });
    });
  }

  private beginPendingStremioStreams(title: string, subtitle: string): void {
    const now = Date.now();
    this.pendingStreamPlayback = null;
    this.pendingStremioLaunch = {
      title: (title || '').trim() || 'Stremio',
      subtitle: (subtitle || '').trim(),
      startedAtMs: now,
      untilMs: now + 10_000,
    };
    this.remoteSearchOverlayOpen = false;
    this.phoneSmartHomeOpen = false;
    this.bridge.onRemoteSearchStateChanged?.(false);
    this.optimisticRootKind = 'stremio_streams';
    this.optimisticRootUntilMs = now + 4_500;
    this.currentContext = {
      kind: 'stremio_streams',
      label: this.pendingStremioLaunch.title,
      subLabel: this.pendingStremioLaunch.subtitle || 'Loading available streams in Stremio',
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
    this.lastBodySig = '';
    this.lastRenderedKind = '';
    this.render();
  }

  private beginPendingStreamPlayback(title: string, subtitle: string): void {
    const now = Date.now();
    this.pendingStremioLaunch = null;
    this.pendingStreamPlayback = {
      title: (title || '').trim() || 'Stremio',
      subtitle: (subtitle || '').trim(),
      startedAtMs: now,
      untilMs: now + 12_000,
    };
    this.optimisticRootKind = 'media_video';
    this.optimisticRootUntilMs = now + 5_000;
    this.currentContext = {
      kind: 'media_video',
      label: 'Starting · Stremio',
      subLabel: this.pendingStreamPlayback.title,
      urgent: true,
      showBackgroundMiniPlayer: false,
    };
    this.lastBodySig = '';
    this.lastRenderedKind = '';
    this.render();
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
  // VIEW 3A: STREMIO TORRENT / STREAM SELECTION PICKER
  // ============================================================================

  private renderStremioStreamsViewHtml(): string {
    const su = this.latestLive?.stremioUi;
    const title = su?.title || this.pendingStremioLaunch?.title || 'Stremio';
    const ep = su?.episodeLabel || this.pendingStremioLaunch?.subtitle || '';
    const addons = Array.isArray(su?.addons) ? su!.addons! : [];
    const streams = Array.isArray(su?.streams) ? su!.streams! : [];

    const addonChipsHtml =
      addons.length > 1
        ? `
          <div class="dyn-chips-wrap" style="margin-top:8px;">
            ${addons
              .map(
                (a) =>
                  `<button type="button" class="btn btn-chip${a.selected ? ' pill-focus' : ''}" onclick="dynSelectStremioAddon('${dynEsc(a.label)}')">${dynEsc(a.label)}</button>`
              )
              .join('')}
          </div>
        `
        : '';

    const streamCardsHtml =
      streams.length > 0
        ? streams
            .map((s) => {
              const badgeLines = (s.badge || '')
                .split('\n')
                .map((l) => l.trim())
                .filter(Boolean);
              const detailLines = (s.details || '')
                .split('\n')
                .map((l) => l.trim())
                .filter(Boolean);
              const primaryBadge = badgeLines[0] || `Stream ${s.index + 1}`;
              const subBadges = badgeLines.slice(1).join(' · ');
              return `
                <button type="button" class="dyn-stream-card lg-sm${s.focused || s.selected ? ' is-focused' : ''}" onclick="dynSelectStremioStream(${s.index}, '${dynEsc(s.signature)}')">
                  <div class="dyn-stream-head">
                    <span class="dyn-stream-badge">${dynEsc(primaryBadge)}</span>
                    ${subBadges ? `<span class="dyn-stream-subbadge">${dynEsc(subBadges)}</span>` : ''}
                  </div>
                  ${
                    detailLines.length > 0
                      ? `<div class="dyn-stream-details">${detailLines
                          .map((line) => `<div class="dyn-stream-line">${dynEsc(line)}</div>`)
                          .join('')}</div>`
                      : ''
                  }
                </button>
              `;
            })
            .join('')
        : `
          <div class="dyn-stream-skeleton lg-sm" aria-hidden="true">
            <div class="dyn-skel-line dyn-shimmer" style="width:42%;height:13px;"></div>
            <div class="dyn-skel-line dyn-shimmer" style="width:86%;height:11px;"></div>
            <div class="dyn-skel-line dyn-shimmer" style="width:64%;height:11px;"></div>
          </div>
          <div class="dyn-stream-skeleton lg-sm" aria-hidden="true">
            <div class="dyn-skel-line dyn-shimmer" style="width:36%;height:13px;"></div>
            <div class="dyn-skel-line dyn-shimmer" style="width:78%;height:11px;"></div>
          </div>
          <div class="tv-row-sub" style="text-align:center;padding:2px 0;">Loading available streams from Stremio...</div>
        `;

    const showPaging = Boolean(su?.canScrollLeft || su?.canScrollRight);
    const footerHtml = showPaging
      ? `
        <div class="input-row">
          <button type="button" class="btn" style="flex:1;" onclick="dynScrollStremioStreams('left')" ${su?.canScrollLeft ? '' : 'disabled'}>Previous</button>
          <button type="button" class="btn" style="flex:1;" onclick="dynScrollStremioStreams('right')">More Streams</button>
          <button type="button" class="btn input-icon-btn" onclick="dynRefreshStremioStreams()" aria-label="Refresh streams">${DYN_ICONS.refresh}</button>
        </div>
      `
      : `
        <div class="input-row">
          <button type="button" class="btn" style="flex:1;" onclick="dynRefreshStremioStreams()">${DYN_ICONS.refresh}<span>Refresh Streams</span></button>
        </div>
      `;

    return `
      <div class="dyn-stack">
        <div class="dyn-card lg">
          <div class="dyn-now-app">${streams.length > 0 ? 'Stremio · Select Stream' : 'Stremio · Loading Streams'}</div>
          <div class="dyn-now-title">${dynEsc(title)}</div>
          ${ep ? `<div class="dyn-now-sub">${dynEsc(ep)}</div>` : ''}
          ${addonChipsHtml}
        </div>
        <div class="dyn-stack">${streamCardsHtml}</div>
        ${footerHtml}
      </div>
    `;
  }

  public async selectStremioStream(index: number, signature: string): Promise<void> {
    const su = this.latestLive?.stremioUi;
    const title = su?.title || this.pendingStremioLaunch?.title || 'Stremio';
    const ep = su?.episodeLabel || this.pendingStremioLaunch?.subtitle || '';
    this.beginPendingStreamPlayback(title, ep);
    await this.bridge.getService().sendMediaAction('stremio_select_stream', {
      streamIndex: index,
      signature,
    });
    this.bridge.showToast('Starting stream on TV...');
  }

  public async scrollStremioStreams(direction: 'left' | 'right'): Promise<void> {
    await this.bridge.getService().sendMediaAction('stremio_scroll_streams', { direction });
  }

  public async selectStremioAddon(addonLabel: string): Promise<void> {
    await this.bridge.getService().sendMediaAction('stremio_select_addon', { addonLabel });
    this.bridge.showToast(`Filter: ${addonLabel}`);
  }

  public async refreshStremioStreams(): Promise<void> {
    await this.bridge.getService().sendMediaAction('stremio_refresh_streams');
  }

  public onSeekSliderStart(): void {
    this.isSeekingSlider = true;
  }

  public onSeekSliderEnd(): void {
    this.isSeekingSlider = false;
  }

  public async seekToMs(positionMs: number): Promise<void> {
    this.isSeekingSlider = false;
    await this.bridge.getService().sendMediaAction('seek', { positionMs });
  }

  // ============================================================================
  // VIEW 3 & 4: MEDIA PLAYING (VIDEO + SUBTITLES + COMFORT MODAL + SCREENSHOT) & MUSIC
  // ============================================================================

  private renderVolumeCardHtml(muted: boolean, volPct: number, inlineBarOnly: boolean = false): string {
    const showSteppers = shouldShowOnScreenVolumeSteppers(this.bridge.isNativeApk());
    const muteBtnHtml = showSteppers
      ? `<button type="button" class="btn${muted ? ' pill-focus' : ''}" style="flex:1;" onclick="sendKey('mute')">${muted ? DYN_ICONS.unmute : DYN_ICONS.mute}<span>${muted ? 'Unmute' : inlineBarOnly ? `Vol ${volPct}%` : 'Mute'}</span></button>`
      : `<button type="button" class="btn${muted ? ' pill-focus' : ''}" style="flex:1;" onclick="sendKey('mute')">${muted ? DYN_ICONS.unmute : DYN_ICONS.mute}<span>${muted ? 'Unmute TV' : `Mute · Vol ${volPct}%`}</span></button>`;

    const barHtml = showSteppers
      ? `
        <div class="dyn-vol-bar">
          <button type="button" class="btn input-icon-btn" onclick="sendKey('vol_down')" aria-label="Volume down">${DYN_ICONS.volDown}</button>
          ${muteBtnHtml}
          <button type="button" class="btn input-icon-btn" onclick="sendKey('vol_up')" aria-label="Volume up">${DYN_ICONS.volUp}</button>
        </div>
      `
      : `<div class="dyn-vol-bar">${muteBtnHtml}</div>`;

    if (inlineBarOnly) {
      return barHtml;
    }

    return `
      <div class="dyn-card lg-sm">
        <div class="dyn-card-head">
          <span class="dyn-card-label">Audio</span>
          <span class="dyn-card-meta">${muted ? 'Muted' : `${volPct}%`}${showSteppers ? '' : ' · Phone volume keys'}</span>
        </div>
        ${barHtml}
      </div>
    `;
  }

  private renderMediaVideoViewHtml(): string {
    const pb = this.latestLive?.playback;
    const sl = this.latestLive?.sleepTimer;
    const fgPkg = (this.latestLive?.tvContext?.foregroundPackage || '').trim().toLowerCase();
    const fgCat = (this.latestLive?.tvContext?.category || '').trim().toLowerCase();
    const pbPkg = (pb?.packageName || '').trim().toLowerCase();
    const isDifferentKnownVideoApp =
      (fgCat === 'video' || Boolean(this.latestLive?.tvContext?.isStremio)) &&
      Boolean(fgPkg) &&
      Boolean(pbPkg) &&
      fgPkg !== pbPkg;
    const activePb = pb?.active && !pb.isMusic && !isDifferentKnownVideoApp ? pb : undefined;
    const isPlaying = activePb?.state === 'playing' || activePb?.state === 'buffering';
    const stremio =
      isStremioPlayback(activePb, fgPkg) || Boolean(this.pendingStreamPlayback);
    const appName = activePb?.appLabel || (stremio ? 'Stremio' : this.latestLive?.tvContext?.appLabel || 'Video');
    const displayTitle =
      activePb?.title ||
      this.pendingStreamPlayback?.title ||
      this.latestLive?.stremioUi?.title ||
      `Browsing ${appName}`;
    const displaySub = activePb?.subtitle || this.pendingStreamPlayback?.subtitle || '';
    const endsAt = activePb ? formatEndsAtClock(activePb.positionMs || 0, activePb.durationMs || 0) : '';
    const sleepMin = sl && sl.minutesLeft > 0 ? sl.minutesLeft : 0;
    const delayReadout = this.getDisplayedSubtitleDelayLabel();

    // Always keep the timeline slot rendered during video playback / stream startup so there is
    // zero vertical layout jump while the TV reports exact position & duration.
    const hasExactTimeline = Boolean(activePb && activePb.durationMs > 0);
    const showTimelineSkeleton =
      !hasExactTimeline && (Boolean(activePb) || Boolean(this.pendingStreamPlayback) || stremio);
    const progressHtml = hasExactTimeline
      ? `
        <div class="dyn-progress-wrap">
          <input type="range" class="dyn-seek-slider" min="0" max="${Math.floor(activePb!.durationMs)}"
            value="${Math.floor(activePb!.positionMs)}"
            onpointerdown="dynSeekStart()" onpointerup="dynSeekEnd()" onpointercancel="dynSeekEnd()"
            onchange="dynSeekToMs(Number(this.value))" aria-label="Playback position" />
          <div class="dyn-time-row">
            <span>${formatMediaClock(activePb!.positionMs)}</span>
            ${endsAt ? `<span class="dyn-ends-at">${dynEsc(endsAt)}</span>` : ''}
            <span>-${formatMediaClock(Math.max(0, activePb!.durationMs - activePb!.positionMs))}</span>
          </div>
        </div>
      `
      : showTimelineSkeleton
        ? `
          <div class="dyn-progress-wrap is-syncing">
            <div class="dyn-timeline-skeleton dyn-shimmer" aria-hidden="true"></div>
            <div class="dyn-time-row">
              <span>${activePb && activePb.positionMs > 0 ? formatMediaClock(activePb.positionMs) : '--:--'}</span>
              <span class="dyn-ends-at">${this.pendingStreamPlayback ? 'Starting stream...' : 'Syncing timeline...'}</span>
              <span>--:--</span>
            </div>
          </div>
        `
        : '';

    const subtitlesOnClick = stremio ? 'dynOpenSubtitlesSheet()' : "dynMediaCmd('captions')";
    const comfortLabel = sleepMin > 0 ? `Comfort · ${sleepMin}m` : 'Comfort';
    const inlineDelayBarHtml = stremio
      ? `
        <div class="dyn-sub-delay-bar lg-sm" role="group" aria-label="Subtitle delay">
          <button type="button" class="btn dyn-sub-delay-step" onclick="dynSubtitleDelay(-1)" aria-label="Subtitles earlier 0.1 seconds">
            <span>-0.1s</span>
          </button>
          <button type="button" class="dyn-sub-delay-mid" onclick="dynOpenSubtitlesSheet()" aria-label="Subtitle delay ${dynEsc(delayReadout)}, tap for subtitle options">
            <span class="dyn-sub-delay-lbl">Subtitles Delay</span>
            <span class="dyn-sub-delay-val">${dynEsc(delayReadout)}</span>
          </button>
          <button type="button" class="btn dyn-sub-delay-step" onclick="dynSubtitleDelay(1)" aria-label="Subtitles later 0.1 seconds">
            <span>+0.1s</span>
          </button>
        </div>
      `
      : '';

    return `
      <div class="dyn-stack">
        <div class="dyn-card lg">
          <div class="dyn-now-app">${dynEsc(appName)}</div>
          <div class="dyn-now-title">${dynEsc(displayTitle)}</div>
          ${displaySub ? `<div class="dyn-now-sub">${dynEsc(displaySub)}</div>` : ''}
          ${progressHtml}
          <div class="dyn-transport-row">
            <button type="button" class="dyn-transport-orb lg-sm" onclick="dynMediaCmd('rewind')" aria-label="Rewind 10 seconds">${DYN_ICONS.rewind}</button>
            <button type="button" class="dyn-transport-primary" onclick="dynMediaCmd('toggle')" aria-label="${isPlaying ? 'Pause' : 'Play'}">${isPlaying ? DYN_ICONS.pause : DYN_ICONS.play}</button>
            <button type="button" class="dyn-transport-orb lg-sm" onclick="dynMediaCmd('fast_forward')" aria-label="Fast forward 10 seconds">${DYN_ICONS.forward}</button>
          </div>
        </div>

        ${inlineDelayBarHtml}

        <div class="dyn-media-actions">
          <button type="button" class="btn lg-sm" onclick="${subtitlesOnClick}">${DYN_ICONS.captions}<span>Subtitles</span></button>
          <button type="button" class="btn lg-sm${sleepMin > 0 ? ' pill-focus' : ''}" onclick="dynOpenComfortSheet()">${DYN_ICONS.moon}<span>${dynEsc(comfortLabel)}</span></button>
          <button type="button" class="btn lg-sm" onclick="dynCaptureScreenshot()" ${this.screenshotBusy ? 'disabled' : ''}>${DYN_ICONS.camera}<span>${this.screenshotBusy ? 'Saving...' : 'Screenshot'}</span></button>
        </div>
      </div>
    `;
  }

  private renderMediaMusicViewHtml(): string {
    const pb = this.latestLive?.playback;
    const isPlaying = pb?.state === 'playing' || pb?.state === 'buffering';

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

        <div class="input-row">
          <button type="button" class="btn lg-sm" style="flex:1;" onclick="dynOpenComfortSheet()">${DYN_ICONS.moon}<span>Comfort</span></button>
          <button type="button" class="btn lg-sm" style="flex:1;" onclick="dynMediaCmd('dim_screensaver')">${DYN_ICONS.sparkles}<span>Screensaver</span></button>
          <button type="button" class="btn lg-sm" style="flex:1;" onclick="toggleTvPower()">${DYN_ICONS.power}<span>Screen Off</span></button>
        </div>
      </div>
    `;
  }

  public openComfortSheet(): void {
    const sheet = document.getElementById('sheet-comfort');
    if (sheet) sheet.classList.add('visible');
    if (this.bridge.getSmartHomeDevices().length === 0) {
      this.bridge.refreshSmartHome(false);
    }
    this.renderComfortSheetBody();
  }

  public renderComfortSheetBody(): void {
    const body = document.getElementById('comfortSheetBody');
    if (!body) return;
    const sl = this.latestLive?.sleepTimer;
    const pb = this.latestLive?.playback;
    const smarthomeEnabled = this.bridge.getStatus()?.enabledTabs?.smarthome !== false;
    const devices = smarthomeEnabled ? this.bridge.getSmartHomeDevices() : [];
    const lights = devices.filter((d) => (d.protocol || '').toUpperCase() === 'WIZ_LIGHT');
    const acs = devices.filter((d) => {
      const p = (d.protocol || '').toUpperCase();
      return p === 'SENSIBO_AC' || p === 'TUYA_AC';
    });

    const sleepActive = Boolean(sl && sl.minutesLeft > 0);
    const sleepMeta = sleepActive ? `${sl!.minutesLeft}m · Sleeps at ${sl!.sleepAtLabel}` : 'Off';
    const remMs = pb?.active && pb.durationMs > pb.positionMs ? pb.durationMs - pb.positionMs : 0;

    const lightsHtml = smarthomeEnabled
      ? `
        <div class="tv-row">
          <div class="tv-row-head">
            <div class="tv-row-title">Lights</div>
            ${
              lights.length > 0
                ? `<button type="button" class="btn btn-chip" onclick="closeSheet('comfort'); selectSmartDevice('${dynEsc(lights[0].id)}')">Tune</button>`
                : ''
            }
          </div>
          <div class="dyn-chips-wrap">
            <button type="button" class="btn btn-chip${lights.some((l) => l.isOn || l.on) ? ' pill-focus' : ''}" onclick="dynToggleRoomLights()">Room Lights</button>
            <button type="button" class="btn btn-chip" onclick="runSmartRoutine('movie_time')">${DYN_ICONS.sparkles}<span>Movie Time</span></button>
            <button type="button" class="btn btn-chip" onclick="runSmartRoutine('all_lights_bright')">Lights 100%</button>
            <button type="button" class="btn btn-chip" onclick="runSmartRoutine('good_night')">All Off</button>
          </div>
        </div>
      `
      : '';

    const acHtml =
      smarthomeEnabled && acs.length > 0
        ? `
          <div class="tv-row">
            <div class="tv-row-title">Air Conditioning</div>
            <div class="dyn-stack" style="gap:7px;">
              ${acs
                .map((ac) => {
                  const isOn = Boolean(ac.isOn || ac.on);
                  const st = ac.statusText || ac.status || (isOn ? 'On' : 'Off');
                  return `
                    <div class="input-row">
                      <button type="button" class="btn${isOn ? ' pill-focus' : ''}" style="flex:1; justify-content:space-between;" onclick="toggleDevice('${dynEsc(ac.id)}')">
                        <span>${dynEsc(ac.name)}</span>
                        <span style="opacity:0.78; font-weight:500;">${dynEsc(st)}</span>
                      </button>
                      <button type="button" class="btn input-icon-btn" onclick="closeSheet('comfort'); selectSmartDevice('${dynEsc(ac.id)}')" aria-label="Adjust ${dynEsc(ac.name)}">${DYN_ICONS.sliders}</button>
                    </div>
                  `;
                })
                .join('')}
            </div>
          </div>
        `
        : '';

    const sleepHtml = `
      <div class="tv-row">
        <div class="tv-row-head">
          <div class="tv-row-title">Sleep Timer</div>
          <div class="tv-row-sub">${dynEsc(sleepMeta)}</div>
        </div>
        <div class="dyn-chips-wrap">
          <button type="button" class="btn btn-chip" onclick="dynSetSleepTimer('set', 15)">15m</button>
          <button type="button" class="btn btn-chip" onclick="dynSetSleepTimer('set', 30)">${DYN_ICONS.moon}<span>30m</span></button>
          <button type="button" class="btn btn-chip" onclick="dynSetSleepTimer('set', 45)">45m</button>
          <button type="button" class="btn btn-chip" onclick="dynSetSleepTimer('set', 60)">60m</button>
          <button type="button" class="btn btn-chip" onclick="dynSetSleepTimer('add', 5)">+5m</button>
          ${remMs > 60_000 ? `<button type="button" class="btn btn-chip" onclick="dynSetSleepTimer('end_of_show', ${Math.floor(remMs)})">End of Show</button>` : ''}
          ${sleepActive ? `<button type="button" class="btn btn-chip btn-danger" onclick="dynSetSleepTimer('off', 0)">Timer Off</button>` : ''}
        </div>
      </div>
    `;

    body.innerHTML = `${lightsHtml}${acHtml}${sleepHtml}`;
  }

  public async sendMediaCommand(action: string, extra: Record<string, unknown> = {}): Promise<void> {
    await this.bridge.getService().sendMediaAction(action, extra);
  }

  private clearSubtitlePollTimers(): void {
    for (const t of this.subtitlesPollTimers) {
      clearTimeout(t);
    }
    this.subtitlesPollTimers = [];
  }

  private scheduleSubtitleSnapshotPolls(delaysMs: number[], sentAtMs: number): void {
    this.clearSubtitlePollTimers();
    this.subtitlesRequestSentAtMs = sentAtMs;
    for (const delay of delaysMs) {
      const timer = setTimeout(() => {
        void this.refreshSubtitleSnapshot(true, sentAtMs);
      }, delay);
      this.subtitlesPollTimers.push(timer);
    }
  }

  private getDisplayedSubtitleDelayLabel(): string {
    if (this.optimisticDelayTenths !== null) {
      return formatSubtitleDelayTenths(this.optimisticDelayTenths);
    }
    const raw = this.subtitleState?.delayLabel;
    if (!raw || !raw.trim()) return '0.0s';
    return formatSubtitleDelayTenths(parseSubtitleDelayTenths(raw));
  }

  private applySubtitleDelayLabelToDom(label: string): void {
    const sheetDelayEl = document.getElementById('subtitlesDelayReadout');
    if (sheetDelayEl) {
      sheetDelayEl.textContent = label;
    }
    const inlineValEl = document.querySelector<HTMLElement>('.dyn-sub-delay-val');
    if (inlineValEl) {
      inlineValEl.textContent = label;
      const midBtn = inlineValEl.closest<HTMLElement>('.dyn-sub-delay-mid');
      if (midBtn) {
        midBtn.setAttribute('aria-label', `Subtitle delay ${label}, tap for subtitle options`);
      }
      if (this.lastRenderedKind === 'media_video') {
        this.lastBodySig = this.computeViewSignature('media_video');
      }
    } else if (this.bridge.isDynamicTabActive() && this.currentContext?.kind === 'media_video') {
      this.lastBodySig = '';
      this.render();
    }
  }

  private resetOptimisticSubtitleDelay(): void {
    this.optimisticDelayTenths = null;
    this.optimisticDelayQuietUntilMs = 0;
  }

  public async subtitleDelay(dir: -1 | 1): Promise<void> {
    const cmd = dir < 0 ? 'sub_delay_minus' : 'sub_delay_plus';
    const sentAt = Date.now();
    const baseTenths =
      this.optimisticDelayTenths !== null
        ? this.optimisticDelayTenths
        : parseSubtitleDelayTenths(this.subtitleState?.delayLabel);
    const nextTenths = baseTenths + dir;
    const nextLabel = formatSubtitleDelayTenths(nextTenths);

    // Update UI optimistically right away so rapid +0.1s / -0.1s taps stay crisp and accurate
    // even while earlier taps are still executing sequentially on the TV.
    this.optimisticDelayTenths = nextTenths;
    this.optimisticDelayQuietUntilMs = sentAt + 2800;
    this.subtitleDelayPendingCount += 1;
    if (this.subtitleState) {
      this.subtitleState = { ...this.subtitleState, delayLabel: nextLabel };
    } else {
      this.subtitleState = {
        panelOpen: false,
        delayLabel: nextLabel,
        lastMethod: 'optimistic',
        message: '',
        updatedAtMs: sentAt,
        languages: [],
        tracks: [],
      };
    }
    this.applySubtitleDelayLabelToDom(nextLabel);
    this.bridge.showToast(`Subtitle delay ${nextLabel}`);

    // Serialize HTTP delay actions in strict FIFO order so rapid taps never overtake each other.
    this.subtitleDelayQueue = this.subtitleDelayQueue
      .then(async () => {
        try {
          await this.bridge.getService().sendMediaAction(cmd, { tryHotkey: false });
        } finally {
          this.subtitleDelayPendingCount = Math.max(0, this.subtitleDelayPendingCount - 1);
          const doneAt = Date.now();
          if (this.subtitleDelayPendingCount === 0) {
            this.optimisticDelayQuietUntilMs = Math.max(this.optimisticDelayQuietUntilMs, doneAt + 1400);
            this.scheduleSubtitleSnapshotPolls([420, 1450, 2400], doneAt);
          }
        }
      })
      .catch(() => {
        this.subtitleDelayPendingCount = Math.max(0, this.subtitleDelayPendingCount - 1);
      });

    // Also poll during initial burst in case Stremio opens the Delay bar and confirms early.
    this.scheduleSubtitleSnapshotPolls([650, 1550, 2900], sentAt);
  }

  public async openSubtitlesSheet(): Promise<void> {
    const now = Date.now();
    const sheet = document.getElementById('sheet-subtitles');
    const langEl = document.getElementById('subtitlesLanguagesList');
    const body = document.getElementById('subtitlesTracksList');
    const delayEl = document.getElementById('subtitlesDelayReadout');
    if (delayEl) delayEl.textContent = this.getDisplayedSubtitleDelayLabel();
    if (sheet) sheet.classList.add('visible');
    if (now < this.subtitlesOpenBusyUntil) return;
    this.subtitlesOpenBusyUntil = now + 550;
    if (langEl) langEl.innerHTML = '';
    if (body) body.innerHTML = '<div class="tv-row-sub">Loading languages from Stremio...</div>';
    await this.bridge.getService().sendMediaAction('sub_list_tracks');
    // Opening from hidden HUD can take ~1.4-1.8s (DPAD_UP -> HUD -> tap -> modal scrape); poll until fresh languages arrive.
    this.scheduleSubtitleSnapshotPolls([500, 1050, 1650, 2350, 3200], now);
  }

  public async refreshSubtitlesSheetNow(): Promise<void> {
    const now = Date.now();
    const body = document.getElementById('subtitlesTracksList');
    if (body && (!this.subtitleState?.languages || this.subtitleState.languages.length === 0)) {
      body.innerHTML = '<div class="tv-row-sub">Syncing subtitles with TV...</div>';
    }
    await this.bridge.getService().sendMediaAction('sub_list_tracks');
    this.scheduleSubtitleSnapshotPolls([420, 950, 1600, 2400], now);
  }

  public async closeSubtitlesSheet(): Promise<void> {
    this.clearSubtitlePollTimers();
    this.subtitlesRequestSentAtMs = 0;
    this.subtitlesOpenBusyUntil = 0;
    document.getElementById('sheet-subtitles')?.classList.remove('visible');
    await this.bridge.getService().sendMediaAction('sub_close_menu');
  }

  public async selectSubtitleLanguage(index: number, label: string): Promise<void> {
    const norm = (label || '').trim().toLowerCase();
    const isDisable = norm === 'disabled' || norm === 'off' || norm === 'none';
    const sentAt = Date.now();
    // Stremio resets subtitle delay back to 0.0s when switching subtitle languages.
    this.resetOptimisticSubtitleDelay();
    await this.bridge.getService().sendMediaAction('sub_select_language', {
      trackIndex: index,
      trackLabel: label,
    });
    if (isDisable) {
      this.clearSubtitlePollTimers();
      document.getElementById('sheet-subtitles')?.classList.remove('visible');
      this.bridge.showToast('Subtitles disabled');
      return;
    }
    this.bridge.showToast(`Language: ${label}`);
    this.scheduleSubtitleSnapshotPolls([450, 1000, 1700, 2400], sentAt);
  }

  public async refreshSubtitleSnapshot(updateSheet: boolean = false, minUpdatedAtMs: number = 0): Promise<void> {
    try {
      const snap = await this.bridge.getService().getSubtitleState();
      const rawLangs = Array.isArray(snap.languages) ? snap.languages : [];
      const rawTracks = Array.isArray(snap.tracks) ? snap.tracks : [];
      const snapTs = typeof snap.updatedAtMs === 'number' ? snap.updatedAtMs : 0;
      const isFreshEnough = minUpdatedAtMs <= 0 || snapTs >= minUpdatedAtMs - 250;

      // Ignore stale pre-request empty snapshots while the TV is still opening Stremio's Subtitles modal.
      if (!isFreshEnough && rawLangs.length === 0 && rawTracks.length === 0 && !snap.delayLabel) {
        return;
      }

      // Protect optimistic rapid-tap delay readout from being reverted by intermediate TV snapshots
      // while queued taps are still draining on TV.
      const nowMs = Date.now();
      let effectiveDelayLabel = snap.delayLabel || '';
      if (this.optimisticDelayTenths !== null) {
        const serverHasDelay = Boolean(snap.delayLabel && snap.delayLabel.trim());
        const serverTenths = serverHasDelay ? parseSubtitleDelayTenths(snap.delayLabel) : null;
        if (serverTenths !== null && serverTenths === this.optimisticDelayTenths && this.subtitleDelayPendingCount === 0) {
          this.resetOptimisticSubtitleDelay();
          effectiveDelayLabel = formatSubtitleDelayTenths(serverTenths);
        } else if (this.subtitleDelayPendingCount > 0 || nowMs < this.optimisticDelayQuietUntilMs) {
          effectiveDelayLabel = formatSubtitleDelayTenths(this.optimisticDelayTenths);
        } else {
          this.resetOptimisticSubtitleDelay();
          effectiveDelayLabel = serverHasDelay
            ? formatSubtitleDelayTenths(parseSubtitleDelayTenths(snap.delayLabel))
            : '0.0s';
        }
      } else if (effectiveDelayLabel) {
        effectiveDelayLabel = formatSubtitleDelayTenths(parseSubtitleDelayTenths(effectiveDelayLabel));
      }

      this.subtitleState = { ...snap, delayLabel: effectiveDelayLabel || this.subtitleState?.delayLabel || '0.0s' };
      const displayedDelay = this.getDisplayedSubtitleDelayLabel();

      // Stop remaining retry timers once fresh languages/tracks arrive and no optimistic delay sync is pending.
      if (
        minUpdatedAtMs > 0 &&
        isFreshEnough &&
        this.optimisticDelayTenths === null &&
        this.subtitleDelayPendingCount === 0 &&
        (rawLangs.length > 0 || rawTracks.length > 0)
      ) {
        this.clearSubtitlePollTimers();
      }

      if (updateSheet) {
        const langEl = document.getElementById('subtitlesLanguagesList');
        const body = document.getElementById('subtitlesTracksList');
        const delayEl = document.getElementById('subtitlesDelayReadout');
        if (delayEl) delayEl.textContent = displayedDelay;
        // Keep active languages first and place Disabled/Off at the end to prevent accidental thumb disables.
        const isOff = (lbl: string): boolean => {
          const n = (lbl || '').trim().toLowerCase();
          return n === 'disabled' || n === 'off' || n === 'none';
        };
        const langs = [...rawLangs.filter((lg) => !isOff(lg.label)), ...rawLangs.filter((lg) => isOff(lg.label))];
        if (langEl) {
          langEl.innerHTML =
            langs.length > 0
              ? `
                <div class="dyn-group-label" style="padding-top:0;"><span>Language</span></div>
                <div class="dyn-chips-wrap">
                  ${langs
                    .map(
                      (lg) =>
                        `<button type="button" class="btn btn-chip${lg.selected ? ' pill-focus' : ''}${isOff(lg.label) ? ' btn-danger' : ''}" onclick="dynSelectSubtitleLanguage(${lg.index}, '${dynEsc(lg.label)}')">${dynEsc(lg.label)}</button>`
                    )
                    .join('')}
                </div>
              `
              : '';
        }
        if (body) {
          if (rawTracks.length === 0) {
            if (!isFreshEnough && langs.length === 0) {
              body.innerHTML = '<div class="tv-row-sub">Loading languages from Stremio...</div>';
            } else {
              body.innerHTML =
                langs.length > 0
                  ? '<div class="tv-row-sub">Select a language above to choose a subtitle track.</div>'
                  : `<div class="tv-row-sub">${dynEsc(snap.message || 'Subtitles opened on TV.')}</div>`;
            }
          } else {
            body.innerHTML = `
              <div class="dyn-group-label" style="padding-top:0;"><span>Tracks</span></div>
              ${rawTracks
                .map(
                  (tr) =>
                    `<button type="button" class="btn${tr.selected ? ' pill-focus' : ''}" style="justify-content:flex-start;" onclick="dynSelectSubtitleTrack(${tr.index}, '${dynEsc(tr.label)}')">${dynEsc(tr.label)}</button>`
                )
                .join('')}
            `;
          }
        }
      }
      this.applySubtitleDelayLabelToDom(displayedDelay);
    } catch {
      // Ignore transient errors
    }
  }

  public async selectSubtitleTrack(index: number, label: string): Promise<void> {
    this.resetOptimisticSubtitleDelay();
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
      if (this.latestLive) {
        this.latestLive = {
          ...this.latestLive,
          sleepTimer: { minutesLeft: res.minutesLeft, sleepAtLabel: res.sleepAtLabel || '' },
        };
      }
      if (document.getElementById('sheet-comfort')?.classList.contains('visible')) {
        this.renderComfortSheetBody();
      }
      this.lastBodySig = '';
      this.render();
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

  private renderGamingCardItemHtml(gm: GamingGameItem, compact: boolean): string {
    const art = gm.imageUrl
      ? `<img src="${dynEsc(gm.imageUrl)}" alt="${dynEsc(gm.title)}" loading="lazy" onerror="this.style.display='none'" />`
      : '';
    const subLabel = formatGameSubtitle(gm);
    const hideBtn = !compact
      ? `<button type="button" class="game-hide-btn" onclick="setGamingItemHidden('${dynEsc(gm.id)}', ${!gm.hidden}, event)">${gm.hidden ? 'Unhide' : 'Hide'}</button>`
      : '';
    return `
      <div class="game-item${compact ? ' compact' : ''}" onclick="launchGamingItem('${dynEsc(gm.id)}','${dynEsc(gm.title)}')">
        <div class="game-art-16x9">
          <svg class="icon icon-tile" viewBox="0 0 24 24"><line x1="6" y1="12" x2="10" y2="12"/><line x1="8" y1="10" x2="8" y2="14"/><line x1="15" y1="13" x2="15.01" y2="13"/><line x1="18" y1="11" x2="18.01" y2="11"/><rect x="2" y="6" width="20" height="12" rx="4"/></svg>
          ${art}
          ${hideBtn}
        </div>
        <div class="game-title">${dynEsc(gm.title)}</div>
        <div class="game-sub">${dynEsc(subLabel)}</div>
      </div>
    `;
  }

  private renderGamingLibraryViewHtml(): string {
    const g = this.bridge.getGamingStatus();
    const liveStream = this.latestLive?.activeGameStream;
    const showHidden = this.bridge.getShowHiddenGames();
    const games = sortGamesByLastPlayed(
      (g?.games || []).filter((x) => x.category !== 'system' && (showHidden || !x.hidden))
    );

    const returnStreamBannerHtml =
      liveStream?.active && this.gamingStreamHudDismissed
        ? `
          <div class="dyn-stream-return-bar">
            <div style="min-width:0;">
              <div class="dyn-card-label">Live PC Stream Running</div>
              <div class="dyn-card-meta">${dynEsc(liveStream.title || 'Active PC Game')}</div>
            </div>
            <button type="button" class="btn pill-focus btn-chip" onclick="dynReturnToLiveGameStream()">Return to Stream</button>
          </div>
        `
        : '';

    const allGamesHtml = games.length
      ? `<div class="grid-2">${games.map((gm) => this.renderGamingCardItemHtml(gm, false)).join('')}</div>`
      : '<div class="dyn-empty-card lg-sm">No PC games synced yet. Tap PC &amp; Ctrl → Sync Library to load games.</div>';

    return `
      <div class="dyn-stack">
        ${returnStreamBannerHtml}
        <div class="dyn-group-label" style="padding-top:0;">
          <span>Games Library</span>
          <button type="button" class="dyn-text-link" onclick="dynToggleGamePause()">Pause / Resume (Esc)</button>
        </div>
        ${allGamesHtml}
      </div>
    `;
  }

  /** Populates live PC status pills and paired/connected Controllers inside the unified `#sheet-gaming-pc` sheet. */
  public syncGamingPcControllersSheet(): void {
    const g = this.bridge.getGamingStatus();
    const statusWrap = document.getElementById('gamingSheetStatusPills');
    const ctrlsWrap = document.getElementById('gamingSheetControllersList');

    const boltSvg =
      '<svg class="icon icon-sm" style="width:13px;height:13px;margin-left:2px;flex-shrink:0;" viewBox="0 0 24 24"><polygon points="13 2 3 14 12 14 11 22 21 10 12 10 13 2"/></svg>';

    if (statusWrap) {
      const pcModeLabel = g?.hdmiConnected
        ? 'PC Online · Cable'
        : g?.awake
          ? 'PC Online · Wireless'
          : 'PC Offline';
      const pcLockTxt = g?.awake && g?.locked ? ' · Locked' : '';
      const pcBattTxt =
        g?.awake && typeof g?.batteryPercent === 'number' && g.batteryPercent >= 0
          ? ` · ${g.batteryPercent}%`
          : '';
      const pcBoltHtml =
        g?.awake && g?.batteryCharging && typeof g?.batteryPercent === 'number' && g.batteryPercent >= 0
          ? boltSvg
          : '';
      const activeCtrls = Array.isArray(g?.controllers) ? g.controllers : [];
      const ctrlSummaryPill = `<div class="status-pill${activeCtrls.length ? ' connected' : ''}">${DYN_ICONS.gamepad}<span>${dynEsc(g?.controllerSummary || `${activeCtrls.length} Controllers Connected`)}</span></div>`;
      const pcPill = `<div class="${g?.awake ? 'status-pill online connected' : 'status-pill'}">${DYN_ICONS.monitor}<span>${dynEsc(pcModeLabel + pcLockTxt + pcBattTxt)}</span>${pcBoltHtml}</div>`;
      statusWrap.innerHTML = `${pcPill}${ctrlSummaryPill}`;
    }

    if (ctrlsWrap) {
      const knownCtrls = g?.allKnownControllers || g?.controllers || [];
      ctrlsWrap.innerHTML = knownCtrls.length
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
    }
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

        ${this.renderVolumeCardHtml(muted, volPct, true)}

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
    const actionKind = isToggle ? 'toggle' : 'jump';
    return `
      <button type="button" class="dyn-setting-item" onclick="dynSettingAction('${actionKind}','${dynEsc(item.encodedPath)}','${dynEsc(item.title)}')" ${isToggle ? `role="switch" aria-checked="${item.checked ? 'true' : 'false'}"` : ''}>
        <span class="dyn-setting-copy">
          <span class="dyn-setting-title">${dynEsc(item.title)}</span>
          ${sub ? `<span class="dyn-setting-sub">${dynEsc(sub)}</span>` : ''}
        </span>
        <span class="dyn-setting-trail">
          ${!showBreadcrumb && !isToggle && item.value ? `<span class="dyn-setting-val">${dynEsc(item.value)}</span>` : ''}
          ${
            isToggle
              ? `<span class="dyn-switch${item.checked ? ' on' : ''}" aria-hidden="true"><span class="dyn-switch-thumb"></span></span>`
              : `<span class="dyn-setting-chev" aria-hidden="true">${DYN_ICONS.chevronRight}</span>`
          }
        </span>
      </button>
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
              <div class="dyn-settings-group">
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
    return `<div class="dyn-settings-group">${this.settingsResults.map((item) => this.renderSettingRowHtml(item, true)).join('')}</div>`;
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
  // VIEW 8, 9, 10, 11: SMART-HOME, APPS, FOCUSED INPUT, TV MODAL, MIRROR, FALLBACK
  // ============================================================================

  private renderSmartHomeTileIconSvg(kind: SmartHomeIconKind): string {
    if (kind === 'ac') {
      return '<svg class="icon sh-tile-icon" viewBox="0 0 24 24"><rect x="3" y="5" width="18" height="8" rx="2"/><line x1="6" y1="9" x2="18" y2="9"/><path d="M8 16c-.8 1-.8 2 0 3"/><path d="M12 16c-.8 1-.8 2 0 3"/><path d="M16 16c-.8 1-.8 2 0 3"/></svg>';
    }
    if (kind === 'lightbulb') {
      return DYN_ICONS.bulbTile;
    }
    if (kind === 'shower') {
      return '<svg class="icon sh-tile-icon" viewBox="0 0 24 24"><path d="M4 4h4a5 5 0 0 1 5 5v1H7a3 3 0 0 1 3-3"/><path d="M6 10h12"/><line x1="8" y1="14" x2="7.5" y2="16.5"/><line x1="12" y1="14" x2="12" y2="16.5"/><line x1="16" y1="14" x2="16.5" y2="16.5"/><line x1="10" y1="18.5" x2="9.5" y2="20.5"/><line x1="14" y1="18.5" x2="14.5" y2="20.5"/></svg>';
    }
    return '<svg class="icon sh-tile-icon" viewBox="0 0 24 24"><path d="M18.36 6.64a9 9 0 1 1-12.73 0"/><line x1="12" y1="2" x2="12" y2="12"/></svg>';
  }

  private renderSmartHomeMirrorHtml(): string {
    const devices = this.bridge.getSmartHomeDevices();
    const loadState = this.bridge.getSmartHomeLoadState();
    let tilesHtml = '';
    if (devices.length === 0) {
      const emptyMsg =
        loadState === 'loading'
          ? 'Loading smart devices from your TV...'
          : loadState === 'error'
            ? 'Could not load smart devices from TV. Make sure your TV is awake on the same Wi-Fi, then tap Retry.'
            : 'No smart devices detected yet. Tap Scan WiZ to discover bulbs on Wi-Fi or Retry to sync from TV.';
      tilesHtml = `
        <div class="sh-empty-card">
          <div class="tv-row-sub">${dynEsc(emptyMsg)}</div>
          <div class="input-row">
            <button type="button" class="btn pill-focus btn-chip" style="flex:1;" onclick="loadSmartHomeDevices(true)">Retry</button>
            <button type="button" class="btn btn-chip" style="flex:1;" onclick="runSmartRoutine('discover_wiz')">Scan WiZ</button>
          </div>
        </div>
      `;
    } else {
      tilesHtml = devices
        .map((d) => {
          const isOn = Boolean(d.isOn || d.on);
          const statusTxt = d.statusText || d.status || (isOn ? 'On' : 'Off');
          const iconKind = resolveSmartHomeIconKind(d);
          return `
            <div class="sh-tile-item${isOn ? ' is-on' : ''}" onclick="toggleDevice('${dynEsc(d.id)}')">
              <div class="sh-tile-top">
                ${this.renderSmartHomeTileIconSvg(iconKind)}
                <button type="button" class="sh-tile-tune" onclick="selectSmartDevice('${dynEsc(d.id)}', event)" title="Adjust ${dynEsc(d.name)}" aria-label="Adjust ${dynEsc(d.name)}">
                  <svg class="icon icon-sm" style="width:12px;height:12px;" viewBox="0 0 24 24"><line x1="4" y1="21" x2="4" y2="14"/><line x1="4" y1="10" x2="4" y2="3"/><line x1="12" y1="21" x2="12" y2="12"/><line x1="12" y1="8" x2="12" y2="3"/><line x1="20" y1="21" x2="20" y2="16"/><line x1="20" y1="12" x2="20" y2="3"/><line x1="1" y1="14" x2="7" y2="14"/><line x1="9" y1="8" x2="15" y2="8"/><line x1="17" y1="16" x2="23" y2="16"/></svg>
                </button>
              </div>
              <div class="sh-tile-meta">
                <div class="sh-tile-name">${dynEsc(d.name)}</div>
                <div class="sh-tile-status">${dynEsc(statusTxt)}</div>
              </div>
            </div>
          `;
        })
        .join('');
    }

    return `
      <div class="dyn-stack">
        <div class="pane-head" style="margin-bottom:2px;">
          <div class="section-title" style="margin:0;">Smart Home</div>
          <div style="display:flex; align-items:center; gap:6px; flex-shrink:0;">
            <button type="button" class="btn btn-chip" onclick="loadSmartHomeDevices(true)">${DYN_ICONS.refresh}<span>Refresh</span></button>
            <button type="button" class="btn btn-chip pill-focus" onclick="runSmartRoutine('discover_wiz')">Scan WiZ</button>
          </div>
        </div>
        <div class="sh-tiles-grid" style="margin-bottom:4px;">${tilesHtml}</div>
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
          <button id="dynAppsClearBtn" type="button" class="dyn-icon-pill" style="display:${this.appsFilter ? 'inline-flex' : 'none'};" onclick="dynClearAppsFilter()" aria-label="Clear">&times;</button>
        </form>
        <div id="dynAppsContent" class="dyn-stack">${this.renderAppsContentInnerHtml()}</div>
      </div>
    `;
  }

  private resolveAppIconSrc(pkg: string, label: string): string {
    const localUri = this.bridge.getLocalAppIconDataUri?.(pkg, label);
    if (localUri) return localUri;
    return this.bridge.getService().getAppIconUrl(pkg);
  }

  private renderAppDrawerItemHtml(pkg: string, label: string, hidden: boolean): string {
    const iconUrl = this.resolveAppIconSrc(pkg, label);
    const imgHtml = iconUrl
      ? `<img class="app-drawer-icon" src="${dynEsc(iconUrl)}" alt="${dynEsc(label)}" loading="lazy" onerror="this.style.display='none'" />`
      : '';
    return `
      <button type="button" class="app-drawer-item${hidden ? ' is-hidden' : ''}" data-app-pkg="${dynEsc(pkg)}" data-app-label="${dynEsc(label)}" aria-label="${dynEsc(label)}">
        <span class="app-drawer-icon-box">${DYN_ICONS.apps}${imgHtml}</span>
        <span class="app-drawer-name">${dynEsc(label)}</span>
      </button>
    `;
  }

  private renderAppsContentInnerHtml(): string {
    const q = this.appsFilter.trim().toLowerCase();
    const shelfFallback = (this.bridge.getStatus()?.shelfApps || []).filter(
      (a) => !q || a.label.toLowerCase().includes(q) || a.pkg.toLowerCase().includes(q)
    );

    if (this.installedApps.length === 0) {
      if (shelfFallback.length > 0) {
        return `
          <div class="apps-drawer-grid">
            ${shelfFallback.map((a) => this.renderAppDrawerItemHtml(a.pkg, a.label, false)).join('')}
          </div>
        `;
      }
      return '<div class="dyn-empty-card lg-sm">Loading installed apps...</div>';
    }

    // Preserve exact TV Apps screen order from GET /api/apps (no Favorites/All split)
    const matching = this.installedApps.filter(
      (a) => !q || a.label.toLowerCase().includes(q) || a.pkg.toLowerCase().includes(q)
    );
    if (matching.length === 0) {
      return `<div class="dyn-empty-card lg-sm">No apps matching "${dynEsc(this.appsFilter.trim())}".</div>`;
    }

    const displayed = q || this.showHiddenApps ? matching : matching.filter((a) => !a.hidden);
    if (displayed.length === 0) {
      return '<div class="dyn-empty-card lg-sm">All matching apps are hidden. Tap Hidden next to OK to show them.</div>';
    }

    return `
      <div class="apps-drawer-grid">
        ${displayed.map((a) => this.renderAppDrawerItemHtml(a.pkg, a.label, Boolean(a.hidden))).join('')}
      </div>
    `;
  }

  private clearAppLongPressTimer(): void {
    if (this.appLongPressTimer) {
      clearTimeout(this.appLongPressTimer);
      this.appLongPressTimer = null;
    }
  }

  private bindAppsViewEvents(): void {
    const input = document.getElementById('dynAppsFilterInput') as HTMLInputElement | null;
    if (input) {
      input.addEventListener('input', () => {
        this.appsFilter = input.value;
        const clr = document.getElementById('dynAppsClearBtn');
        if (clr) clr.style.display = this.appsFilter ? 'inline-flex' : 'none';
        this.updateInteractiveSubView('soartv_apps');
      });
    }

    const wrap = document.getElementById('dynAppsContent');
    if (!wrap) return;

    const findAppItem = (target: EventTarget | null): HTMLElement | null => {
      if (!target || !(target instanceof Element)) return null;
      return target.closest('.app-drawer-item') as HTMLElement | null;
    };

    wrap.addEventListener('pointerdown', (ev) => {
      const item = findAppItem(ev.target);
      if (!item) return;
      const pkg = item.dataset.appPkg || '';
      if (!pkg) return;
      this.appLongPressTriggered = false;
      this.appLongPressStartX = ev.clientX;
      this.appLongPressStartY = ev.clientY;
      this.clearAppLongPressTimer();
      if (this.bridge.getRole() !== 'GUEST') {
        this.appLongPressTimer = setTimeout(() => {
          this.appLongPressTimer = null;
          this.appLongPressTriggered = true;
          try {
            navigator.vibrate?.(18);
          } catch {
            // Ignore vibration failures on unsupported WebViews
          }
          this.openAppManageSheet(pkg);
        }, 460);
      }
    });

    wrap.addEventListener('pointermove', (ev) => {
      if (!this.appLongPressTimer) return;
      const dx = ev.clientX - this.appLongPressStartX;
      const dy = ev.clientY - this.appLongPressStartY;
      if (dx * dx + dy * dy > 100) {
        this.clearAppLongPressTimer();
      }
    });

    wrap.addEventListener('pointerup', () => this.clearAppLongPressTimer());
    wrap.addEventListener('pointercancel', () => this.clearAppLongPressTimer());

    wrap.addEventListener('contextmenu', (ev) => {
      const item = findAppItem(ev.target);
      if (!item) return;
      ev.preventDefault();
      this.clearAppLongPressTimer();
      const pkg = item.dataset.appPkg || '';
      if (pkg && this.bridge.getRole() !== 'GUEST') {
        this.appLongPressTriggered = true;
        this.openAppManageSheet(pkg);
      }
    });

    wrap.addEventListener('click', (ev) => {
      const targetEl = ev.target instanceof Element ? ev.target : null;
      const toggleBtn = targetEl?.closest('[data-apps-action="toggle-hidden"]');
      if (toggleBtn) {
        this.showHiddenApps = !this.showHiddenApps;
        this.updateInteractiveSubView('soartv_apps');
        return;
      }
      const item = findAppItem(ev.target);
      if (!item) return;
      if (this.appLongPressTriggered) {
        this.appLongPressTriggered = false;
        ev.preventDefault();
        return;
      }
      const pkg = item.dataset.appPkg || '';
      if (pkg) {
        this.bridge.launchApp(pkg);
      }
    });
  }

  public clearAppsFilter(): void {
    this.appsFilter = '';
    const input = document.getElementById('dynAppsFilterInput') as HTMLInputElement | null;
    if (input) {
      input.value = '';
      input.focus();
    }
    const clr = document.getElementById('dynAppsClearBtn');
    if (clr) clr.style.display = 'none';
    this.updateInteractiveSubView('soartv_apps');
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

  public resetCastZoom(): void {
    this.applyLocalCastZoom({ scale: 1, panX: 0, panY: 0 }, true);
  }

  public stepCastZoom(deltaScale: number): void {
    const next = clampCastZoomTransform(
      this.castZoom.scale + deltaScale,
      this.castZoom.panX,
      this.castZoom.panY
    );
    this.applyLocalCastZoom(next, true);
  }

  private applyLocalCastZoom(next: CastZoomTransform, immediateFlush: boolean): void {
    const clamped = clampCastZoomTransform(next.scale, next.panX, next.panY);
    this.castZoom = clamped;
    this.syncCastZoomDomVisuals();
    this.dispatchCastZoomToTv(clamped, immediateFlush);
  }

  private syncCastZoomDomVisuals(): void {
    const img = document.getElementById('mirrorStageImg') as HTMLImageElement | null;
    if (img) {
      const rot = Number(img.dataset.rot || '0') || 0;
      img.style.transition = this.isZoomGesturing ? 'none' : 'transform 0.18s cubic-bezier(0.2, 0.8, 0.2, 1)';
      img.style.transform = `translate3d(${(this.castZoom.panX * 100).toFixed(2)}%, ${(this.castZoom.panY * 100).toFixed(2)}%, 0) scale(${this.castZoom.scale.toFixed(3)}) rotate(${rot}deg)`;
    }
    const badge = document.getElementById('mirrorZoomBadge');
    if (badge) {
      const zoomed = this.castZoom.scale > 1.02;
      badge.textContent = zoomed ? `${this.castZoom.scale.toFixed(1)}x · Reset` : '1.0x';
      badge.classList.toggle('is-zoomed', zoomed);
    }
    const padLabel = document.getElementById('mirrorVideoZoomLabel');
    if (padLabel) {
      padLabel.textContent =
        this.castZoom.scale > 1.02
          ? `Zoom ${this.castZoom.scale.toFixed(1)}x · Drag to pan · Double-tap to reset`
          : 'Pinch to zoom video · Double-tap for 2.5x';
    }
  }

  private dispatchCastZoomToTv(z: CastZoomTransform, immediate: boolean): void {
    const sendNow = () => {
      this.castZoomLastSentAtMs = Date.now();
      if (this.castZoomFlushTimer) {
        clearTimeout(this.castZoomFlushTimer);
        this.castZoomFlushTimer = null;
      }
      if (this.bridge.sendCastZoom) {
        this.bridge.sendCastZoom(z.scale, z.panX, z.panY);
      } else {
        void this.bridge.getService().mirrorAction(z.scale <= 1.01 ? 'zoom_reset' : 'zoom', {
          scale: z.scale,
          panX: z.panX,
          panY: z.panY,
        });
      }
    };
    const elapsed = Date.now() - this.castZoomLastSentAtMs;
    if (immediate || elapsed >= 55) {
      sendNow();
      return;
    }
    if (!this.castZoomFlushTimer) {
      this.castZoomFlushTimer = setTimeout(sendNow, Math.max(12, 55 - elapsed));
    }
  }

  private bindZoomableMirrorSurface(surface: HTMLElement, allowSwipeAt1x: boolean): void {
    let pinchActive = false;
    let pinchStartDist = 1;
    let pinchStartMidX = 0;
    let pinchStartMidY = 0;
    let pinchStartZoom: CastZoomTransform = { scale: 1, panX: 0, panY: 0 };

    let singleActive = false;
    let singleMoved = false;
    let singleStartX = 0;
    let singleStartY = 0;
    let singleStartZoom: CastZoomTransform = { scale: 1, panX: 0, panY: 0 };
    let lastTapAtMs = 0;
    let lastTapX = 0;
    let lastTapY = 0;

    const touchDist = (a: Touch, b: Touch): number => Math.hypot(b.clientX - a.clientX, b.clientY - a.clientY);

    surface.addEventListener(
      'touchstart',
      (ev: TouchEvent) => {
        if ((ev.target as HTMLElement | null)?.closest('button')) return;
        if (ev.touches.length >= 2) {
          ev.preventDefault();
          const t0 = ev.touches[0];
          const t1 = ev.touches[1];
          pinchActive = true;
          singleActive = false;
          this.isZoomGesturing = true;
          pinchStartDist = Math.max(10, touchDist(t0, t1));
          pinchStartMidX = (t0.clientX + t1.clientX) * 0.5;
          pinchStartMidY = (t0.clientY + t1.clientY) * 0.5;
          pinchStartZoom = { ...this.castZoom };
        } else if (ev.touches.length === 1) {
          const t0 = ev.touches[0];
          pinchActive = false;
          singleActive = true;
          singleMoved = false;
          singleStartX = t0.clientX;
          singleStartY = t0.clientY;
          singleStartZoom = { ...this.castZoom };
          if (this.castZoom.scale > 1.02) {
            this.isZoomGesturing = true;
          }
        }
      },
      { passive: false }
    );

    surface.addEventListener(
      'touchmove',
      (ev: TouchEvent) => {
        if ((ev.target as HTMLElement | null)?.closest('button')) return;
        const rect = surface.getBoundingClientRect();
        const w = Math.max(80, rect.width || 280);
        const h = Math.max(80, rect.height || 180);

        if (ev.touches.length >= 2) {
          ev.preventDefault();
          const t0 = ev.touches[0];
          const t1 = ev.touches[1];
          if (!pinchActive) {
            pinchActive = true;
            singleActive = false;
            this.isZoomGesturing = true;
            pinchStartDist = Math.max(10, touchDist(t0, t1));
            pinchStartMidX = (t0.clientX + t1.clientX) * 0.5;
            pinchStartMidY = (t0.clientY + t1.clientY) * 0.5;
            pinchStartZoom = { ...this.castZoom };
            return;
          }
          const curDist = touchDist(t0, t1);
          const curMidX = (t0.clientX + t1.clientX) * 0.5;
          const curMidY = (t0.clientY + t1.clientY) * 0.5;
          const next = computePinchZoomStep(
            pinchStartZoom,
            pinchStartDist,
            curDist,
            curMidX - pinchStartMidX,
            curMidY - pinchStartMidY,
            w,
            h
          );
          this.applyLocalCastZoom(next, false);
        } else if (singleActive && ev.touches.length === 1) {
          const t0 = ev.touches[0];
          const dx = t0.clientX - singleStartX;
          const dy = t0.clientY - singleStartY;
          if (Math.hypot(dx, dy) > 6) {
            singleMoved = true;
          }
          if (this.castZoom.scale > 1.02) {
            ev.preventDefault();
            this.isZoomGesturing = true;
            const next = clampCastZoomTransform(
              singleStartZoom.scale,
              singleStartZoom.panX + dx / w,
              singleStartZoom.panY + dy / h
            );
            this.applyLocalCastZoom(next, false);
          }
        }
      },
      { passive: false }
    );

    const finishTouch = (ev: TouchEvent) => {
      if (ev.touches.length >= 2) return;
      if (pinchActive) {
        pinchActive = false;
        if (ev.touches.length === 1 && this.castZoom.scale > 1.02) {
          // Seamless transition from 2-finger pinch to 1-finger pan without jumping
          singleActive = true;
          singleMoved = true;
          singleStartX = ev.touches[0].clientX;
          singleStartY = ev.touches[0].clientY;
          singleStartZoom = { ...this.castZoom };
          return;
        }
        this.isZoomGesturing = false;
        this.applyLocalCastZoom(this.castZoom, true);
        return;
      }
      if (singleActive && ev.touches.length === 0) {
        singleActive = false;
        const wasZoomGesturing = this.isZoomGesturing;
        this.isZoomGesturing = false;
        const changed = ev.changedTouches && ev.changedTouches[0];
        if (!singleMoved && changed) {
          const now = Date.now();
          if (now - lastTapAtMs < 280 && Math.hypot(changed.clientX - lastTapX, changed.clientY - lastTapY) < 28) {
            lastTapAtMs = 0;
            const nextScale = this.castZoom.scale > 1.05 ? 1 : 2.5;
            this.applyLocalCastZoom({ scale: nextScale, panX: 0, panY: 0 }, true);
            return;
          }
          lastTapAtMs = now;
          lastTapX = changed.clientX;
          lastTapY = changed.clientY;
        } else if (wasZoomGesturing) {
          this.applyLocalCastZoom(this.castZoom, true);
        } else if (allowSwipeAt1x && this.castZoom.scale <= 1.02 && changed) {
          const dir = resolveCastSwipeDirection(changed.clientX - singleStartX, changed.clientY - singleStartY);
          if (dir !== 0) {
            this.bridge.navigateCastAlbum?.(dir);
          }
        }
      }
    };

    surface.addEventListener('touchend', finishTouch, { passive: true });
    surface.addEventListener('touchcancel', () => {
      pinchActive = false;
      singleActive = false;
      if (this.isZoomGesturing) {
        this.isZoomGesturing = false;
        this.applyLocalCastZoom(this.castZoom, true);
      }
    });

    // Mouse / desktop wheel & drag fallback (non-touch devices)
    surface.addEventListener(
      'wheel',
      (ev: WheelEvent) => {
        ev.preventDefault();
        const step = ev.deltaY < 0 ? 0.35 : -0.35;
        this.stepCastZoom(step);
      },
      { passive: false }
    );
  }

  private bindMirrorMediaStageEvents(): void {
    const preview = document.getElementById('mirrorMediaStagePreview');
    if (preview) {
      this.bindZoomableMirrorSurface(preview, true);
    }
    const videoPad = document.getElementById('mirrorVideoZoomPad');
    if (videoPad) {
      this.bindZoomableMirrorSurface(videoPad, false);
    }
    this.syncCastZoomDomVisuals();
    const activeThumb = document.querySelector('#mirrorAlbumStrip .mirror-album-thumb.active') as HTMLElement | null;
    if (activeThumb && typeof activeThumb.scrollIntoView === 'function') {
      try {
        activeThumb.scrollIntoView({ behavior: 'smooth', inline: 'center', block: 'nearest' });
      } catch {
        // Ignore on headless jsdom / older WebViews
      }
    }
  }

  private renderMirrorAlbumStripHtml(
    localAlbum: LocalCastAlbumState | null,
    tvItems: Array<{ id: string; kind: string; title: string; index: number }>,
    activeIdx: number
  ): string {
    const useLocal = Boolean(localAlbum && localAlbum.items.length > 1);
    const total = useLocal ? localAlbum!.items.length : tvItems.length;
    if (total <= 1) return '';

    const thumbsHtml = useLocal
      ? localAlbum!.items
          .map((item, i) => {
            const isActive = i === activeIdx;
            const inner =
              item.kind === 'photo' && item.previewUrl
                ? `<img src="${dynEsc(item.previewUrl)}" alt="${dynEsc(item.name)}" loading="lazy" />`
                : `${DYN_ICONS.film}<span class="mirror-album-thumb-badge">V</span>`;
            const syncDot = !item.uploaded && !item.failed ? '<span class="mirror-album-thumb-sync" aria-hidden="true"></span>' : '';
            return `
              <button type="button" class="mirror-album-thumb${isActive ? ' active' : ''}"
                onclick="jumpToCastAlbumIndex(${i})" aria-label="${dynEsc(item.name || `Item ${i + 1}`)}">
                ${inner}
                ${syncDot}
              </button>
            `;
          })
          .join('')
      : tvItems
          .map((item, i) => {
            const isActive = i === activeIdx;
            const icon = item.kind === 'video' ? DYN_ICONS.film : DYN_ICONS.camera;
            return `
              <button type="button" class="mirror-album-thumb${isActive ? ' active' : ''}"
                onclick="jumpToCastAlbumIndex(${i})" aria-label="${dynEsc(item.title || `Item ${i + 1}`)}">
                ${icon}
                <span class="mirror-album-thumb-badge">${i + 1}</span>
              </button>
            `;
          })
          .join('');

    return `<div id="mirrorAlbumStrip" class="mirror-album-strip" role="listbox" aria-label="Cast album items">${thumbsHtml}</div>`;
  }

  private renderMirrorDynamicHtml(kind: DynamicContextKind): string {
    const st = this.bridge.getMirrorStatus();
    const tvName = st?.tvName || this.bridge.getStatus()?.tvName || 'SoarTV';
    const isNativeMirror = Boolean(this.bridge.isNativeScreenMirrorSupported?.());
    const nativeRunning = Boolean(this.bridge.isNativeMirrorRunning?.());
    const privacyGranted = Boolean(this.bridge.isNotificationPrivacyGranted?.());
    const localAlbum = this.bridge.getLocalCastAlbumState?.() || null;
    const session = st?.session;
    const tvMirrorActive = kind === 'mirror_active' || Boolean(session?.active && session?.mode !== 'idle');
    const hasLocalAlbumLive = Boolean(localAlbum && localAlbum.items.length > 0 && !nativeRunning);
    const mode =
      session?.mode && session.mode !== 'idle' && session.mode !== 'waiting'
        ? session.mode
        : nativeRunning
          ? 'screen'
          : hasLocalAlbumLive
            ? localAlbum!.items[Math.max(0, localAlbum!.currentIndex)]?.kind || 'photo'
            : 'idle';
    const isLive = nativeRunning || hasLocalAlbumLive || (tvMirrorActive && mode !== 'waiting');
    const isIos =
      typeof navigator !== 'undefined' &&
      (/iPad|iPhone|iPod/i.test(navigator.userAgent || '') ||
        (navigator.platform === 'MacIntel' && (navigator.maxTouchPoints || 0) > 1));
    const quality = this.bridge.getMirrorQuality?.() || '1080p';
    const audioOn = this.bridge.getMirrorAudioEnabled?.() !== false;

    const qualityShort = quality === 'smooth' ? '30fps' : quality;

    // =========================================================================
    // ACTIVE PHOTO / VIDEO / MULTI-PHOTO ALBUM CASTING STUDIO UI
    // =========================================================================
    if (isLive && (mode === 'photo' || mode === 'video')) {
      const tvAlbumItems = Array.isArray(session?.albumItems) ? session!.albumItems! : [];
      const totalItems = Math.max(
        localAlbum?.totalCount || 0,
        session?.albumTotal || 0,
        tvAlbumItems.length,
        1
      );
      const rawIdx =
        localAlbum && localAlbum.items.length > 0
          ? localAlbum.currentIndex
          : typeof session?.albumIndex === 'number' && session.albumIndex >= 0
            ? session.albumIndex
            : 0;
      const activeIdx = Math.max(0, Math.min(totalItems - 1, rawIdx));
      const localItem = localAlbum && localAlbum.items[activeIdx] ? localAlbum.items[activeIdx] : null;
      const displayTitle = localItem?.name || session?.mediaTitle || (mode === 'photo' ? 'Cast Photo' : 'Cast Video');
      const isAlbum = totalItems > 1;
      const syncingRemaining =
        localAlbum && localAlbum.totalCount > localAlbum.uploadedCount
          ? localAlbum.totalCount - localAlbum.uploadedCount
          : 0;
      const cardTitle = isAlbum ? `Cast Album · ${activeIdx + 1} / ${totalItems}` : mode === 'photo' ? 'Photo on TV' : 'Video on TV';
      const cardMeta = syncingRemaining > 0
        ? `Syncing ${localAlbum!.uploadedCount}/${localAlbum!.totalCount}`
        : localAlbum?.slideshowActive
          ? 'Slideshow'
          : mode === 'video'
            ? session?.mediaPaused
              ? 'Paused'
              : 'Playing'
            : tvName;
      const stripHtml = this.renderMirrorAlbumStripHtml(localAlbum, tvAlbumItems, activeIdx);
      const rotDeg = session?.photoRotationDeg || 0;
      const itemZoomKey = `${mode}|${activeIdx}|${displayTitle}|${rotDeg}`;
      if (itemZoomKey !== this.castZoomMediaKey) {
        this.castZoomMediaKey = itemZoomKey;
        this.castZoom = { scale: 1, panX: 0, panY: 0 };
      }
      const isZoomed = this.castZoom.scale > 1.02;
      const uploadingPillHtml = localItem?.uploading
        ? '<div class="mirror-stage-uploading">Sending to TV...</div>'
        : localItem?.failed
          ? '<div class="mirror-stage-uploading is-error">Upload failed — tap item to retry</div>'
          : '';

      let mediaBodyHtml = '';
      if (mode === 'photo') {
        const previewVisual =
          localItem?.kind === 'photo' && localItem.previewUrl
            ? `<img id="mirrorStageImg" class="mirror-stage-img" data-rot="${rotDeg}" src="${dynEsc(localItem.previewUrl)}" alt="${dynEsc(displayTitle)}" style="transform:translate3d(${(this.castZoom.panX * 100).toFixed(2)}%, ${(this.castZoom.panY * 100).toFixed(2)}%, 0) scale(${this.castZoom.scale.toFixed(3)}) rotate(${rotDeg}deg);" />`
            : `<div class="mirror-stage-placeholder">${DYN_ICONS.camera}<span>Showing in 4K on ${dynEsc(tvName)} · Pinch to zoom</span></div>`;

        const stageNavHtml = isAlbum
          ? `
            <button type="button" class="mirror-stage-nav prev" onclick="navigateCastAlbum(-1)" aria-label="Previous photo">${DYN_ICONS.chevronLeft}</button>
            <button type="button" class="mirror-stage-nav next" onclick="navigateCastAlbum(1)" aria-label="Next photo">${DYN_ICONS.chevronRight}</button>
          `
          : '';

        const controlsHtml = isAlbum
          ? `
            <div class="mirror-cast-controls">
              <button type="button" class="btn" onclick="navigateCastAlbum(-1)" aria-label="Previous">${DYN_ICONS.chevronLeft}<span>Prev</span></button>
              <button type="button" class="btn${localAlbum?.slideshowActive ? ' pill-focus' : ''}" onclick="toggleCastSlideshow()" aria-label="Slideshow">
                ${localAlbum?.slideshowActive ? DYN_ICONS.pauseSm : DYN_ICONS.playSm}<span>${localAlbum?.slideshowActive ? 'Pause' : 'Auto'}</span>
              </button>
              <button type="button" class="btn" onclick="triggerMirrorAction('rotate')" aria-label="Rotate">${DYN_ICONS.rotateCw}<span>Rotate</span></button>
              <button type="button" class="btn" onclick="navigateCastAlbum(1)" aria-label="Next"><span>Next</span>${DYN_ICONS.chevronRight}</button>
            </div>
          `
          : `
            <div class="input-row">
              <button type="button" class="btn" style="flex:1;" onclick="triggerMirrorAction('rotate')">${DYN_ICONS.rotateCw}<span>Rotate 90°</span></button>
              <button type="button" class="btn" style="flex:1;" onclick="document.getElementById('mirrorMediaAppendInput')?.click()">${DYN_ICONS.plus}<span>Add Photos</span></button>
            </div>
          `;

        mediaBodyHtml = `
          <div id="mirrorMediaStagePreview" class="mirror-stage-preview">
            ${previewVisual}
            ${uploadingPillHtml}
            <button id="mirrorZoomBadge" type="button" class="mirror-zoom-pill${isZoomed ? ' is-zoomed' : ''}" onclick="dynResetCastZoom()" aria-label="Reset zoom">${isZoomed ? `${this.castZoom.scale.toFixed(1)}x · Reset` : '1.0x'}</button>
            ${stageNavHtml}
            <div class="mirror-stage-caption">
              <span class="mirror-stage-name">${dynEsc(displayTitle)}</span>
              <span class="mirror-stage-hint">${isAlbum ? 'Pinch · Swipe' : 'Pinch to zoom'}</span>
            </div>
          </div>
          <div class="mirror-zoom-bar">
            <button type="button" class="btn btn-chip" onclick="dynStepCastZoom(-0.5)" aria-label="Zoom out">${DYN_ICONS.volDown}<span>Zoom -</span></button>
            <button type="button" class="btn btn-chip" onclick="dynResetCastZoom()" aria-label="Reset zoom"><span>Fit</span></button>
            <button type="button" class="btn btn-chip" onclick="dynStepCastZoom(0.5)" aria-label="Zoom in">${DYN_ICONS.volUp}<span>Zoom +</span></button>
          </div>
          ${stripHtml}
          ${controlsHtml}
        `;
      } else {
        const paused = Boolean(session?.mediaPaused);
        const posMs = Math.max(0, Number(session?.mediaPositionMs || 0));
        const durMs = Math.max(0, Number(session?.mediaDurationMs || 0));
        const timelineHtml =
          durMs > 0
            ? `
              <div class="dyn-progress-wrap" style="margin-bottom:10px;">
                <input type="range" class="dyn-seek-slider" min="0" max="${Math.floor(durMs)}"
                  value="${Math.min(Math.floor(durMs), Math.floor(posMs))}"
                  onpointerdown="dynSeekStart()" onpointerup="dynSeekEnd()" onpointercancel="dynSeekEnd()"
                  onchange="seekCastVideoToMs(Number(this.value))" aria-label="Cast video position" />
                <div class="dyn-time-row">
                  <span>${formatMediaClock(posMs)}</span>
                  <span>-${formatMediaClock(Math.max(0, durMs - posMs))}</span>
                </div>
              </div>
            `
            : '';

        mediaBodyHtml = `
          <div class="mirror-cast-video-head">
            <div class="mirror-cast-video-badge">${DYN_ICONS.film}</div>
            <div class="mirror-cast-video-copy">
              <div class="mirror-cast-video-title">${dynEsc(displayTitle)}</div>
              <div class="mirror-cast-video-sub">${localItem?.uploading ? `Uploading to ${dynEsc(tvName)}...` : `${paused ? 'Paused' : 'Playing'} on ${dynEsc(tvName)}`}</div>
            </div>
          </div>
          ${timelineHtml}
          <div id="mirrorVideoZoomPad" class="mirror-video-zoom-pad">
            ${uploadingPillHtml}
            <button id="mirrorZoomBadge" type="button" class="mirror-zoom-pill${isZoomed ? ' is-zoomed' : ''}" onclick="dynResetCastZoom()" aria-label="Reset video zoom">${isZoomed ? `${this.castZoom.scale.toFixed(1)}x · Reset` : '1.0x'}</button>
            <div id="mirrorVideoZoomLabel" class="mirror-video-zoom-label">${isZoomed ? `Zoom ${this.castZoom.scale.toFixed(1)}x · Drag to pan · Double-tap to reset` : 'Pinch to zoom video · Double-tap for 2.5x'}</div>
          </div>
          <div class="mirror-zoom-bar">
            <button type="button" class="btn btn-chip" onclick="dynStepCastZoom(-0.5)" aria-label="Zoom out">${DYN_ICONS.volDown}<span>Zoom -</span></button>
            <button type="button" class="btn btn-chip" onclick="dynResetCastZoom()" aria-label="Reset zoom"><span>Fit</span></button>
            <button type="button" class="btn btn-chip" onclick="dynStepCastZoom(0.5)" aria-label="Zoom in">${DYN_ICONS.volUp}<span>Zoom +</span></button>
          </div>
          <div class="dyn-transport-row" style="margin-bottom:10px;">
            ${
              isAlbum
                ? `<button type="button" class="dyn-transport-orb lg-sm" onclick="navigateCastAlbum(-1)" aria-label="Previous item">${DYN_ICONS.prev}</button>`
                : `<button type="button" class="dyn-transport-orb lg-sm" onclick="triggerMirrorAction('rewind')" aria-label="Rewind 10 seconds">${DYN_ICONS.rewind}</button>`
            }
            <button type="button" class="dyn-transport-primary" onclick="triggerMirrorAction('play_pause')" aria-label="${paused ? 'Play' : 'Pause'}">
              ${paused ? DYN_ICONS.play : DYN_ICONS.pause}
            </button>
            ${
              isAlbum
                ? `<button type="button" class="dyn-transport-orb lg-sm" onclick="navigateCastAlbum(1)" aria-label="Next item">${DYN_ICONS.next}</button>`
                : `<button type="button" class="dyn-transport-orb lg-sm" onclick="triggerMirrorAction('fast_forward')" aria-label="Forward 10 seconds">${DYN_ICONS.forward}</button>`
            }
          </div>
          <div class="input-row" style="margin-bottom:10px;">
            <button type="button" class="btn btn-chip" style="flex:1;" onclick="sendKey('vol_down')" aria-label="TV Volume Down">${DYN_ICONS.volDown}<span>Vol -</span></button>
            <button type="button" class="btn btn-chip" style="flex:1;" onclick="sendKey('mute')" aria-label="TV Mute">${DYN_ICONS.mute}<span>Mute</span></button>
            <button type="button" class="btn btn-chip" style="flex:1;" onclick="sendKey('vol_up')" aria-label="TV Volume Up">${DYN_ICONS.volUp}<span>Vol +</span></button>
          </div>
          ${stripHtml}
        `;
      }

      return `
        <div class="dyn-stack">
          <div class="dyn-card lg">
            <div class="dyn-card-head">
              <span class="dyn-card-label">${dynEsc(cardTitle)}</span>
              <span class="dyn-card-meta">${dynEsc(cardMeta)}</span>
            </div>
            ${mediaBodyHtml}
          </div>
          <input id="mirrorMediaFileInput" type="file" accept="image/*,video/*" multiple style="display:none;" onchange="uploadMirrorMediaFile(this, false)" />
          <input id="mirrorMediaAppendInput" type="file" accept="image/*,video/*" multiple style="display:none;" onchange="uploadMirrorMediaFile(this, true)" />
          <div class="input-row">
            <button type="button" class="btn lg-sm" style="flex:1;" onclick="document.getElementById('mirrorMediaAppendInput')?.click()">
              ${DYN_ICONS.plus}<span>Add Media</span>
            </button>
            <button type="button" class="btn btn-danger lg-sm" style="flex:1;" onclick="stopPhoneMirroring()">
              <span>Stop Casting</span>
            </button>
          </div>
        </div>
      `;
    }

    const statusLabel = isLive ? 'Live' : tvName;

    let heroActionsHtml = '';
    if (isNativeMirror) {
      heroActionsHtml = `
        <button type="button" class="btn ${isLive ? 'btn-danger' : 'pill-focus'} mirror-hero-btn"
          onclick="${isLive ? 'stopPhoneMirroring()' : 'startAndroidScreenMirror()'}">
          <span>${isLive ? 'Stop Mirroring' : 'Mirror Screen'}</span>
        </button>
        ${
          isLive
            ? `
              <div class="input-row" style="margin-top:10px;">
                <button type="button" class="btn btn-chip" style="flex:1;" onclick="sendKey('vol_down')" aria-label="TV Volume Down">${DYN_ICONS.volDown}<span>Vol -</span></button>
                <button type="button" class="btn btn-chip" style="flex:1;" onclick="sendKey('mute')" aria-label="TV Mute">${DYN_ICONS.mute}<span>Mute</span></button>
                <button type="button" class="btn btn-chip" style="flex:1;" onclick="sendKey('vol_up')" aria-label="TV Volume Up">${DYN_ICONS.volUp}<span>Vol +</span></button>
              </div>
            `
            : `
              <div class="input-row" style="margin-top:10px;">
                <button type="button" class="btn btn-chip" style="flex:1;" onclick="toggleMirrorAudio()">Audio: ${audioOn ? 'TV Only' : 'Off'}</button>
                <button type="button" class="btn btn-chip" style="flex:1;" onclick="cycleMirrorQuality()">Quality: ${dynEsc(qualityShort)}</button>
              </div>
            `
        }
        ${
          !privacyGranted
            ? `
              <div style="display:flex; align-items:center; justify-content:space-between; gap:8px; margin-top:10px; padding-top:10px; border-top:1px solid var(--hairline);">
                <span class="tv-row-sub" style="margin:0;">Mute &amp; hide messages while mirroring</span>
                <button type="button" class="btn btn-chip" style="flex-shrink:0;" onclick="openNotificationPrivacySettings()">Allow</button>
              </div>
            `
            : ''
        }
      `;
    } else if (isIos) {
      heroActionsHtml = `
        <button type="button" class="btn pill-focus mirror-hero-btn"
          onclick="triggerMirrorAction('${st?.airPlayAvailable ? 'launch_airplay' : 'install_airplay'}')">
          <span>${st?.airPlayAvailable ? 'Activate AirPlay' : 'Install AirPlay on TV'}</span>
        </button>
      `;
    } else {
      heroActionsHtml = `
        <div class="input-row">
          <button type="button" class="btn pill-focus" style="flex:1;" onclick="triggerMirrorAction('open_waiting')">TV QR Screen</button>
          <a class="btn" style="flex:1; text-align:center; text-decoration:none;" href="/SoarTV-Remote.apk">Android APK</a>
        </div>
      `;
    }

    return `
      <div class="dyn-stack">
        <div class="dyn-card lg">
          <div class="dyn-card-head">
            <span class="dyn-card-label">Screen Mirroring</span>
            <span class="dyn-card-meta">${dynEsc(statusLabel)}</span>
          </div>
          ${heroActionsHtml}
        </div>
        <input id="mirrorMediaFileInput" type="file" accept="image/*,video/*" multiple style="display:none;" onchange="uploadMirrorMediaFile(this, false)" />
        <div class="input-row">
          <button type="button" class="btn lg-sm" style="flex:1;" onclick="document.getElementById('mirrorMediaFileInput')?.click()">
            ${DYN_ICONS.images}<span>Photos / Videos</span>
          </button>
          <button type="button" class="btn lg-sm" style="flex:1;" onclick="openMirrorOptionsSheet()">
            ${DYN_ICONS.more}<span>More</span>
          </button>
        </div>
      </div>
    `;
  }

  /** Renders Mirror & Cast options (Cast Link, Privacy DND, Quality, Audio, AirPlay, System Cast, TV QR) inside `#sheet-mirror-options`. */
  public renderMirrorOptionsSheetBody(): void {
    const body = document.getElementById('mirrorOptionsSheetBody');
    if (!body) return;
    const st = this.bridge.getMirrorStatus();
    const isNativeMirror = Boolean(this.bridge.isNativeScreenMirrorSupported?.());
    const privacyGranted = Boolean(this.bridge.isNotificationPrivacyGranted?.());
    const quality = this.bridge.getMirrorQuality?.() || '1080p';
    const audioOn = this.bridge.getMirrorAudioEnabled?.() !== false;
    const tvName = st?.tvName || this.bridge.getStatus()?.tvName || 'SoarTV';

    body.innerHTML = `
      <div class="tv-row">
        <div class="tv-row-title" style="margin-bottom:8px;">Cast Link to ${dynEsc(tvName)}</div>
        <div class="input-row">
          <input id="castUrlInput" class="text-input" type="url" inputmode="url" placeholder="Paste YouTube or video URL..." style="flex:1;" />
          <button type="button" class="btn pill-focus btn-chip" onclick="castToTv(); closeSheet('mirror-options');">Open</button>
        </div>
      </div>
      ${
        isNativeMirror
          ? `
            <div class="tv-row">
              <div class="tv-row-head">
                <div>
                  <div class="tv-row-title">Hide Messages While Mirroring</div>
                  <div class="tv-row-sub">${privacyGranted ? 'Active · Calls allowed, messages muted &amp; hidden' : 'Tap Allow to mute &amp; censor WhatsApp/SMS'}</div>
                </div>
                <button type="button" class="btn ${privacyGranted ? '' : 'pill-focus'} btn-chip" onclick="openNotificationPrivacySettings()">${privacyGranted ? 'Settings' : 'Allow'}</button>
              </div>
            </div>
            <div class="tv-row">
              <div class="tv-row-head">
                <div>
                  <div class="tv-row-title">Mirroring Quality</div>
                  <div class="tv-row-sub">${dynEsc(quality === 'smooth' ? '720p · 30fps' : quality === '720p' ? '720p · 60fps' : '1080p · 60fps')}</div>
                </div>
                <button type="button" class="btn btn-chip" onclick="cycleMirrorQuality()">Switch</button>
              </div>
            </div>
            <div class="tv-row">
              <div class="tv-row-head">
                <div>
                  <div class="tv-row-title">TV-Only Audio</div>
                  <div class="tv-row-sub">${audioOn ? 'Mutes phone speakers and plays audio on TV' : 'Video only (audio stays on phone)'}</div>
                </div>
                <button type="button" class="btn ${audioOn ? 'pill-focus' : ''} btn-chip" onclick="toggleMirrorAudio()">${audioOn ? 'On' : 'Off'}</button>
              </div>
            </div>
          `
          : ''
      }
      <div class="tv-row">
        <div class="tv-row-head">
          <div>
            <div class="tv-row-title">iPhone &amp; Mac AirPlay</div>
            <div class="tv-row-sub">${st?.airPlayAvailable ? `Ready: ${dynEsc(st.airPlayAppName)}` : 'Install free AirPlay Receiver on TV'}</div>
          </div>
          <button type="button" class="btn btn-chip" onclick="triggerMirrorAction('${st?.airPlayAvailable ? 'launch_airplay' : 'install_airplay'}'); closeSheet('mirror-options');">${st?.airPlayAvailable ? 'Launch' : 'Install'}</button>
        </div>
      </div>
      <div class="input-row">
        <button type="button" class="btn" style="flex:1;" onclick="triggerMirrorAction('open_waiting'); closeSheet('mirror-options');">Show TV QR</button>
        ${
          isNativeMirror
            ? `<button type="button" class="btn" style="flex:1;" onclick="openPhoneCastSettings(); closeSheet('mirror-options');">System Cast</button>`
            : `<button type="button" class="btn" style="flex:1;" onclick="triggerMirrorAction('open_cast_settings'); closeSheet('mirror-options');">TV Cast</button>`
        }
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
        <div class="dyn-now-sub">Switch screens on TV or use the tabs below — this view updates automatically.</div>
        <div class="input-row" style="margin-top:12px;">
          <button type="button" class="btn pill-focus" style="flex:1;" onclick="selectUnifiedDockTab('home')">${DYN_ICONS.home}<span>TV Home</span></button>
          <button type="button" class="btn" style="flex:1;" onclick="toggleRemoteDynamicSearch()">${DYN_ICONS.search}<span>Quick Search</span></button>
        </div>
        <div class="input-row" style="margin-top:8px;">
          <button type="button" class="btn" style="flex:1;" onclick="dynCaptureScreenshot()">${DYN_ICONS.camera}<span>Screenshot</span></button>
        </div>
      </div>
    `;
  }
}

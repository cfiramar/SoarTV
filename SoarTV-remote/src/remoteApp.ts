import {
  AdminInviteResponse,
  AuthConfigResponse,
  BackButtonSide,
  GamingStatus,
  HouseholdDirectoryCreds,
  HouseholdTvDevice,
  InstallPlatform,
  LocalCastAlbumItem,
  LocalCastAlbumState,
  PairedDeviceInfo,
  PhoneMirrorRemoteAction,
  PhoneMirrorStatusResponse,
  RealtimeTvRemoteBridge,
  RemoteApkVersionInfo,
  RemoteForbiddenError,
  RemoteKeyName,
  RemoteRole,
  RemoteUnauthorizedError,
  SmartHomeDevice,
  SmartHomeRoutineId,
  TvActiveModal,
  TvFocusedInput,
  TvInputKind,
  TvRemoteService,
  TvStatus,
  applyCustomTvNames,
  applyEmailDomainSuggestion,
  buildInviteShareText,
  buildTvInputSyncSignature,
  classifyRemoteInputContext,
  compareRemoteApkVersions,
  computeKeyboardOffsetPx,
  detectInstallPlatform,
  extractInitialQrPairUrl,
  filterRemovedHouseholdTvs,
  formatFocusedInputCue,
  formatPairingSheetCopy,
  getThemeColorMeta,
  isIosStandaloneWebApp,
  mergeHouseholdTvLists,
  normalizeMacAddress,
  pickBestDeviceNickname,
  removeHouseholdTvFromList,
  renameHouseholdTvInList,
  resolveBackButtonSide,
  resolveLiveMirrorDecision,
  resolveLivePollIntervalMs,
  resolveMirroredModalVisibility,
  resolveNextAlbumIndex,
  resolveNextTvInCycle,
  resolveOfflineReconnectAction,
  resolvePrimarySubmitButtonState,
  resolveRemoteInputAttrs,
  resolveTvInputSyncDecision,
  sanitizeTvDisplayName,
  shouldShowEmailDomainChips,
  shouldShowPairingOnOffline,
  sortHouseholdTvsStable,
} from './services/TvRemoteService';
import { OkIdleHintSession, OkPadGestureController, OkPadVisualState } from './services/OkPadGestureController';
import {
  UnifiedDockTabId,
  resolveUnifiedDockTabs,
  shouldDismissSheetSwipe,
} from './services/DynamicContextResolver';
import { DynamicHostBridge, DynamicTabController } from './dynamic/DynamicTabController';

interface SoarTvNativeBridgeInterface {
  discoverTv?(hintUrl: string): string;
  discoverAllTvsOnLan?(): string;
  sendWakeOnLan?(macAddress: string): boolean;
  sendWakeOnLanToHost?(macAddress: string, tvHostIp: string): boolean;
  getLocalAppIconDataUri?(tvPkg: string, appLabel: string): string;
  startNativeTvDiscovery?(hintUrl: string): void;
  setSystemBarTheme?(dark: boolean): void;
  openNativeQrScanner?(): void;
  closeNativeQrScanner?(): void;
  openExternalUrl?(url: string): void;
  setPreferredTvUrl?(url: string): void;
  getInstalledRemoteVersion?(): string;
  installRemoteApkUpdate?(apkUrl: string): boolean;
  getDeviceName?(): string;
  saveScreenshotToGallery?(base64Png: string, filename: string): string;
  shareSavedScreenshot?(uri: string): void;
  isNativeScreenMirrorSupported?(): boolean;
  getNativeMirrorState?(): string;
  startNativeScreenMirror?(
    tvHost: string,
    tcpPort: number,
    sessionToken: string,
    tvName: string,
    quality: string,
    includeAudio: boolean
  ): void;
  startNativeScreenMirrorWithAuth?(
    tvBaseUrl: string,
    authToken: string,
    tvName: string,
    quality: string,
    includeAudio: boolean,
    deviceName: string
  ): void;
  stopNativeScreenMirror?(): void;
  isNotificationPrivacyGranted?(): boolean;
  openNotificationPrivacySettings?(): void;
  openAndroidCastSettings?(): void;
  isBiometricAvailable(): boolean;
  hasSavedPcUnlockPin(): boolean;
  enrollPcUnlockPin(pin: string): void;
  authenticatePcUnlock(): void;
  clearSavedPcUnlockPin(): void;
}

interface BarcodeDetectorLike {
  detect(source: ImageBitmapSource): Promise<Array<{ rawValue?: string }>>;
}

declare global {
  interface Window {
    SoarTvNative?: SoarTvNativeBridgeInterface;
    SoarTvNativeRemote?: SoarTvNativeBridgeInterface;
    BarcodeDetector?: new (opts?: { formats?: string[] }) => BarcodeDetectorLike;
    SpeechRecognition?: new () => SpeechRecognitionLike;
    webkitSpeechRecognition?: new () => SpeechRecognitionLike;
    __toastTimer?: ReturnType<typeof setTimeout>;
    onSoarTvGoogleAuthCallback?: (accessToken: string) => void;
    onSoarTvDiscovered?: (baseUrl: string) => void;
    onSoarTvQrScanned?: (rawUri: string) => void;
    onSoarTvNativeQrDetected?: () => void;
    onSoarTvNativeQrClosed?: (reason: string) => void;
    onBiometricEnrollResult?: (ok: boolean, errorMessage: string) => void;
    onBiometricPcPinReady?: (pin: string) => void;
    onBiometricPcPinError?: (errorMessage: string) => void;
    onRemoteApkUpdateState?: (state: string, message: string) => void;
    onSoarTvMirrorState?: (state: string, message: string, tvName: string) => void;
    [key: string]: unknown;
  }
}

interface SpeechRecognitionLike {
  lang: string;
  interimResults: boolean;
  onresult: ((ev: { results: ArrayLike<ArrayLike<{ transcript: string }>> }) => void) | null;
  onerror: (() => void) | null;
  onend: (() => void) | null;
  start(): void;
}

const STORAGE_BASE_URL = 'soartv_base_url';
const STORAGE_TOKEN = 'soartv_remote_token';
const STORAGE_TV_TOKENS = 'soartv_tv_tokens';
const STORAGE_SMARTHOME_CACHE = 'soartv_smarthome_cache';
const STORAGE_ROLE = 'soartv_remote_role';
const STORAGE_CLIENT_ID = 'soartv_client_id';
const STORAGE_BACK_BTN_SIDE = 'soartv_back_btn_side';
const STORAGE_SUPABASE_URL = 'soartv_hh_supabase_url';
const STORAGE_SUPABASE_ANON = 'soartv_hh_supabase_anon';
const STORAGE_HOUSEHOLD_KEY = 'soartv_hh_key';
const STORAGE_ACTIVE_TV_ID = 'soartv_active_tv_id';
const STORAGE_KNOWN_TVS = 'soartv_known_tvs';
const STORAGE_TV_CUSTOM_NAMES = 'soartv_tv_custom_names';
const STORAGE_REMOVED_TV_IDS = 'soartv_removed_tv_ids';

const EYE_OPEN_SVG =
  '<path d="M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Z"/><circle cx="12" cy="12" r="3"/>';
const EYE_OFF_SVG =
  '<path d="M9.88 9.88a3 3 0 1 0 4.24 4.24"/><path d="M10.73 5.08A10.43 10.43 0 0 1 12 5c7 0 10 7 10 7a13.16 13.16 0 0 1-1.67 2.68"/><path d="M6.61 6.61A13.526 13.526 0 0 0 2 12s3 7 10 7a9.74 9.74 0 0 0 5.39-1.61"/><line x1="2" y1="2" x2="22" y2="22"/>';

const nativeBridge: SoarTvNativeBridgeInterface | undefined =
  typeof window !== 'undefined' ? window.SoarTvNative || window.SoarTvNativeRemote : undefined;

const IS_NATIVE_APK =
  typeof window !== 'undefined' &&
  (window.location.protocol === 'file:' ||
    window.location.hostname.toLowerCase() === TvRemoteService.NATIVE_REMOTE_HOST ||
    window.location.search.includes('native=1') ||
    Boolean(nativeBridge));

function readStorage(key: string): string {
  try {
    return (localStorage.getItem(key) || '').trim();
  } catch {
    return '';
  }
}

function writeStorage(key: string, val: string): void {
  try {
    if (val) {
      localStorage.setItem(key, val);
    } else {
      localStorage.removeItem(key);
    }
  } catch {
    // Ignore private-browsing storage restrictions
  }
}

function getOrCreateClientId(): string {
  let id = readStorage(STORAGE_CLIENT_ID);
  if (!id) {
    const rnd = Math.random().toString(36).slice(2, 10) + Date.now().toString(36);
    id = `cid_${rnd}`;
    writeStorage(STORAGE_CLIENT_ID, id);
  }
  return id;
}

function detectDeviceName(): string {
  const ua = typeof navigator !== 'undefined' ? navigator.userAgent || '' : '';
  let nativeName = '';
  if (nativeBridge && typeof nativeBridge.getDeviceName === 'function') {
    try {
      nativeName = nativeBridge.getDeviceName() || '';
    } catch {
      nativeName = '';
    }
  }
  return pickBestDeviceNickname(nativeName, ua, IS_NATIVE_APK);
}

let currentStatus: TvStatus | null = null;
let currentAuthConfig: AuthConfigResponse | null = null;
let currentRole: RemoteRole | '' = (readStorage(STORAGE_ROLE) as RemoteRole | '') || '';
let isPaired = false;
let isGuestExpiredState = false;
let activePairRequestId = '';
let pairPollTimer: ReturnType<typeof setInterval> | null = null;
let showHiddenGames = false;
let localThemeOverride: boolean | null = null;
let selectedSmartDeviceId = '';
let activeFocusedInput: TvFocusedInput | null = null;
let currentRemoteInputKind: TvInputKind = 'search';
let isRemotePasswordVisible = false;
let isComposingIme = false;
let lastAppliedInputAttrsSig = '';
let lastSyncedTvInputSig = '';
let isSearchInputDirty = false;
let fastInputPollTimer: ReturnType<typeof setInterval> | null = null;
let lastMirroredTvText = '';
let lastLocalEditAtMs = 0;
let liveMirrorTimer: ReturnType<typeof setTimeout> | null = null;
let liveMirrorInFlight = false;
let liveMirrorQueuedText: string | null = null;
let activeTvModal: TvActiveModal | null = null;
let dismissedTvModalId = '';
let lastRenderedTvModalSig = '';
let lastAutoWakeAtMs = 0;
let livePollIntervalActiveMs = 0;
let livePollInFlight = false;
let bootstrapInFlight = false;
let bootstrapQueuedSilent: boolean | null = null;
let bootstrapQueuedForce = false;
let tvSwitchSeq = 0;
let lastHouseholdTvsSig = '';
let suppressTvPillClickUntilMs = 0;
let cachedRemoteApkUpdateUrl = '';
let cachedRemoteApkUpdateReady = false;
let postWakeReconnectTimer: ReturnType<typeof setInterval> | null = null;
let lastKnownTvScreenOn: boolean | null = null;
let smartHomeLoadState: 'idle' | 'loading' | 'ready' | 'error' = 'idle';
let cachedSmartHomeDevices: SmartHomeDevice[] = [];
let cachedGamingStatus: GamingStatus | null = null;
let cachedMirrorStatus: PhoneMirrorStatusResponse | null = null;
let nativeMirrorRunning = false;
let mirrorQualityPref: '1080p' | '720p' | 'smooth' = '1080p';
let mirrorAudioPref = true;
let dynamicController: DynamicTabController | null = null;
let okPadController: OkPadGestureController | null = null;
const okIdleHintSession = new OkIdleHintSession();

function dismissOkIdleHintForSession(): void {
  if (!okIdleHintSession.markRemoteUsed()) return;
  document.getElementById('okPadShell')?.classList.add('is-idle-hint-done');
}

// Diff signatures to avoid wiping DOM innerHTML on unchanged 6-second polls (PERF-15)
let lastShelfSig = '';
let lastSmartHomeSig = '';
let lastMirrorSig = '';
let lastUsersSig = '';
let lastGamingSig = '';
let lastAdminDevicesSig = '';
let knownHouseholdTvs: HouseholdTvDevice[] = loadCachedHouseholdTvs();
let activeTvDeviceId = readStorage(STORAGE_ACTIVE_TV_ID);
let activeRealtimeBridge: RealtimeTvRemoteBridge | null = null;
let activeRealtimeTv: HouseholdTvDevice | null = null;
let editingTvDeviceId = '';
let confirmRemoveTvDeviceId = '';

interface SavedTvTokenEntry {
  token: string;
  role?: RemoteRole | '';
}

function readPerTvTokenMap(): Record<string, SavedTvTokenEntry> {
  try {
    const raw = readStorage(STORAGE_TV_TOKENS);
    if (!raw) return {};
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, SavedTvTokenEntry>) : {};
  } catch {
    return {};
  }
}

function savePerTvToken(
  deviceId: string,
  baseUrl: string,
  token: string,
  role?: RemoteRole | ''
): void {
  const cleanToken = (token || '').trim();
  if (!cleanToken) return;
  const map = readPerTvTokenMap();
  const entry: SavedTvTokenEntry = { token: cleanToken, role: role || '' };
  if (deviceId && deviceId.trim()) {
    map[deviceId.trim()] = entry;
  }
  const cleanUrl = TvRemoteService.normalizeBaseUrl(baseUrl || '');
  if (cleanUrl) {
    map[cleanUrl] = entry;
  }
  try {
    writeStorage(STORAGE_TV_TOKENS, JSON.stringify(map));
  } catch {
    // Ignore quota errors
  }
}

function getSavedTokenForTv(deviceId: string, baseUrl: string): SavedTvTokenEntry | null {
  const map = readPerTvTokenMap();
  if (deviceId && map[deviceId.trim()]?.token) {
    return map[deviceId.trim()];
  }
  const cleanUrl = TvRemoteService.normalizeBaseUrl(baseUrl || '');
  if (cleanUrl && map[cleanUrl]?.token) {
    return map[cleanUrl];
  }
  return null;
}

function deletePerTvToken(deviceId: string, baseUrl: string): void {
  const map = readPerTvTokenMap();
  let changed = false;
  const cleanId = (deviceId || '').trim();
  const cleanUrl = TvRemoteService.normalizeBaseUrl(baseUrl || '');
  if (cleanId && map[cleanId]) {
    delete map[cleanId];
    changed = true;
  }
  if (cleanUrl && map[cleanUrl]) {
    delete map[cleanUrl];
    changed = true;
  }
  if (changed) {
    try {
      writeStorage(STORAGE_TV_TOKENS, Object.keys(map).length > 0 ? JSON.stringify(map) : '');
    } catch {
      // Ignore storage errors
    }
  }
}

function getActiveSmartHomeCacheKey(): string {
  return (activeTvDeviceId || remoteService.getBaseUrl() || 'default').trim();
}

function loadCachedSmartHomeDevices(tvKey: string): SmartHomeDevice[] {
  try {
    const raw = readStorage(STORAGE_SMARTHOME_CACHE);
    if (!raw) return [];
    const parsed = JSON.parse(raw) as Record<string, SmartHomeDevice[]>;
    const list = parsed && typeof parsed === 'object' ? parsed[tvKey] : null;
    return Array.isArray(list) ? list : [];
  } catch {
    return [];
  }
}

function saveCachedSmartHomeDevices(tvKey: string, devices: SmartHomeDevice[]): void {
  if (!tvKey) return;
  try {
    const raw = readStorage(STORAGE_SMARTHOME_CACHE);
    const parsed = raw ? (JSON.parse(raw) as Record<string, SmartHomeDevice[]>) : {};
    const next = parsed && typeof parsed === 'object' ? parsed : {};
    next[tvKey] = devices;
    writeStorage(STORAGE_SMARTHOME_CACHE, JSON.stringify(next));
  } catch {
    // Ignore quota errors
  }
}

function deleteCachedSmartHomeDevices(deviceId: string, baseUrl: string): void {
  try {
    const raw = readStorage(STORAGE_SMARTHOME_CACHE);
    if (!raw) return;
    const parsed = JSON.parse(raw) as Record<string, SmartHomeDevice[]>;
    if (!parsed || typeof parsed !== 'object') return;
    let changed = false;
    const cleanId = (deviceId || '').trim();
    const cleanUrl = TvRemoteService.normalizeBaseUrl(baseUrl || '');
    if (cleanId && cleanId in parsed) {
      delete parsed[cleanId];
      changed = true;
    }
    if (cleanUrl && cleanUrl in parsed) {
      delete parsed[cleanUrl];
      changed = true;
    }
    if (changed) {
      writeStorage(STORAGE_SMARTHOME_CACHE, Object.keys(parsed).length > 0 ? JSON.stringify(parsed) : '');
    }
  } catch {
    // Ignore storage errors
  }
}

function readCustomTvNames(): Record<string, string> {
  try {
    const raw = readStorage(STORAGE_TV_CUSTOM_NAMES);
    if (!raw) return {};
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, string>) : {};
  } catch {
    return {};
  }
}

function saveCustomTvName(deviceId: string, lanIp: string, newName: string): void {
  const cleanName = sanitizeTvDisplayName(newName);
  if (!cleanName) return;
  const map = readCustomTvNames();
  if (deviceId && deviceId.trim()) {
    map[deviceId.trim()] = cleanName;
  }
  if (lanIp && lanIp.trim()) {
    map[`lan:${lanIp.trim()}`] = cleanName;
  }
  try {
    writeStorage(STORAGE_TV_CUSTOM_NAMES, JSON.stringify(map));
  } catch {
    // Ignore quota errors
  }
}

function deleteCustomTvName(deviceId: string, lanIp: string): void {
  const map = readCustomTvNames();
  let changed = false;
  if (deviceId && deviceId.trim() && deviceId.trim() in map) {
    delete map[deviceId.trim()];
    changed = true;
  }
  if (lanIp && lanIp.trim() && `lan:${lanIp.trim()}` in map) {
    delete map[`lan:${lanIp.trim()}`];
    changed = true;
  }
  if (changed) {
    try {
      writeStorage(STORAGE_TV_CUSTOM_NAMES, Object.keys(map).length > 0 ? JSON.stringify(map) : '');
    } catch {
      // Ignore storage errors
    }
  }
}

function resolveCustomTvName(deviceId: string, lanIp: string, fallbackName: string): string {
  const map = readCustomTvNames();
  const byId = deviceId && deviceId.trim() ? sanitizeTvDisplayName(map[deviceId.trim()]) : '';
  const byIp = lanIp && lanIp.trim() ? sanitizeTvDisplayName(map[`lan:${lanIp.trim()}`]) : '';
  return byId || byIp || sanitizeTvDisplayName(fallbackName) || 'SoarTV';
}

function readRemovedTvIds(): string[] {
  try {
    const raw = readStorage(STORAGE_REMOVED_TV_IDS);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string' && x.trim().length > 0) : [];
  } catch {
    return [];
  }
}

function writeRemovedTvIds(ids: string[]): void {
  const uniq = Array.from(new Set(ids.map((x) => x.trim()).filter(Boolean)));
  try {
    writeStorage(STORAGE_REMOVED_TV_IDS, uniq.length > 0 ? JSON.stringify(uniq) : '');
  } catch {
    // Ignore storage errors
  }
}

function markTvRemoved(deviceId: string, lanIp: string): void {
  const cur = readRemovedTvIds();
  if (deviceId && deviceId.trim()) cur.push(deviceId.trim());
  if (lanIp && lanIp.trim()) cur.push(`lan:${lanIp.trim()}`);
  writeRemovedTvIds(cur);
}

function unmarkTvRemoved(deviceId: string, lanIp: string): void {
  const cur = readRemovedTvIds();
  if (cur.length === 0) return;
  const idClean = (deviceId || '').trim();
  const lanKey = lanIp && lanIp.trim() ? `lan:${lanIp.trim()}` : '';
  const next = cur.filter((k) => k !== idClean && (!lanKey || k !== lanKey));
  if (next.length !== cur.length) {
    writeRemovedTvIds(next);
  }
}

function clearRemovedTvIds(): void {
  writeStorage(STORAGE_REMOVED_TV_IDS, '');
}

function isTvMarkedRemoved(deviceId: string, lanIp: string): boolean {
  const removed = readRemovedTvIds();
  if (removed.length === 0) return false;
  const idClean = (deviceId || '').trim();
  const lanKey = lanIp && lanIp.trim() ? `lan:${lanIp.trim()}` : '';
  return (Boolean(idClean) && removed.includes(idClean)) || (Boolean(lanKey) && removed.includes(lanKey));
}

function extractLanIpFromBaseUrl(baseUrl: string): string {
  const m = (baseUrl || '').match(/^https?:\/\/([^:/]+)/i);
  return m && /^\d{1,3}(\.\d{1,3}){3}$/.test(m[1]) ? m[1] : '';
}

function updateActiveTvSubTextUi(friendlyName: string, extraHint: string = ''): void {
  const subEl = document.getElementById('tvSubText');
  if (!subEl) return;
  const cleanName = sanitizeTvDisplayName(friendlyName);
  const curBase = remoteService.getBaseUrl();
  if (activeRealtimeTv) {
    const sub = activeRealtimeTv.roomName || formatTvPlatformBadge(activeRealtimeTv);
    subEl.textContent = `${cleanName || activeRealtimeTv.deviceName} · ${sub} · Cloud Realtime`;
    return;
  }
  const ip = extractLanIpFromBaseUrl(curBase);
  if (cleanName && (ip || extraHint)) {
    subEl.textContent = `Controlling ${cleanName} · ${extraHint || ip}`;
  } else if (cleanName) {
    subEl.textContent = `Controlling ${cleanName}`;
  } else {
    subEl.textContent = 'Select, add, rename, or remove TVs';
  }
}

function updateActiveTvNameUi(friendlyName: string, modelHint: string = ''): void {
  const curIp = extractLanIpFromBaseUrl(remoteService.getBaseUrl());
  const rawName = (friendlyName || '').trim() || (modelHint || '').trim() || 'SoarTV';
  const cleanName = resolveCustomTvName(activeTvDeviceId, curIp, rawName);
  const pillEl = document.getElementById('tvPillName');
  if (pillEl) pillEl.textContent = cleanName;
  updateActiveTvSubTextUi(cleanName, curIp);
}

function updateTvPowerButtonUi(): void {
  const btn = document.getElementById('tvPowerBtn');
  if (!btn) return;
  const isStandby = lastKnownTvScreenOn === false;
  btn.classList.toggle('is-standby', isStandby);
  btn.classList.toggle('is-awake', !isStandby);
  const label = isStandby ? 'Turn TV On' : 'Turn TV Off';
  btn.setAttribute('title', label);
  btn.setAttribute('aria-label', label);
}

function getActiveTvMacAddress(): string {
  const fromStatus = normalizeMacAddress(currentStatus?.tvMac);
  if (fromStatus) return fromStatus;
  const fromCfg = normalizeMacAddress(currentAuthConfig?.tvMac);
  if (fromCfg) return fromCfg;
  const curBase = remoteService.getBaseUrl();
  const activeEntry = knownHouseholdTvs.find(
    (t) =>
      (activeTvDeviceId && t.deviceId === activeTvDeviceId) ||
      (Boolean(t.lanIp) && TvRemoteService.buildTvBaseUrl(t) === curBase)
  );
  return normalizeMacAddress(activeEntry?.macAddress);
}

function recordActiveTvInDirectory(opts: {
  deviceId?: string;
  tvName?: string;
  roomName?: string;
  platform?: string;
  brand?: string;
  model?: string;
  mdnsHost?: string;
  macAddress?: string;
}): void {
  const curBase = remoteService.getBaseUrl();
  const hostMatch = curBase.match(/^https?:\/\/([^:/]+)(?::(\d+))?/i);
  const lanIp = hostMatch && /^\d{1,3}(\.\d{1,3}){3}$/.test(hostMatch[1]) ? hostMatch[1] : '';
  const port = hostMatch && hostMatch[2] ? Number(hostMatch[2]) : 8484;
  const id = (opts.deviceId || activeTvDeviceId || (lanIp ? `lan:${lanIp}` : '')).trim();
  if (!id && !lanIp) return;
  if (isTvMarkedRemoved(id, lanIp)) return;
  const entry: HouseholdTvDevice = {
    deviceId: id || `lan:${lanIp}`,
    deviceName: resolveCustomTvName(id, lanIp, (opts.tvName || '').trim() || 'SoarTV'),
    roomName: (opts.roomName || '').trim(),
    platform: (opts.platform || 'android-tv').trim(),
    brand: (opts.brand || '').trim(),
    model: (opts.model || '').trim(),
    lanIp,
    remotePort: Number.isFinite(port) && port > 0 ? port : 8484,
    mdnsHost: (opts.mdnsHost || '').trim(),
    realtimeChannel: '',
    lastSeenAt: new Date().toISOString(),
    macAddress: normalizeMacAddress(opts.macAddress) || undefined,
  };
  saveCachedHouseholdTvs(applyCustomTvNames(mergeHouseholdTvLists(knownHouseholdTvs, [entry]), readCustomTvNames()));
}

function loadCachedHouseholdTvs(): HouseholdTvDevice[] {
  try {
    const raw = readStorage(STORAGE_KNOWN_TVS);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    const filtered = filterRemovedHouseholdTvs(parsed as HouseholdTvDevice[], readRemovedTvIds());
    return sortHouseholdTvsStable(applyCustomTvNames(filtered, readCustomTvNames()));
  } catch {
    return [];
  }
}

function saveCachedHouseholdTvs(list: HouseholdTvDevice[]): void {
  knownHouseholdTvs = sortHouseholdTvsStable(list);
  try {
    writeStorage(STORAGE_KNOWN_TVS, JSON.stringify(knownHouseholdTvs));
  } catch {
    // Ignore quota errors
  }
}

function getHouseholdDirectoryCreds(): HouseholdDirectoryCreds | null {
  if (currentRole !== 'ADMIN' && currentRole !== 'HOUSEHOLD') {
    return null;
  }
  const supabaseUrl = readStorage(STORAGE_SUPABASE_URL);
  const supabaseAnonKey = readStorage(STORAGE_SUPABASE_ANON);
  const householdKey = readStorage(STORAGE_HOUSEHOLD_KEY);
  if (!supabaseUrl || !supabaseAnonKey || !householdKey) {
    return null;
  }
  return { supabaseUrl, supabaseAnonKey, householdKey };
}

function persistHouseholdDirectoryCreds(cfg: AuthConfigResponse | null): void {
  if (!cfg) return;
  if (cfg.tvDeviceId) {
    activeTvDeviceId = cfg.tvDeviceId;
    writeStorage(STORAGE_ACTIVE_TV_ID, cfg.tvDeviceId);
  }
  if (cfg.role === 'ADMIN' || cfg.role === 'HOUSEHOLD') {
    if (cfg.supabaseUrl && cfg.supabaseAnonKey && cfg.householdKey) {
      writeStorage(STORAGE_SUPABASE_URL, cfg.supabaseUrl);
      writeStorage(STORAGE_SUPABASE_ANON, cfg.supabaseAnonKey);
      writeStorage(STORAGE_HOUSEHOLD_KEY, cfg.householdKey);
    }
  } else if (cfg.role === 'GUEST') {
    // Security boundary: Guest (30-day) remotes NEVER retain household cloud directory keys
    writeStorage(STORAGE_SUPABASE_ANON, '');
    writeStorage(STORAGE_HOUSEHOLD_KEY, '');
  }
}

function clearHouseholdDirectoryCreds(): void {
  writeStorage(STORAGE_SUPABASE_URL, '');
  writeStorage(STORAGE_SUPABASE_ANON, '');
  writeStorage(STORAGE_HOUSEHOLD_KEY, '');
}

function formatTvPlatformBadge(tv: HouseholdTvDevice): string {
  const plat = (tv.platform || '').toLowerCase();
  if (plat === 'lg-webos') return 'LG webOS';
  if (plat === 'samsung-tizen') return 'Samsung Tizen';
  return tv.brand ? tv.brand : 'Android TV';
}

function isHouseholdTvActive(tv: HouseholdTvDevice): boolean {
  const curBase = remoteService.getBaseUrl();
  return Boolean(
    (activeRealtimeTv && activeRealtimeTv.deviceId === tv.deviceId) ||
      (!activeRealtimeTv &&
        ((Boolean(activeTvDeviceId) && tv.deviceId === activeTvDeviceId) ||
          (Boolean(tv.lanIp) && TvRemoteService.buildTvBaseUrl(tv) === curBase)))
  );
}

function renderHouseholdTvSwitcher(): void {
  const section = document.getElementById('householdTvsSection');
  const listEl = document.getElementById('householdTvsList');
  const countLabelEl = document.getElementById('householdTvsCountLabel');
  if (!section || !listEl) return;
  section.style.display = 'flex';

  const curBase = remoteService.getBaseUrl();
  if (knownHouseholdTvs.length === 0 && curBase) {
    const curIp = extractLanIpFromBaseUrl(curBase);
    const fallbackId = (currentAuthConfig?.tvDeviceId || currentStatus?.tvDeviceId || activeTvDeviceId || (curIp ? `lan:${curIp}` : '')).trim();
    if (fallbackId && !isTvMarkedRemoved(fallbackId, curIp)) {
      recordActiveTvInDirectory({
        deviceId: fallbackId,
        tvName: currentStatus?.tvName || currentAuthConfig?.tvName || currentStatus?.tvModel || 'SoarTV',
        roomName: currentStatus?.tvRoom || currentAuthConfig?.tvRoom || '',
        platform: currentAuthConfig?.tvPlatform || 'android-tv',
        brand: currentStatus?.tvBrand || currentAuthConfig?.tvBrand || '',
        model: currentStatus?.tvModel || '',
        mdnsHost: currentAuthConfig?.mdnsHost || '',
        macAddress: currentStatus?.tvMac || currentAuthConfig?.tvMac || '',
      });
    }
  }

  if (countLabelEl) {
    countLabelEl.textContent =
      knownHouseholdTvs.length > 0 ? `Saved TVs (${knownHouseholdTvs.length})` : 'Saved TVs';
  }

  const nextSig = JSON.stringify({
    activeId: activeTvDeviceId,
    activeRt: activeRealtimeTv?.deviceId || '',
    curBase,
    edit: editingTvDeviceId,
    confirm: confirmRemoveTvDeviceId,
    tvs: knownHouseholdTvs.map((t) => `${t.deviceId}|${t.deviceName}|${t.roomName}|${t.lanIp}|${t.mdnsHost}`),
  });
  if (nextSig === lastHouseholdTvsSig && listEl.children.length > 0) {
    return;
  }
  lastHouseholdTvsSig = nextSig;

  if (knownHouseholdTvs.length === 0) {
    listEl.innerHTML =
      '<div class="tv-row"><div class="tv-row-sub">No TVs saved yet. Tap + Add TV or Scan Wi-Fi to connect a TV.</div></div>';
    return;
  }

  listEl.innerHTML = knownHouseholdTvs
    .map((tv) => {
      const isActive = isHouseholdTvActive(tv);
      const isEditing = editingTvDeviceId === tv.deviceId;
      const isConfirming = confirmRemoveTvDeviceId === tv.deviceId;
      const tvIdAttr = escapeAttr(tv.deviceId);
      const displayName = tv.deviceName || tv.deviceId;

      if (isEditing) {
        return `<div class="household-tv-card is-editing">
          <form class="household-tv-edit-row" onsubmit="event.preventDefault(); saveRenameHouseholdTv('${tvIdAttr}');">
            <input id="renameTvInput" class="text-input" type="text" maxlength="48" autocomplete="off" value="${escapeHtml(displayName)}" placeholder="TV name (e.g. Living Room)" onkeydown="if (event.key === 'Escape') { event.preventDefault(); cancelRenameHouseholdTv(); }" aria-label="Rename TV" />
            <button type="submit" class="btn pill-focus btn-chip" style="padding:8px 12px; flex-shrink:0;">Save</button>
            <button type="button" class="btn btn-chip" style="padding:8px 10px; flex-shrink:0;" onclick="cancelRenameHouseholdTv()">Cancel</button>
          </form>
        </div>`;
      }

      if (isConfirming) {
        return `<div class="household-tv-card is-confirming">
          <div class="household-tv-confirm-row">
            <span class="household-tv-confirm-text">Remove "${escapeHtml(displayName)}"?</span>
            <div class="household-tv-confirm-btns">
              <button type="button" class="btn btn-chip" style="padding:6px 11px;" onclick="cancelRemoveHouseholdTv()">Cancel</button>
              <button type="button" class="btn btn-chip btn-danger-solid" style="padding:6px 11px;" onclick="confirmRemoveHouseholdTv('${tvIdAttr}')">Remove</button>
            </div>
          </div>
        </div>`;
      }

      const subParts: string[] = [];
      if (tv.roomName) subParts.push(tv.roomName);
      if (TvRemoteService.isWebRealtimeTv(tv)) {
        subParts.push('Cloud Realtime');
      } else if (tv.lanIp) {
        subParts.push(tv.lanIp);
      } else if (tv.mdnsHost) {
        subParts.push(tv.mdnsHost);
      }
      const platformLabel = formatTvPlatformBadge(tv);
      if (subParts.length === 0) {
        subParts.push(platformLabel);
      }

      return `<div class="household-tv-card${isActive ? ' active' : ''}">
        <div class="household-tv-main">
          <button type="button" class="household-tv-select" onclick="selectHouseholdTv('${tvIdAttr}')">
            <span class="household-tv-title-row">
              <span class="household-tv-name">${escapeHtml(displayName)}</span>
              ${isActive ? '<span class="household-tv-badge">Active</span>' : ''}
            </span>
            <span class="household-tv-sub">${escapeHtml(subParts.join(' · '))}</span>
          </button>
          <div class="household-tv-actions">
            <button type="button" class="tv-action-btn" onclick="startRenameHouseholdTv('${tvIdAttr}', event)" title="Rename TV" aria-label="Rename ${escapeAttr(displayName)}">
              <svg class="icon icon-sm" style="width:14px;height:14px;" viewBox="0 0 24 24"><path d="M12 20h9"/><path d="M16.5 3.5a2.121 2.121 0 1 1 3 3L7 19l-4 1 1-4Z"/></svg>
            </button>
            <button type="button" class="tv-action-btn danger" onclick="requestRemoveHouseholdTv('${tvIdAttr}', event)" title="Remove TV" aria-label="Remove ${escapeAttr(displayName)}">
              <svg class="icon icon-sm" style="width:14px;height:14px;" viewBox="0 0 24 24"><polyline points="3 6 5 6 21 6"/><path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2"/></svg>
            </button>
          </div>
        </div>
      </div>`;
    })
    .join('');
}

function startRenameHouseholdTv(deviceId: string, ev?: Event): void {
  if (ev) ev.stopPropagation();
  confirmRemoveTvDeviceId = '';
  editingTvDeviceId = (deviceId || '').trim();
  renderHouseholdTvSwitcher();
  setTimeout(() => {
    const input = document.getElementById('renameTvInput') as HTMLInputElement | null;
    if (input) {
      input.focus();
      input.select();
    }
  }, 40);
}

function cancelRenameHouseholdTv(): void {
  editingTvDeviceId = '';
  renderHouseholdTvSwitcher();
}

async function saveRenameHouseholdTv(deviceId: string): Promise<void> {
  const target = knownHouseholdTvs.find((t) => t.deviceId === deviceId);
  const input = document.getElementById('renameTvInput') as HTMLInputElement | null;
  const cleanName = sanitizeTvDisplayName(input ? input.value : '');
  if (!target) {
    editingTvDeviceId = '';
    renderHouseholdTvSwitcher();
    return;
  }
  if (!cleanName) {
    showToast('Enter a TV name');
    input?.focus();
    return;
  }

  const wasActive = isHouseholdTvActive(target);
  editingTvDeviceId = '';
  saveCustomTvName(target.deviceId, target.lanIp, cleanName);
  saveCachedHouseholdTvs(renameHouseholdTvInList(knownHouseholdTvs, target.deviceId, cleanName));

  if (wasActive) {
    if (currentStatus) currentStatus = { ...currentStatus, tvName: cleanName };
    if (currentAuthConfig) currentAuthConfig = { ...currentAuthConfig, tvName: cleanName };
    if (activeRealtimeTv) activeRealtimeTv = { ...activeRealtimeTv, deviceName: cleanName };
    updateActiveTvNameUi(cleanName, currentStatus?.tvModel || target.model || '');
  }
  renderHouseholdTvSwitcher();

  let tvSynced = false;
  let cloudSynced = false;

  if (!TvRemoteService.isWebRealtimeTv(target)) {
    try {
      if (wasActive && remoteService.getBaseUrl()) {
        const res = await remoteService.renameTv(cleanName);
        tvSynced = res.ok;
      } else {
        const targetUrl = TvRemoteService.buildTvBaseUrl(target);
        if (targetUrl) {
          const targetSvc = new TvRemoteService(targetUrl, undefined, {
            authToken: getSavedTokenForTv(target.deviceId, targetUrl)?.token || remoteService.getAuthToken(),
            timeoutMs: 3000,
          });
          const res = await targetSvc.renameTv(cleanName);
          tvSynced = res.ok;
        }
      }
    } catch {
      tvSynced = false;
    }
  }

  const creds = getHouseholdDirectoryCreds();
  if (creds && target.deviceId && !target.deviceId.startsWith('lan:')) {
    cloudSynced = await TvRemoteService.updateCloudTvName(creds, target.deviceId, cleanName);
  }

  if (tvSynced) {
    showToast(`Renamed TV to "${cleanName}"`);
  } else if (cloudSynced) {
    showToast(`Renamed to "${cleanName}"`);
  } else {
    showToast(`Renamed to "${cleanName}" on this remote`);
  }
}

function requestRemoveHouseholdTv(deviceId: string, ev?: Event): void {
  if (ev) ev.stopPropagation();
  editingTvDeviceId = '';
  confirmRemoveTvDeviceId = (deviceId || '').trim();
  renderHouseholdTvSwitcher();
}

function cancelRemoveHouseholdTv(): void {
  confirmRemoveTvDeviceId = '';
  renderHouseholdTvSwitcher();
}

async function confirmRemoveHouseholdTv(deviceId: string): Promise<void> {
  const target = knownHouseholdTvs.find((t) => t.deviceId === deviceId);
  confirmRemoveTvDeviceId = '';
  editingTvDeviceId = '';
  if (!target) {
    renderHouseholdTvSwitcher();
    return;
  }

  const removedName = target.deviceName || target.deviceId;
  const wasActive = isHouseholdTvActive(target);
  const targetUrl = TvRemoteService.buildTvBaseUrl(target);

  markTvRemoved(target.deviceId, target.lanIp);
  deleteCustomTvName(target.deviceId, target.lanIp);
  deletePerTvToken(target.deviceId, targetUrl);
  deleteCachedSmartHomeDevices(target.deviceId, targetUrl);

  const remaining = removeHouseholdTvFromList(knownHouseholdTvs, target.deviceId);
  saveCachedHouseholdTvs(remaining);

  if (wasActive) {
    if (activeRealtimeBridge) {
      activeRealtimeBridge.disconnect();
      activeRealtimeBridge = null;
      activeRealtimeTv = null;
    }
    if (remaining.length > 0) {
      renderHouseholdTvSwitcher();
      await selectHouseholdTv(remaining[0].deviceId, true);
      showToast(`Removed "${removedName}" · Switched to ${remaining[0].deviceName}`);
      return;
    }

    activeTvDeviceId = '';
    writeStorage(STORAGE_ACTIVE_TV_ID, '');
    remoteService.setBaseUrl('');
    writeStorage(STORAGE_BASE_URL, '');
    remoteService.setAuthToken('');
    writeStorage(STORAGE_TOKEN, '');
    currentRole = '';
    writeStorage(STORAGE_ROLE, '');
    isPaired = false;
    resetRenderedTvDiffState();
    cachedSmartHomeDevices = [];
    smartHomeLoadState = 'idle';
    renderSmartHomeSection([]);
    const pillEl = document.getElementById('tvPillName');
    if (pillEl) pillEl.textContent = 'No TV';
    updateActiveTvSubTextUi('', '');
    document.getElementById('statusDot')?.classList.add('offline');
    renderHouseholdTvSwitcher();
    toggleAddTvPanel(true);
    showToast(`Removed "${removedName}"`);
    return;
  }

  renderHouseholdTvSwitcher();
  showToast(`Removed "${removedName}"`);
}

function toggleAddTvPanel(forceOpen?: boolean): void {
  const panel = document.getElementById('addTvInlinePanel');
  if (!panel) return;
  const open = typeof forceOpen === 'boolean' ? forceOpen : panel.style.display === 'none';
  panel.style.display = open ? 'flex' : 'none';
  if (open) {
    setTimeout(() => {
      (document.getElementById('addTvHostInput') as HTMLInputElement | null)?.focus();
    }, 60);
  }
}

function addAnotherTvByQr(): void {
  closeSheet('tvs');
  void startQrScanner();
}

async function addTvByAddress(): Promise<void> {
  const input = document.getElementById('addTvHostInput') as HTMLInputElement | null;
  const raw = input ? input.value.trim() : '';
  const baseUrl = TvRemoteService.normalizeHostInput(raw);
  if (!baseUrl) {
    showToast('Enter a TV IP address or hostname (e.g. 192.168.1.55)');
    return;
  }
  showToast('Connecting to TV...');
  try {
    const probeSvc = new TvRemoteService(baseUrl, undefined, {
      authToken: getSavedTokenForTv('', baseUrl)?.token || remoteService.getAuthToken(),
      timeoutMs: 3000,
    });
    const cfg = await probeSvc.getAuthConfig();
    const hostMatch = baseUrl.match(/^https?:\/\/([^:/]+)(?::(\d+))?/i);
    const host = hostMatch ? hostMatch[1] : '';
    const port = hostMatch && hostMatch[2] ? Number(hostMatch[2]) : 8484;
    const isIp = /^\d{1,3}(\.\d{1,3}){3}$/.test(host);
    const newTv: HouseholdTvDevice = {
      deviceId: (cfg.tvDeviceId || `lan:${host}`).trim(),
      deviceName: (cfg.tvName || 'SoarTV').trim(),
      roomName: (cfg.tvRoom || '').trim(),
      platform: (cfg.tvPlatform || 'android-tv').trim(),
      brand: (cfg.tvBrand || '').trim(),
      model: '',
      lanIp: isIp ? host : '',
      remotePort: Number.isFinite(port) && port > 0 ? port : 8484,
      mdnsHost: (cfg.mdnsHost || (!isIp ? host : '')).trim(),
      realtimeChannel: '',
      lastSeenAt: new Date().toISOString(),
      macAddress: normalizeMacAddress(cfg.tvMac) || undefined,
    };
    unmarkTvRemoved(newTv.deviceId, newTv.lanIp);
    saveCachedHouseholdTvs(
      applyCustomTvNames(mergeHouseholdTvLists(knownHouseholdTvs, [newTv]), readCustomTvNames())
    );
    if (input) input.value = '';
    toggleAddTvPanel(false);
    await selectHouseholdTv(newTv.deviceId);
  } catch {
    showToast('Could not reach SoarTV at that address on port 8484');
  }
}

async function refreshHouseholdTvDirectory(showFeedback: boolean = false): Promise<void> {
  if (showFeedback) {
    clearRemovedTvIds();
    showToast('Scanning Wi-Fi for SoarTVs...');
  }
  const incoming: HouseholdTvDevice[] = [];

  // 1. Pull household directory from Supabase (ADMIN / HOUSEHOLD only)
  const creds = getHouseholdDirectoryCreds();
  if (creds) {
    const cloudTvs = await TvRemoteService.fetchHouseholdTvDevices(creds);
    incoming.push(...cloudTvs);
  }

  // 2. Discover all reachable LAN TVs (native UDP + TCP fallback on APK, or parallel HTTP probe on web)
  try {
    const lanTvs = await TvRemoteService.discoverAllLanTvs(remoteService.getBaseUrl(), undefined, {
      batchSize: 16,
      probeTimeoutMs: showFeedback ? 650 : 450,
      maxCandidates: showFeedback ? 96 : 36,
    });
    incoming.push(...lanTvs);
  } catch {
    // Non-fatal
  }

  // 3. Ensure currently connected TV is represented with latest name & MAC
  const curBase = remoteService.getBaseUrl();
  if (currentAuthConfig?.tvDeviceId || curBase) {
    const curHostMatch = curBase.match(/^https?:\/\/([^:/]+)(?::(\d+))?/i);
    const lanIp = curHostMatch && /^\d{1,3}(\.\d{1,3}){3}$/.test(curHostMatch[1]) ? curHostMatch[1] : '';
    const port = curHostMatch && curHostMatch[2] ? Number(curHostMatch[2]) : 8484;
    const id = (currentAuthConfig?.tvDeviceId || currentStatus?.tvDeviceId || activeTvDeviceId || (lanIp ? `lan:${lanIp}` : '')).trim();
    if (id) {
      incoming.push({
        deviceId: id,
        deviceName: currentStatus?.tvName || currentAuthConfig?.tvName || currentStatus?.tvModel || 'SoarTV',
        roomName: currentStatus?.tvRoom || currentAuthConfig?.tvRoom || '',
        platform: currentAuthConfig?.tvPlatform || 'android-tv',
        brand: currentStatus?.tvBrand || currentAuthConfig?.tvBrand || '',
        model: currentStatus?.tvModel || '',
        lanIp,
        remotePort: Number.isFinite(port) && port > 0 ? port : 8484,
        mdnsHost: currentAuthConfig?.mdnsHost || '',
        realtimeChannel: '',
        lastSeenAt: new Date().toISOString(),
        macAddress: normalizeMacAddress(currentStatus?.tvMac || currentAuthConfig?.tvMac) || undefined,
      });
    }
  }

  const merged = mergeHouseholdTvLists(knownHouseholdTvs, incoming);
  const filtered = showFeedback ? merged : filterRemovedHouseholdTvs(merged, readRemovedTvIds());
  saveCachedHouseholdTvs(applyCustomTvNames(filtered, readCustomTvNames()));
  renderHouseholdTvSwitcher();
  if (showFeedback) {
    showToast(`Found ${knownHouseholdTvs.length} TV${knownHouseholdTvs.length === 1 ? '' : 's'}`);
  }
}

function resetRenderedTvDiffState(): void {
  currentStatus = null;
  currentAuthConfig = null;
  activeFocusedInput = null;
  selectedSmartDeviceId = '';
  lastKnownTvScreenOn = null;
  lastShelfSig = '';
  lastSmartHomeSig = '';
  lastMirrorSig = '';
  lastUsersSig = '';
  lastGamingSig = '';
  lastAdminDevicesSig = '';
  lastMirrorPanelSig = '';
  lastSyncedTvInputSig = '';
  lastRenderedTvModalSig = '';
  dismissedTvModalId = '';
  updateTvPowerButtonUi();
}

async function selectHouseholdTv(deviceId: string, keepSheetOpen: boolean = false): Promise<void> {
  const target = knownHouseholdTvs.find((t) => t.deviceId === deviceId);
  if (!target) return;

  editingTvDeviceId = '';
  confirmRemoveTvDeviceId = '';

  const alreadyActive = isHouseholdTvActive(target);
  const hasWorkingConnection =
    Boolean(activeRealtimeBridge) ||
    (isPaired &&
      Boolean(remoteService.getBaseUrl()) &&
      !document.getElementById('statusDot')?.classList.contains('offline'));

  if (alreadyActive && hasWorkingConnection) {
    if (!keepSheetOpen) {
      closeSheet('tvs');
    }
    return;
  }

  // Advance switch generation so any in-flight responses from the previous TV are discarded cleanly
  const mySeq = ++tvSwitchSeq;
  lastHouseholdTvsSig = '';
  consecutiveOfflinePolls = 0;

  // Save the outgoing TV's token before switching so returning to it requires zero re-pairing
  const prevToken = remoteService.getAuthToken();
  if (prevToken && (activeTvDeviceId || remoteService.getBaseUrl())) {
    savePerTvToken(activeTvDeviceId, remoteService.getBaseUrl(), prevToken, currentRole);
  }

  activeTvDeviceId = target.deviceId;
  writeStorage(STORAGE_ACTIVE_TV_ID, target.deviceId);
  resetRenderedTvDiffState();

  if (activeRealtimeBridge) {
    activeRealtimeBridge.disconnect();
    activeRealtimeBridge = null;
    activeRealtimeTv = null;
  }

  if (TvRemoteService.isWebRealtimeTv(target)) {
    const creds = getHouseholdDirectoryCreds();
    const channel = target.realtimeChannel || target.deviceId;
    if (!creds || !channel) {
      showToast('Cloud Realtime credentials required for LG / Samsung TVs');
      return;
    }
    activeRealtimeTv = target;
    activeRealtimeBridge = new RealtimeTvRemoteBridge(creds, channel, {
      onStatusChange: (connected) => {
        if (mySeq !== tvSwitchSeq) return;
        document.getElementById('statusDot')?.classList.toggle('offline', !connected);
      },
    });
    activeRealtimeBridge.connect();
    updateActiveTvNameUi(target.deviceName, target.model);
    dynamicController?.resetForTvSwitch();
    renderHouseholdTvSwitcher();
    if (!keepSheetOpen) {
      closeSheet('tvs');
      showToast(`Switched to ${target.deviceName}`);
    }
    return;
  }

  let nextUrl = TvRemoteService.buildTvBaseUrl(target);
  if (!nextUrl && target.mdnsHost) {
    nextUrl = TvRemoteService.normalizeHostInput(
      `${target.mdnsHost}:${target.remotePort || 8484}`,
      target.remotePort || 8484
    );
  }
  if (!nextUrl) {
    showToast(`Locating ${target.deviceName}...`);
    const resolved = await TvRemoteService.resolveReachableTv(target, '', getHouseholdDirectoryCreds());
    if (mySeq !== tvSwitchSeq) return;
    if (!resolved || !resolved.baseUrl) {
      showToast(`Could not reach ${target.deviceName} on Wi-Fi`);
      return;
    }
    nextUrl = resolved.baseUrl;
  }

  remoteService.setBaseUrl(nextUrl);
  writeStorage(STORAGE_BASE_URL, nextUrl);
  try {
    nativeBridge?.setPreferredTvUrl?.(nextUrl);
  } catch {
    // Ignore on older APK builds
  }

  // Restore saved token for this specific TV (or retain existing shared household token)
  const savedTargetToken = getSavedTokenForTv(target.deviceId, nextUrl);
  if (savedTargetToken?.token) {
    remoteService.setAuthToken(savedTargetToken.token);
    writeStorage(STORAGE_TOKEN, savedTargetToken.token);
  }

  updateActiveTvNameUi(target.deviceName, target.model);
  cachedSmartHomeDevices = loadCachedSmartHomeDevices(target.deviceId);
  smartHomeLoadState = cachedSmartHomeDevices.length > 0 ? 'ready' : 'loading';
  renderSmartHomeSection(cachedSmartHomeDevices);
  dynamicController?.resetForTvSwitch();

  syncApkDownloadLinks();
  renderHouseholdTvSwitcher();
  if (!keepSheetOpen) {
    closeSheet('tvs');
    showToast(`Switched to ${target.deviceName}`);
  }
  await bootstrapConnectionAndAuth({ force: true, silentOffline: true });
}

const initialBaseUrl =
  typeof window !== 'undefined'
    ? TvRemoteService.resolveDynamicBaseUrl(window.location, readStorage(STORAGE_BASE_URL))
    : '';

if (
  initialBaseUrl &&
  typeof window !== 'undefined' &&
  window.location.port === '8484' &&
  window.location.hostname.toLowerCase() !== TvRemoteService.NATIVE_REMOTE_HOST
) {
  // Persist live TV origin automatically so router/Wi-Fi IP changes stay in sync
  writeStorage(STORAGE_BASE_URL, initialBaseUrl);
}

const remoteService = new TvRemoteService(initialBaseUrl, undefined, {
  authToken: readStorage(STORAGE_TOKEN),
  timeoutMs: 6000,
  onAuthError: (err) => {
    if (err instanceof RemoteUnauthorizedError) {
      handleUnauthorizedTransition(err.guestExpired);
    } else if (err instanceof RemoteForbiddenError) {
      showToast('Action requires Admin permission');
    }
  },
});

function escapeHtml(str: unknown): string {
  return String(str ?? '').replace(/[&<>"']/g, (c) => {
    switch (c) {
      case '&':
        return '&amp;';
      case '<':
        return '&lt;';
      case '>':
        return '&gt;';
      case '"':
        return '&quot;';
      default:
        return '&#39;';
    }
  });
}

function escapeAttr(str: unknown): string {
  return String(str ?? '').replace(/['"\\]/g, '');
}

function showToast(msg: string): void {
  const el = document.getElementById('toast');
  if (!el) return;
  el.textContent = msg;
  el.classList.add('visible');
  if (window.__toastTimer) clearTimeout(window.__toastTimer);
  window.__toastTimer = setTimeout(() => el.classList.remove('visible'), 2200);
}

function getInstallPlatform(): InstallPlatform {
  const ua = typeof navigator !== 'undefined' ? navigator.userAgent || '' : '';
  const isStandalonePwa =
    (typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(display-mode: standalone)').matches) ||
    Boolean(
      typeof navigator !== 'undefined' &&
        (navigator as Navigator & { standalone?: boolean }).standalone
    );
  return detectInstallPlatform(ua, IS_NATIVE_APK, isStandalonePwa);
}

function syncApkDownloadLinks(): void {
  const base = remoteService.getBaseUrl();
  const href = base ? remoteService.getAndroidApkDownloadUrl() : '/SoarTV-Remote.apk';
  const bannerLink = document.getElementById('apkDownloadLink') as HTMLAnchorElement | null;
  const tab5Link = document.getElementById('tab5ApkDownloadBtn') as HTMLAnchorElement | null;
  const sheetApkLink = document.getElementById('installSheetApkLink') as HTMLAnchorElement | null;
  if (bannerLink) bannerLink.href = href;
  if (tab5Link) tab5Link.href = href;
  if (sheetApkLink) sheetApkLink.href = href;
}

function applyRoleVisibility(role: RemoteRole | ''): void {
  currentRole = role;
  if (role) writeStorage(STORAGE_ROLE, role);

  const roleBadge = document.getElementById('roleHeaderBadge');
  const pairBtn = document.getElementById('headerPairBtn');
  const roleSub = document.getElementById('settingsRoleSub');
  const upgradeBtn = document.getElementById('settingsUpgradeRoleBtn');
  const quickInviteAdminBtn = document.getElementById('settingsQuickInviteAdminBtn');
  const roleLabel = role === 'ADMIN' ? 'Admin' : role === 'HOUSEHOLD' ? 'Household' : role ? 'Guest' : '';
  if (roleBadge) {
    if (!role) {
      roleBadge.style.display = 'none';
    } else {
      roleBadge.style.display = 'inline-flex';
      roleBadge.textContent = roleLabel;
    }
  }
  if (quickInviteAdminBtn) {
    quickInviteAdminBtn.style.display = role === 'ADMIN' ? 'inline-flex' : 'none';
  }
  if (upgradeBtn) {
    upgradeBtn.style.display = role && role !== 'ADMIN' ? 'inline-flex' : 'none';
  }
  if (roleSub) {
    roleSub.textContent = role ? `Connected · ${roleLabel}` : 'Not paired';
  }
  if (pairBtn) {
    pairBtn.style.display = role ? 'none' : 'inline-flex';
  }

  const isAdmin = role === 'ADMIN';
  const adminDevicesSec = document.getElementById('adminDevicesSection');
  if (adminDevicesSec) {
    adminDevicesSec.style.display = isAdmin ? 'block' : 'none';
  }

  const pcUnlockSec = document.getElementById('pcUnlockCard');
  if (pcUnlockSec) {
    pcUnlockSec.style.display = isAdmin ? 'flex' : 'none';
  }

  const launcherUpdateSec = document.getElementById('adminSystemCard');
  if (launcherUpdateSec) {
    launcherUpdateSec.style.display = isAdmin ? 'flex' : 'none';
  }

  refreshBiometricUiState();
  syncUnifiedDockVisibility();
  dynamicController?.onExternalDataUpdated();
}

function refreshBiometricUiState(): void {
  const bioRow = document.getElementById('biometricUnlockRow');
  const bioUnlockBtn = document.getElementById('biometricUnlockBtn');
  const saveBioBtn = document.getElementById('savePinBiometricBtn');
  const clearBioBtn = document.getElementById('clearPinBiometricBtn');

  const available = Boolean(nativeBridge && nativeBridge.isBiometricAvailable() && currentRole === 'ADMIN');
  if (!bioRow) return;
  if (!available) {
    bioRow.style.display = 'none';
    return;
  }
  bioRow.style.display = 'flex';
  const hasSaved = Boolean(nativeBridge && nativeBridge.hasSavedPcUnlockPin());
  if (bioUnlockBtn) {
    bioUnlockBtn.style.display = hasSaved ? 'inline-flex' : 'none';
  }
  if (saveBioBtn) {
    saveBioBtn.textContent = hasSaved ? 'Update Fingerprint PIN' : 'Save PIN to Fingerprint';
  }
  if (clearBioBtn) {
    clearBioBtn.style.display = hasSaved ? 'inline-flex' : 'none';
  }
}

function stopPairingPoll(): void {
  if (pairPollTimer) {
    clearInterval(pairPollTimer);
    pairPollTimer = null;
  }
}

let qrMediaStream: MediaStream | null = null;
let qrScanTimer: ReturnType<typeof setInterval> | null = null;
let qrFinderConsecutiveHits = 0;
let qrVerifyInFlight = false;

function stopQrScanner(): void {
  if (qrScanTimer) {
    clearInterval(qrScanTimer);
    qrScanTimer = null;
  }
  qrFinderConsecutiveHits = 0;
  if (qrMediaStream) {
    for (const track of qrMediaStream.getTracks()) {
      try {
        track.stop();
      } catch {
        // Ignore
      }
    }
    qrMediaStream = null;
  }
  const video = document.getElementById('qrVideo') as HTMLVideoElement | null;
  if (video) {
    video.srcObject = null;
  }
  const box = document.getElementById('qrScannerBox');
  if (box) {
    box.style.display = 'none';
  }
}

function setPairingOverlayVisible(visible: boolean): void {
  const overlay = document.getElementById('pairingOverlay');
  if (!overlay) return;
  overlay.classList.toggle('visible', visible);
  if (!visible) {
    stopPairingPoll();
    stopQrScanner();
  }
}

function closePairingOverlayManual(): void {
  setPairingOverlayVisible(false);
}

function handlePairingBackdropClick(ev: MouseEvent): void {
  if (ev.target === ev.currentTarget && isPaired) {
    closePairingOverlayManual();
  }
}

function rePairAsAdmin(): void {
  closeSheet('settings');
  isPaired = false;
  isGuestExpiredState = false;
  activePairRequestId = '';
  remoteService.setAuthToken('');
  writeStorage(STORAGE_TOKEN, '');
  writeStorage(STORAGE_ROLE, '');
  clearHouseholdDirectoryCreds();
  applyRoleVisibility('');
  setPairingOverlayVisible(true);
  renderGoogleAuthAvailability(currentAuthConfig);
  updateOverlayStatusText(
    'Upgrade to Admin',
    'Sign in with Google below or select Make Admin on your TV screen.'
  );
  void requestTvPairPrompt(true);
}

function updateOverlayStatusText(title: string, subtitle: string): void {
  const t = document.getElementById('pairingOverlayTitle');
  const s = document.getElementById('pairingOverlaySub');
  if (t) t.textContent = title;
  if (s) s.textContent = subtitle;
}

async function ensureTvDiscovered(forceRescan: boolean = false): Promise<string> {
  if (!forceRescan && remoteService.getBaseUrl()) {
    return remoteService.getBaseUrl();
  }
  const hint = remoteService.getBaseUrl() || readStorage(STORAGE_BASE_URL);
  const discovered = await TvRemoteService.discoverLanTv(hint);
  if (discovered) {
    remoteService.setBaseUrl(discovered);
    writeStorage(STORAGE_BASE_URL, discovered);
    syncApkDownloadLinks();
    return discovered;
  }
  return remoteService.getBaseUrl();
}

async function handleScannedQrPayload(
  rawPayload: string,
  fromBrowserInviteLink: boolean = false
): Promise<boolean> {
  const parsed = TvRemoteService.parsePairingQrPayload(rawPayload);
  if (!parsed.baseUrl && !parsed.qrSecret && !parsed.code && !parsed.token) {
    return false;
  }
  if (parsed.baseUrl) {
    unmarkTvRemoved('', extractLanIpFromBaseUrl(parsed.baseUrl));
    remoteService.setBaseUrl(parsed.baseUrl);
    writeStorage(STORAGE_BASE_URL, parsed.baseUrl);
    syncApkDownloadLinks();
  } else if (!remoteService.getBaseUrl()) {
    await ensureTvDiscovered(true);
  }
  if (parsed.token) {
    stopQrScanner();
    await completePairingSuccess(parsed.token, parsed.role || 'GUEST', fromBrowserInviteLink);
    return true;
  }
  if (!remoteService.getBaseUrl()) {
    showToast('Searching for SoarTV on Wi-Fi...');
    return false;
  }
  try {
    qrVerifyInFlight = true;
    const verified = await remoteService.verifyPairing({
      qrSecret: parsed.qrSecret,
      code: parsed.code,
      deviceName: detectDeviceName(),
    });
    stopQrScanner();
    await completePairingSuccess(verified.token, verified.role, fromBrowserInviteLink);
    return true;
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'QR code expired — scan the fresh QR on TV');
    void requestTvPairPrompt();
    return false;
  } finally {
    qrVerifyInFlight = false;
  }
}

async function startQrScanner(): Promise<void> {
  setPairingOverlayVisible(true);
  void requestTvPairPrompt(true);

  // Native Android APK: open full-screen hardware Camera2 QR viewfinder immediately on tap
  if (nativeBridge && typeof nativeBridge.openNativeQrScanner === 'function') {
    try {
      nativeBridge.openNativeQrScanner();
      return;
    } catch {
      // Fall through to browser WebRTC scanner if native bridge fails
    }
  }

  const box = document.getElementById('qrScannerBox');
  const video = document.getElementById('qrVideo') as HTMLVideoElement | null;
  const hint = document.getElementById('qrScannerHint');
  if (box) box.style.display = 'flex';
  if (hint) hint.textContent = 'Opening camera — point at the QR code on your TV...';

  if (typeof navigator === 'undefined' || !navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
    if (hint) hint.textContent = 'Tap Snap QR to scan the TV QR code with your camera.';
    const fileInput = document.getElementById('qrFileInput') as HTMLInputElement | null;
    fileInput?.click();
    return;
  }

  stopQrScanner();
  if (box) box.style.display = 'flex';

  try {
    qrMediaStream = await navigator.mediaDevices.getUserMedia({
      video: {
        facingMode: { ideal: 'environment' },
        width: { ideal: 640 },
        height: { ideal: 480 },
      },
      audio: false,
    });
    if (video) {
      video.srcObject = qrMediaStream;
      await video.play().catch(() => {});
    }
    if (hint) hint.textContent = 'Point your phone at the QR code on the TV screen...';
  } catch {
    if (hint) hint.textContent = 'Tap Snap QR to capture the TV QR code.';
    return;
  }

  let detector: BarcodeDetectorLike | null = null;
  if (typeof window !== 'undefined' && window.BarcodeDetector) {
    try {
      detector = new window.BarcodeDetector({ formats: ['qr_code'] });
    } catch {
      detector = null;
    }
  }

  const canvas = document.createElement('canvas');
  const cw = 160;
  const ch = 120;
  canvas.width = cw;
  canvas.height = ch;
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  const lumaBuf = new Uint8Array(cw * ch);

  qrFinderConsecutiveHits = 0;
  qrScanTimer = setInterval(async () => {
    if (!video || video.readyState < 2 || qrVerifyInFlight) return;

    // 1. Hardware / OS BarcodeDetector (extracts full URL + qrSecret directly from QR)
    if (detector) {
      try {
        const codes = await detector.detect(video);
        if (codes && codes.length > 0 && codes[0].rawValue) {
          await handleScannedQrPayload(codes[0].rawValue);
          return;
        }
      } catch {
        // Fall through to ISO-18004 Finder-Pattern lock
      }
    }

    // 2. Built-in ISO-18004 1:1:3:1:1 QR Finder-Pattern Lock + Wi-Fi Auto-Discovery
    if (ctx) {
      try {
        ctx.drawImage(video, 0, 0, cw, ch);
        const img = ctx.getImageData(0, 0, cw, ch).data;
        for (let i = 0, p = 0; i < img.length; i += 4, p++) {
          lumaBuf[p] = (img[i] * 77 + img[i + 1] * 150 + img[i + 2] * 29) >> 8;
        }
        if (TvRemoteService.hasQrFinderPatternInLuma(lumaBuf, cw, ch)) {
          qrFinderConsecutiveHits++;
          if (qrFinderConsecutiveHits >= 2 && activePairRequestId && remoteService.getBaseUrl()) {
            qrFinderConsecutiveHits = 0;
            qrVerifyInFlight = true;
            try {
              const verified = await remoteService.verifyPairing({
                requestId: activePairRequestId,
                clientId: getOrCreateClientId(),
                qrCameraDetected: true,
                deviceName: detectDeviceName(),
              });
              stopQrScanner();
              await completePairingSuccess(verified.token, verified.role);
            } catch {
              // Keep scanning
            } finally {
              qrVerifyInFlight = false;
            }
          }
        } else {
          qrFinderConsecutiveHits = 0;
        }
      } catch {
        // Ignore frame capture errors
      }
    }
  }, 220);
}

async function scanQrImageFile(ev: Event): Promise<void> {
  const input = ev.target as HTMLInputElement | null;
  const file = input?.files?.[0];
  if (!file) return;
  try {
    if (typeof createImageBitmap === 'function') {
      const bmp = await createImageBitmap(file);
      if (typeof window !== 'undefined' && window.BarcodeDetector) {
        try {
          const det = new window.BarcodeDetector({ formats: ['qr_code'] });
          const codes = await det.detect(bmp);
          if (codes && codes.length > 0 && codes[0].rawValue) {
            await handleScannedQrPayload(codes[0].rawValue);
            return;
          }
        } catch {
          // Fall through to Finder-Pattern check
        }
      }
      const canvas = document.createElement('canvas');
      canvas.width = 240;
      canvas.height = 180;
      const ctx = canvas.getContext('2d');
      if (ctx) {
        ctx.drawImage(bmp, 0, 0, 240, 180);
        const img = ctx.getImageData(0, 0, 240, 180).data;
        const luma = new Uint8Array(240 * 180);
        for (let i = 0, p = 0; i < img.length; i += 4, p++) {
          luma[p] = (img[i] * 77 + img[i + 1] * 150 + img[i + 2] * 29) >> 8;
        }
        if (TvRemoteService.hasQrFinderPatternInLuma(luma, 240, 180) && activePairRequestId) {
          const verified = await remoteService.verifyPairing({
            requestId: activePairRequestId,
            clientId: getOrCreateClientId(),
            qrCameraDetected: true,
            deviceName: detectDeviceName(),
          });
          stopQrScanner();
          await completePairingSuccess(verified.token, verified.role);
          return;
        }
      }
    }
    showToast('Could not read QR — point live camera at TV or tap Approve on TV');
  } catch {
    showToast('Could not scan photo');
  } finally {
    if (input) input.value = '';
  }
}

function applyPairingSheetCopy(bootstrapAdmin: boolean, guestExpired: boolean, tvName?: string): void {
  const copy = formatPairingSheetCopy(bootstrapAdmin, guestExpired, tvName);
  updateOverlayStatusText(copy.title, copy.subtitle);
  const badge = document.getElementById('pairingOwnerBadge');
  if (badge) {
    badge.style.display = copy.badge ? 'inline-flex' : 'none';
    if (copy.badge) badge.textContent = copy.badge;
  }
  const more = document.getElementById('pairingMoreOptions') as HTMLDetailsElement | null;
  if (more) {
    more.open = copy.expandManualByDefault;
  }
}

function handleUnauthorizedTransition(guestExpired: boolean): void {
  isPaired = false;
  isGuestExpiredState = guestExpired;
  remoteService.setAuthToken('');
  writeStorage(STORAGE_TOKEN, '');
  writeStorage(STORAGE_ROLE, '');
  clearHouseholdDirectoryCreds();
  applyRoleVisibility('');
  updateFastInputPollingState();
  setPairingOverlayVisible(true);
  applyPairingSheetCopy(Boolean(currentAuthConfig?.bootstrapAdmin), guestExpired, currentAuthConfig?.tvName);
  void requestTvPairPrompt();
}

function openInstallAppSheet(roleOverride?: RemoteRole | ''): void {
  const platform = getInstallPlatform();
  if (platform === 'installed_app') return;
  syncApkDownloadLinks();
  const role = roleOverride || currentRole;
  const roleLabel =
    role === 'ADMIN' ? 'Admin' : role === 'HOUSEHOLD' ? 'Household' : role === 'GUEST' ? 'Guest (30d)' : '';
  const badgeEl = document.getElementById('installSheetBadge');
  const titleEl = document.getElementById('installSheetTitle');
  const subEl = document.getElementById('installSheetSub');
  const androidFlow = document.getElementById('installAndroidFlow');
  const iosFlow = document.getElementById('installIosFlow');

  if (badgeEl) {
    badgeEl.style.display = roleLabel ? 'inline-flex' : 'none';
    if (roleLabel) badgeEl.textContent = `Paired as ${roleLabel}`;
  }
  if (platform === 'ios_browser') {
    if (titleEl) titleEl.textContent = 'Add SoarTV to Home Screen';
    if (subEl) subEl.textContent = 'Use SoarTV full-screen on iPhone like a native app';
    if (androidFlow) androidFlow.style.display = 'none';
    if (iosFlow) iosFlow.style.display = 'flex';
  } else {
    if (titleEl) titleEl.textContent = 'Install SoarTV Remote App';
    if (subEl) subEl.textContent = 'Edge-to-edge native app with hardware volume & fingerprint';
    if (androidFlow) androidFlow.style.display = 'flex';
    if (iosFlow) iosFlow.style.display = 'none';
  }
  openSheet('install-app');
}

async function completePairingSuccess(
  token: string,
  role: RemoteRole,
  fromBrowserInviteLink: boolean = false
): Promise<void> {
  stopPairingPoll();
  stopQrScanner();
  activePairRequestId = '';
  isPaired = true;
  isGuestExpiredState = false;
  remoteService.setAuthToken(token);
  writeStorage(STORAGE_TOKEN, token);
  savePerTvToken(activeTvDeviceId, remoteService.getBaseUrl(), token, role);
  applyRoleVisibility(role);
  setPairingOverlayVisible(false);
  showToast(
    role === 'ADMIN'
      ? 'Paired as Owner / Admin'
      : role === 'HOUSEHOLD'
        ? 'Paired as Household Member'
        : 'Paired as Guest (30 Days)'
  );
  await refreshStatus();
  void pollLiveState();
  void loadSmartHomeDevices(false);
  try {
    const freshCfg = await remoteService.getAuthConfig();
    currentAuthConfig = freshCfg;
    if (typeof freshCfg.screenOn === 'boolean') {
      lastKnownTvScreenOn = freshCfg.screenOn;
      updateTvPowerButtonUi();
    }
    if (freshCfg.tvName) {
      updateActiveTvNameUi(freshCfg.tvName, currentStatus?.tvModel || '');
    }
    persistHouseholdDirectoryCreds(freshCfg);
    unmarkTvRemoved(freshCfg.tvDeviceId || activeTvDeviceId, extractLanIpFromBaseUrl(remoteService.getBaseUrl()));
    savePerTvToken(freshCfg.tvDeviceId || activeTvDeviceId, remoteService.getBaseUrl(), token, role);
    recordActiveTvInDirectory({
      deviceId: freshCfg.tvDeviceId,
      tvName: freshCfg.tvName,
      roomName: freshCfg.tvRoom,
      platform: freshCfg.tvPlatform,
      brand: freshCfg.tvBrand,
      mdnsHost: freshCfg.mdnsHost,
      macAddress: freshCfg.tvMac,
    });
    if (role === 'ADMIN' || role === 'HOUSEHOLD') {
      void refreshHouseholdTvDirectory(false);
    }
  } catch {
    // Non-fatal
  }
  if (role !== 'ADMIN' && role !== 'HOUSEHOLD') {
    clearHouseholdDirectoryCreds();
  }
  updateFastInputPollingState();
  void wakeTvOnRemoteActivity();
  void loadGamingZone(false);
  if (role === 'ADMIN') {
    void refreshPairedDevices();
  }
  if (fromBrowserInviteLink) {
    const platform = getInstallPlatform();
    if (platform === 'android_browser' || platform === 'ios_browser') {
      openInstallAppSheet(role);
    }
  }
}

async function requestTvPairPrompt(forceFresh: boolean = false): Promise<void> {
  const waitBadge = document.getElementById('pairPollStatusText');
  let base = remoteService.getBaseUrl();
  if (!base) {
    if (waitBadge) waitBadge.textContent = 'Finding your SoarTV on Wi-Fi...';
    base = await ensureTvDiscovered(true);
  }
  if (!base) {
    if (waitBadge) {
      waitBadge.textContent = 'Tap Scan TV QR Code above to locate and pair with your TV.';
    }
    return;
  }

  try {
    const cfg = await remoteService.getAuthConfig(2200);
    currentAuthConfig = cfg;
    renderGoogleAuthAvailability(cfg);
    if (!forceFresh && cfg.paired && cfg.role) {
      await completePairingSuccess(remoteService.getAuthToken(), cfg.role);
      return;
    }
    if (!forceFresh && cfg.handoffToken) {
      await completePairingSuccess(cfg.handoffToken, cfg.handoffRole || 'GUEST');
      return;
    }
    applyPairingSheetCopy(Boolean(cfg.bootstrapAdmin), isGuestExpiredState, cfg.tvName);
  } catch {
    // Cached TV address may have changed after router/TV restart: auto-discover on Wi-Fi
    if (waitBadge) waitBadge.textContent = 'Locating SoarTV on Wi-Fi...';
    const recovered = await ensureTvDiscovered(true);
    if (!recovered) {
      document.getElementById('statusDot')?.classList.add('offline');
      if (waitBadge) {
        waitBadge.textContent = 'Scan the TV QR code above or verify phone and TV are on the same Wi-Fi.';
      }
      return;
    }
  }

  try {
    const res = await remoteService.requestPairing(detectDeviceName(), getOrCreateClientId());
    activePairRequestId = res.requestId;
    const isBootstrap = Boolean(res.bootstrapAdmin || currentAuthConfig?.bootstrapAdmin);
    applyPairingSheetCopy(isBootstrap, isGuestExpiredState, currentAuthConfig?.tvName);
    if (waitBadge) {
      waitBadge.textContent = formatPairingSheetCopy(
        isBootstrap,
        isGuestExpiredState,
        currentAuthConfig?.tvName
      ).waitingStatus;
    }
    startPairingPollLoop();
  } catch (err) {
    if (waitBadge) {
      waitBadge.textContent = err instanceof Error ? err.message : 'Could not open pairing prompt on TV';
    }
  }
}

function startPairingPollLoop(): void {
  stopPairingPoll();
  if (!activePairRequestId) return;
  pairPollTimer = setInterval(async () => {
    if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return;
    if (!activePairRequestId) {
      stopPairingPoll();
      return;
    }
    try {
      const poll = await remoteService.pollPairing(activePairRequestId);
      const waitBadge = document.getElementById('pairPollStatusText');
      if (poll.status === 'approved' && poll.token && poll.role) {
        await completePairingSuccess(poll.token, poll.role);
      } else if (poll.status === 'dismissed') {
        activePairRequestId = '';
        stopPairingPoll();
        if (waitBadge) waitBadge.textContent = 'Prompt dismissed on TV. Tap Show QR on TV to try again.';
      } else if (poll.status === 'expired') {
        activePairRequestId = '';
        stopPairingPoll();
        if (waitBadge) waitBadge.textContent = 'Pairing code expired. Tap Show QR on TV for a fresh QR code.';
      }
    } catch {
      // Transient LAN hiccup; next poll will retry
    }
  }, 1500);
}

function renderGoogleAuthAvailability(cfg: AuthConfigResponse | null): void {
  const googleWrap = document.getElementById('googleAdminAuthWrap');
  if (!googleWrap) return;
  googleWrap.style.display = cfg && cfg.googleAuthEnabled && cfg.supabaseUrl ? 'flex' : 'none';
}

async function submitSixDigitPairCode(): Promise<void> {
  const input = document.getElementById('pairCodeInput') as HTMLInputElement | null;
  const code = input ? input.value.trim() : '';
  if (!/^\d{6}$/.test(code)) {
    showToast('Enter the 6-digit code shown on your TV');
    return;
  }
  if (!remoteService.getBaseUrl()) {
    await ensureTvDiscovered(true);
  }
  try {
    const res = await remoteService.verifyPairing({
      code,
      deviceName: detectDeviceName(),
    });
    if (input) input.value = '';
    await completePairingSuccess(res.token, res.role);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Invalid 6-digit code');
  }
}

async function signInWithGoogleAdmin(): Promise<void> {
  try {
    if (!remoteService.getBaseUrl()) {
      await ensureTvDiscovered(true);
    }
    if (!currentAuthConfig) {
      currentAuthConfig = await remoteService.getAuthConfig();
    }
    if (!currentAuthConfig.googleAuthEnabled || !currentAuthConfig.supabaseUrl) {
      showToast('Configure Supabase URL on TV first for Google Sign-In');
      return;
    }
    const webOrigin = remoteService.getBaseUrl() || window.location.origin;
    remoteService.startGoogleSignIn(currentAuthConfig.supabaseUrl, IS_NATIVE_APK, undefined, webOrigin);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Cannot reach TV for Google Sign-In');
  }
}

async function isCandidateUrlForSelectedTv(candidateUrl: string): Promise<boolean> {
  if (!candidateUrl) return false;
  if (!activeTvDeviceId || activeTvDeviceId.startsWith('lan:')) {
    return true;
  }
  try {
    const probe = new TvRemoteService(candidateUrl, undefined, {
      authToken: remoteService.getAuthToken(),
      timeoutMs: 1400,
    });
    const cfg = await probe.getAuthConfig(1400);
    return Boolean(cfg.tvDeviceId && cfg.tvDeviceId.trim() === activeTvDeviceId);
  } catch {
    return false;
  }
}

async function bootstrapConnectionAndAuth(
  opts: { silentOffline?: boolean; force?: boolean } = {}
): Promise<void> {
  const silent = Boolean(opts.silentOffline);
  const force = Boolean(opts.force);
  if (bootstrapInFlight) {
    bootstrapQueuedSilent = bootstrapQueuedSilent === null ? silent : bootstrapQueuedSilent && silent;
    if (force) bootstrapQueuedForce = true;
    return;
  }
  bootstrapInFlight = true;
  const mySeq = tvSwitchSeq;
  try {
    await bootstrapConnectionAndAuthInner(silent, mySeq);
  } finally {
    bootstrapInFlight = false;
    if (bootstrapQueuedSilent !== null || bootstrapQueuedForce) {
      const nextSilent = bootstrapQueuedSilent ?? true;
      const nextForce = bootstrapQueuedForce;
      bootstrapQueuedSilent = null;
      bootstrapQueuedForce = false;
      if (nextForce || !isPaired) {
        void bootstrapConnectionAndAuth({ silentOffline: nextSilent, force: nextForce });
      }
    }
  }
}

async function bootstrapConnectionAndAuthInner(silentOffline: boolean, mySeq: number): Promise<void> {
  syncApkDownloadLinks();

  // 1. Check if user opened a QR pairing link (`/?pair=<128-bit-secret>`)
  // IMPORTANT: Capture full href BEFORE replaceState cleans the address bar!
  const initialQrHref = extractInitialQrPairUrl(window.location.href);
  if (initialQrHref) {
    if (window.history && window.history.replaceState) {
      const cleanUrl = window.location.pathname + (IS_NATIVE_APK ? '?native=1' : '');
      window.history.replaceState(null, '', cleanUrl);
    }
    const ok = await handleScannedQrPayload(initialQrHref, true);
    if (ok) return;
  }

  // 2. Ensure TV endpoint is discovered on Wi-Fi automatically (never ask user for an IP)
  if (!remoteService.getBaseUrl()) {
    await ensureTvDiscovered(true);
    if (mySeq !== tvSwitchSeq) return;
  }

  // 3. Validate existing token (or same-phone Chrome->APK handoff token) via `/api/auth/config`
  try {
    if (!remoteService.getBaseUrl()) {
      throw new Error('TV not yet discovered');
    }
    const cfg = await remoteService.getAuthConfig(2200);
    if (mySeq !== tvSwitchSeq) return;
    currentAuthConfig = cfg;
    if (typeof cfg.screenOn === 'boolean') {
      lastKnownTvScreenOn = cfg.screenOn;
      updateTvPowerButtonUi();
    }
    if (cfg.tvName) {
      updateActiveTvNameUi(cfg.tvName, currentStatus?.tvModel || '');
    }
    persistHouseholdDirectoryCreds(cfg);
    recordActiveTvInDirectory({
      deviceId: cfg.tvDeviceId,
      tvName: cfg.tvName,
      roomName: cfg.tvRoom,
      platform: cfg.tvPlatform,
      brand: cfg.tvBrand,
      mdnsHost: cfg.mdnsHost,
      macAddress: cfg.tvMac,
    });
    renderGoogleAuthAvailability(cfg);
    if (cfg.paired && cfg.role) {
      const wasDisconnected =
        !isPaired || Boolean(document.getElementById('statusDot')?.classList.contains('offline'));
      isPaired = true;
      isGuestExpiredState = false;
      stopPostWakeReconnectLoop();
      document.getElementById('statusDot')?.classList.remove('offline');
      savePerTvToken(cfg.tvDeviceId || activeTvDeviceId, remoteService.getBaseUrl(), remoteService.getAuthToken(), cfg.role);
      try {
        nativeBridge?.setPreferredTvUrl?.(remoteService.getBaseUrl());
      } catch {
        // Ignore on older APK builds
      }
      applyRoleVisibility(cfg.role);
      setPairingOverlayVisible(false);
      updateFastInputPollingState();
      void wakeTvOnRemoteActivity();
      cachedSmartHomeDevices = loadCachedSmartHomeDevices(getActiveSmartHomeCacheKey());
      if (cachedSmartHomeDevices.length > 0) {
        smartHomeLoadState = 'ready';
        renderSmartHomeSection(cachedSmartHomeDevices);
      }
      await refreshStatus();
      if (mySeq !== tvSwitchSeq) return;
      void pollLiveState();
      void loadSmartHomeDevices(false);
      void refreshHouseholdTvDirectory(false);
      void loadGamingZone(false);
      if (cfg.role === 'ADMIN') {
        void refreshPairedDevices();
      }
      void checkRemoteApkUpdate(false);
      if (wasDisconnected && silentOffline) {
        showToast('TV connected');
      }
    } else if (cfg.handoffToken) {
      await completePairingSuccess(cfg.handoffToken, cfg.handoffRole || 'GUEST');
    } else {
      handleUnauthorizedTransition(Boolean(cfg.guestExpired));
    }
  } catch {
    if (mySeq !== tvSwitchSeq) return;
    document.getElementById('statusDot')?.classList.add('offline');
    lastKnownTvScreenOn = false;
    updateTvPowerButtonUi();
    // Cached TV address may be stale after power-cycle or DHCP change:
    // NEVER hijack to a DIFFERENT TV if the user explicitly selected `activeTvDeviceId`!
    const previousUrl = remoteService.getBaseUrl();
    if (nativeBridge && typeof nativeBridge.discoverTv === 'function') {
      try {
        const nativeFound = TvRemoteService.normalizeHostInput(nativeBridge.discoverTv(previousUrl) || '');
        if (nativeFound && nativeFound !== previousUrl) {
          const sameTv = await isCandidateUrlForSelectedTv(nativeFound);
          if (mySeq !== tvSwitchSeq) return;
          if (sameTv) {
            remoteService.setBaseUrl(nativeFound);
            writeStorage(STORAGE_BASE_URL, nativeFound);
            syncApkDownloadLinks();
            bootstrapQueuedSilent = silentOffline;
            bootstrapQueuedForce = true;
            return;
          }
        }
      } catch {
        // Fall through to Supabase / mDNS cascade
      }
    }
    const activeKnown = knownHouseholdTvs.find((t) => t.deviceId === activeTvDeviceId) || null;
    const hasNativeDiscovery = Boolean(nativeBridge && typeof nativeBridge.discoverTv === 'function');
    const resolved = await TvRemoteService.resolveReachableTv(
      activeKnown,
      remoteService.getBaseUrl() || previousUrl,
      getHouseholdDirectoryCreds(),
      undefined,
      { skipSlowSubnetScan: hasNativeDiscovery || silentOffline }
    );
    if (mySeq !== tvSwitchSeq) return;
    if (resolved && resolved.mode === 'lan' && resolved.baseUrl && resolved.baseUrl !== previousUrl) {
      const sameTv = await isCandidateUrlForSelectedTv(resolved.baseUrl);
      if (mySeq !== tvSwitchSeq) return;
      if (sameTv) {
        remoteService.setBaseUrl(resolved.baseUrl);
        writeStorage(STORAGE_BASE_URL, resolved.baseUrl);
        syncApkDownloadLinks();
        bootstrapQueuedSilent = silentOffline;
        bootstrapQueuedForce = true;
        return;
      }
    }
    const hasSavedToken = Boolean(remoteService.getAuthToken());
    if (!isPaired && shouldShowPairingOnOffline(hasSavedToken, silentOffline)) {
      setPairingOverlayVisible(true);
      updateOverlayStatusText(
        'Pair Companion Remote',
        'Tap Pair (Scan TV QR Code) below to connect to your TV automatically.'
      );
      if (nativeBridge && typeof nativeBridge.startNativeTvDiscovery === 'function') {
        nativeBridge.startNativeTvDiscovery(previousUrl);
      }
    }
  }
}

function openQrPairScanner(): void {
  void startQrScanner();
}

function openPairingOverlayManual(forceFresh: boolean = false): void {
  setPairingOverlayVisible(true);
  void requestTvPairPrompt(forceFresh);
}

function toggleFullscreen(): void {
  const doc = document as Document & {
    webkitFullscreenElement?: Element;
    webkitExitFullscreen?: () => void;
  };
  const el = doc.documentElement as HTMLElement & {
    webkitRequestFullscreen?: () => void;
  };
  if (!doc.fullscreenElement && !doc.webkitFullscreenElement) {
    if (el.requestFullscreen) el.requestFullscreen().catch(() => {});
    else if (el.webkitRequestFullscreen) el.webkitRequestFullscreen();
    showToast('Full-screen mode');
  } else {
    if (doc.exitFullscreen) doc.exitFullscreen().catch(() => {});
    else if (doc.webkitExitFullscreen) doc.webkitExitFullscreen();
  }
}

function dismissApkBanner(): void {
  const b = document.getElementById('apkInstallBanner');
  if (b) b.classList.add('hidden');
  try {
    sessionStorage.setItem('soartv_hide_apk_banner', '1');
  } catch {
    // Ignore
  }
}

function applyTheme(dark: boolean): void {
  const mode = dark ? 'dark' : 'light';
  document.documentElement.setAttribute('data-theme', mode);
  const meta = getThemeColorMeta(dark);
  const metaEl = document.getElementById('themeColorMeta') as HTMLMetaElement | null;
  if (metaEl) {
    metaEl.content = meta.themeColor;
  }
  if (nativeBridge && typeof nativeBridge.setSystemBarTheme === 'function') {
    try {
      nativeBridge.setSystemBarTheme(dark);
    } catch {
      // Ignore native bridge mismatch on older APKs
    }
  }
  const icon = document.getElementById('themeIcon');
  if (icon) {
    icon.innerHTML = dark
      ? '<path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z"/>'
      : '<circle cx="12" cy="12" r="4"/><path d="M12 2v2"/><path d="M12 20v2"/><path d="m4.93 4.93 1.41 1.41"/><path d="m17.66 17.66 1.41 1.41"/><path d="M2 12h2"/><path d="M20 12h2"/>';
  }
  const themeLbl = document.getElementById('themeToggleLabel');
  if (themeLbl) {
    themeLbl.textContent = dark ? 'Dark Theme' : 'Light Theme';
  }
}

function openSheet(sheetName: string): void {
  document.querySelectorAll('.sheet-overlay').forEach((el) => {
    if (el.id !== 'pairingOverlay') el.classList.remove('visible');
  });
  const el = document.getElementById(`sheet-${sheetName}`);
  if (el) el.classList.add('visible');
  if (sheetName === 'tvs') {
    editingTvDeviceId = '';
    confirmRemoveTvDeviceId = '';
    renderHouseholdTvSwitcher();
    toggleAddTvPanel(knownHouseholdTvs.length === 0);
    void refreshHouseholdTvDirectory(false);
  }
  if (sheetName === 'settings') {
    void checkRemoteApkUpdate(false);
    if (currentRole === 'ADMIN') {
      void refreshPairedDevices();
    }
  }
  if (sheetName === 'gaming-pc') {
    dynamicController?.syncGamingPcControllersSheet();
    void loadGamingZone(false);
  }
  if (sheetName === 'mirror-options') {
    dynamicController?.renderMirrorOptionsSheetBody();
    void refreshMirrorTabState();
  }
}

function resetRemotePasswordVisibility(): void {
  if (!isRemotePasswordVisible) return;
  isRemotePasswordVisible = false;
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  if (input && currentRemoteInputKind === 'password') {
    applyRemoteInputAttributes(input, 'password', false);
  }
  updatePasswordToggleUi(currentRemoteInputKind);
}

function closeSheet(sheetName: string): void {
  const el = document.getElementById(`sheet-${sheetName}`);
  if (el) el.classList.remove('visible');
  if (sheetName === 'tvs') {
    editingTvDeviceId = '';
    confirmRemoveTvDeviceId = '';
  }
  if (sheetName === 'search') {
    isSearchInputDirty = false;
    isComposingIme = false;
    resetRemotePasswordVisibility();
    updateFastInputPollingState();
  }
}

function closeAllSheets(): void {
  document.querySelectorAll('.sheet-overlay').forEach((el) => {
    if (el.id !== 'pairingOverlay') el.classList.remove('visible');
  });
  dynamicController?.stopControllerScanPolling();
  editingTvDeviceId = '';
  confirmRemoveTvDeviceId = '';
  isSearchInputDirty = false;
  isComposingIme = false;
  resetRemotePasswordVisibility();
  updateFastInputPollingState();
}

function handleSheetBackdropClick(ev: MouseEvent, sheetName: string): void {
  if (ev.target === ev.currentTarget) {
    closeSheet(sheetName);
  }
}

async function pollLiveState(): Promise<void> {
  if (!isPaired || !remoteService.getBaseUrl() || livePollInFlight) return;
  if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return;
  livePollInFlight = true;
  const mySeq = tvSwitchSeq;
  try {
    const live = await remoteService.getLiveState();
    if (mySeq !== tvSwitchSeq) return;
    document.getElementById('statusDot')?.classList.remove('offline');
    if (typeof live.screenOn === 'boolean') {
      lastKnownTvScreenOn = live.screenOn;
      updateTvPowerButtonUi();
    }
    if (typeof live.activeScreen === 'number' && currentStatus) {
      currentStatus.activeScreen = live.activeScreen;
    }
    dynamicController?.onLiveState(live);
    if (live.mirrorActive?.active || localCastEntries.length > 0) {
      void refreshMirrorTabState();
    }
    renderFocusedInputState(live.focusedInput);
    renderActiveTvModal(live.activeModal);
  } catch (err) {
    if (err instanceof RemoteUnauthorizedError) {
      return;
    }
    // Older TV server without /api/live falls back gracefully to regular /api/status polling
  } finally {
    livePollInFlight = false;
  }
}

function scheduleLiveBurstPolls(): void {
  setTimeout(() => void pollLiveState(), 220);
  setTimeout(() => void pollLiveState(), 650);
  setTimeout(() => void pollLiveState(), 1350);
  setTimeout(() => void pollLiveState(), 2250);
}

function updateFastInputPollingState(): void {
  const sheetOpen = Boolean(document.getElementById('sheet-search')?.classList.contains('visible'));
  const modalOpen = Boolean(activeTvModal?.active);
  const isHidden = typeof document !== 'undefined' && document.visibilityState === 'hidden';
  const targetMs = resolveLivePollIntervalMs(
    isPaired,
    isHidden,
    Boolean(sheetOpen || activeFocusedInput?.active || modalOpen)
  );
  if (targetMs === livePollIntervalActiveMs && (targetMs === 0 ? !fastInputPollTimer : Boolean(fastInputPollTimer))) {
    return;
  }
  if (fastInputPollTimer) {
    clearInterval(fastInputPollTimer);
    fastInputPollTimer = null;
  }
  livePollIntervalActiveMs = targetMs;
  if (targetMs > 0) {
    fastInputPollTimer = setInterval(() => {
      void pollLiveState();
    }, targetMs);
  }
}

function wakeTvOnRemoteActivity(): void {
  if (!isPaired || !remoteService.getBaseUrl()) return;
  const now = Date.now();
  if (now - lastAutoWakeAtMs < 4000) return;
  lastAutoWakeAtMs = now;
  void remoteService.wakeTv();
}

function stopPostWakeReconnectLoop(): void {
  if (postWakeReconnectTimer) {
    clearInterval(postWakeReconnectTimer);
    postWakeReconnectTimer = null;
  }
}

function sendNativeWolPacket(mac: string, tvHost: string): boolean {
  if (!mac || !nativeBridge) return false;
  try {
    if (typeof nativeBridge.sendWakeOnLanToHost === 'function') {
      return nativeBridge.sendWakeOnLanToHost(mac, tvHost);
    }
    if (typeof nativeBridge.sendWakeOnLan === 'function') {
      return nativeBridge.sendWakeOnLan(mac);
    }
  } catch {
    // Ignore native bridge error
  }
  return false;
}

/**
 * Rapidly polls for TV HTTP readiness after waking the TV (LAN or Wake-on-LAN)
 * so the Companion Remote transitions seamlessly to Connected/Awake in minimal time.
 */
function startPostWakeReconnectLoop(wolMac: string = '', wolHost: string = ''): void {
  stopPostWakeReconnectLoop();
  let attempts = 0;
  let retryWolSent = false;
  const maxAttempts = 22;
  const tick = () => {
    if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return;
    attempts++;
    const dotOffline = Boolean(document.getElementById('statusDot')?.classList.contains('offline'));
    if (isPaired && !dotOffline && lastKnownTvScreenOn === true) {
      stopPostWakeReconnectLoop();
      return;
    }
    if (attempts > maxAttempts) {
      stopPostWakeReconnectLoop();
      return;
    }
    // Send one silent follow-up WoL burst around ~1.2s in case Wi-Fi DTIM dropped the first frame
    if (!retryWolSent && attempts === 2 && wolMac && dotOffline) {
      retryWolSent = true;
      sendNativeWolPacket(wolMac, wolHost);
    }
    if (!isPaired) {
      void bootstrapConnectionAndAuth({ silentOffline: true });
    } else {
      void pollLiveState();
      void refreshStatus();
    }
  };
  setTimeout(tick, 350);
  setTimeout(tick, 750);
  postWakeReconnectTimer = setInterval(tick, 1000);
}

async function toggleTvPower(): Promise<void> {
  dismissOkIdleHintForSession();
  if (typeof navigator !== 'undefined' && navigator.vibrate) {
    navigator.vibrate(14);
  }
  if (activeRealtimeBridge) {
    activeRealtimeBridge.sendKey('power');
    showToast('Sent Power command to TV');
    return;
  }

  const mac = getActiveTvMacAddress();
  const baseUrl = remoteService.getBaseUrl();
  const tvOffline = Boolean(document.getElementById('statusDot')?.classList.contains('offline'));
  const shouldWake = lastKnownTvScreenOn === false || tvOffline;

  if (!shouldWake && isPaired && baseUrl) {
    const res = await remoteService.setTvPower('off', 3500);
    if (res.ok) {
      lastKnownTvScreenOn = false;
      updateTvPowerButtonUi();
      showToast('Turning TV off...');
      setTimeout(() => void pollLiveState(), 1100);
      return;
    }
    if (res.message && res.message !== 'TV unreachable') {
      showToast(res.message);
      return;
    }
    // Fall through to immediate parallel wake if TV was already asleep/unreachable
  }

  // Fast Parallel Wake: fire native UDP Wake-on-LAN burst (broadcast + unicast) AND bounded HTTP /api/power
  // simultaneously at t=0ms — never blocking WoL behind a dead TCP timeout when the TV is in standby.
  const wolSent = sendNativeWolPacket(mac, baseUrl);
  if (wolSent) {
    showToast('Waking TV...');
    startPostWakeReconnectLoop(mac, baseUrl);
  }

  if (baseUrl && (isPaired || remoteService.getAuthToken())) {
    const wakeRes = await remoteService.setTvPower('on', 1800);
    if (wakeRes.ok) {
      lastKnownTvScreenOn = true;
      updateTvPowerButtonUi();
      if (!wolSent) {
        showToast('Waking TV...');
      }
      startPostWakeReconnectLoop(mac, baseUrl);
      return;
    }
  }

  if (wolSent) {
    return;
  }

  showToast(
    mac
      ? 'TV is in deep standby — wake with TV remote or use Ethernet Wake-on-LAN'
      : 'TV is asleep or offline — wake with TV remote once to save its Wake-on-LAN address'
  );
}

function renderActiveTvModal(incoming?: TvActiveModal | null): void {
  const overlay = document.getElementById('sheet-tv-modal');
  const pairingOpen = Boolean(document.getElementById('pairingOverlay')?.classList.contains('visible'));
  const decision = resolveMirroredModalVisibility(incoming, dismissedTvModalId, pairingOpen);

  if (!incoming || !incoming.active) {
    activeTvModal = null;
    dismissedTvModalId = '';
    lastRenderedTvModalSig = '';
    overlay?.classList.remove('visible');
    updateFastInputPollingState();
    return;
  }

  activeTvModal = incoming;
  if (dynamicController?.isActiveAndHandlingModal()) {
    overlay?.classList.remove('visible');
    updateFastInputPollingState();
    return;
  }
  if (!decision.visible) {
    overlay?.classList.remove('visible');
    updateFastInputPollingState();
    return;
  }

  const sig = JSON.stringify(incoming);
  if (sig !== lastRenderedTvModalSig) {
    lastRenderedTvModalSig = sig;
    const titleEl = document.getElementById('tvModalTitle');
    const subEl = document.getElementById('tvModalSub');
    const codeRow = document.getElementById('tvModalCodeRow');
    const codeText = document.getElementById('tvModalCodeText');
    const urlBtn = document.getElementById('tvModalOpenUrlBtn');
    const urlLbl = document.getElementById('tvModalOpenUrlLabel');
    const actionsEl = document.getElementById('tvModalActionsList');

    if (titleEl) titleEl.textContent = incoming.title || 'Action on TV';
    if (subEl) {
      subEl.textContent = incoming.subtitle || '';
      subEl.style.display = incoming.subtitle ? 'block' : 'none';
    }
    if (codeRow && codeText) {
      const hasCode = Boolean(incoming.code && incoming.code.trim());
      codeRow.style.display = hasCode ? 'flex' : 'none';
      if (hasCode) codeText.textContent = incoming.code!.trim();
    }
    if (urlBtn && urlLbl) {
      const hasUrl = Boolean(incoming.url && incoming.url.startsWith('https://'));
      urlBtn.style.display = hasUrl ? 'inline-flex' : 'none';
      if (hasUrl) {
        urlLbl.textContent = incoming.primaryUrlLabel || 'Open in Browser';
      }
    }
    if (actionsEl) {
      const actions = Array.isArray(incoming.actions) ? incoming.actions : [];
      actionsEl.innerHTML = actions
        .map((act) => {
          const styleCls =
            act.style === 'primary'
              ? 'btn pill-focus'
              : act.style === 'blue'
                ? 'btn btn-blue'
                : act.style === 'danger'
                  ? 'btn btn-danger'
                  : 'btn';
          return `<button class="${styleCls}" style="border-radius:999px; padding:11.5px 16px;" onclick="triggerTvModalAction('${escapeAttr(act.id)}')">${escapeHtml(act.label)}</button>`;
        })
        .join('');
    }
  }
  overlay?.classList.add('visible');
  updateFastInputPollingState();
}

function dismissMirroredTvModalLocally(): void {
  if (activeTvModal) {
    dismissedTvModalId = (activeTvModal.id || activeTvModal.title || '').trim();
  }
  document.getElementById('sheet-tv-modal')?.classList.remove('visible');
}

function handleTvModalBackdropClick(ev: MouseEvent): void {
  if (ev.target === ev.currentTarget) {
    dismissMirroredTvModalLocally();
  }
}

async function copyTvModalCode(): Promise<void> {
  const code = activeTvModal?.code?.trim() || '';
  if (!code) return;
  const ok = await writeToPhoneClipboard(code);
  showToast(ok ? `Copied code: ${code}` : code);
}

async function openTvModalExternalLink(): Promise<void> {
  const url = activeTvModal?.url?.trim() || '';
  if (!url || !url.startsWith('https://')) return;
  const code = activeTvModal?.code?.trim() || '';
  if (code) {
    await writeToPhoneClipboard(code);
    showToast(`Copied ${code} · Opening browser...`);
  } else {
    showToast('Opening link in browser...');
  }
  if (nativeBridge && typeof nativeBridge.openExternalUrl === 'function') {
    nativeBridge.openExternalUrl(url);
    return;
  }
  try {
    window.open(url, '_blank', 'noopener');
  } catch {
    window.location.href = url;
  }
}

async function triggerTvModalAction(actionId: string): Promise<void> {
  if (!actionId) return;
  const ok = await remoteService.executeModalAction(actionId);
  if (ok) {
    if (actionId === 'dismiss' || actionId.startsWith('pair_') || actionId.startsWith('lg_choice:') || actionId.startsWith('menu_pick:') || actionId === 'sleep_save' || actionId === 'stremio_manual') {
      document.getElementById('sheet-tv-modal')?.classList.remove('visible');
    }
    scheduleLiveBurstPolls();
    setTimeout(() => void refreshStatus(), 400);
  }
}

function updateCopyTvInputButtonVisibility(): void {
  const copyBtn = document.getElementById('copyTvInputBtn');
  if (!copyBtn) return;
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  const isPwd = Boolean(activeFocusedInput?.active && activeFocusedInput.isPassword);
  const hasText = Boolean(!isPwd && ((input && input.value.length > 0) || activeFocusedInput?.text));
  copyBtn.style.display = hasText ? 'inline-flex' : 'none';
}

function applyRemoteInputAttributes(
  input: HTMLInputElement,
  kind: TvInputKind,
  passwordVisible: boolean
): void {
  const attrs = resolveRemoteInputAttrs(kind, passwordVisible);
  const sig = `${attrs.type}|${attrs.inputMode}|${attrs.autocomplete}|${attrs.autocorrect}|${attrs.autocapitalize}|${attrs.spellcheck ? 1 : 0}|${attrs.enterKeyHint}|${attrs.name}`;
  if (sig === lastAppliedInputAttrsSig) return;
  lastAppliedInputAttrsSig = sig;
  if (input.type !== attrs.type) input.type = attrs.type;
  input.inputMode = attrs.inputMode;
  input.name = attrs.name;
  input.setAttribute('autocomplete', attrs.autocomplete);
  input.setAttribute('autocorrect', attrs.autocorrect);
  input.setAttribute('autocapitalize', attrs.autocapitalize);
  input.spellcheck = attrs.spellcheck;
  input.setAttribute('spellcheck', attrs.spellcheck ? 'true' : 'false');
  input.setAttribute('enterkeyhint', attrs.enterKeyHint);
}

function updatePasswordToggleUi(kind: TvInputKind): void {
  const btn = document.getElementById('togglePasswordVisBtn');
  const icon = document.getElementById('togglePasswordVisIcon');
  if (!btn) return;
  const show = kind === 'password';
  btn.style.display = show ? 'inline-flex' : 'none';
  if (!show) return;
  const label = isRemotePasswordVisible ? 'Hide password' : 'Show password';
  btn.setAttribute('title', label);
  btn.setAttribute('aria-label', label);
  btn.setAttribute('aria-pressed', isRemotePasswordVisible ? 'true' : 'false');
  if (icon) {
    icon.innerHTML = isRemotePasswordVisible ? EYE_OFF_SVG : EYE_OPEN_SVG;
  }
}

function toggleRemotePasswordVisibility(): void {
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  if (!input || currentRemoteInputKind !== 'password') return;
  const selStart = input.selectionStart;
  const selEnd = input.selectionEnd;
  isRemotePasswordVisible = !isRemotePasswordVisible;
  applyRemoteInputAttributes(input, 'password', isRemotePasswordVisible);
  updatePasswordToggleUi('password');
  input.focus();
  if (typeof selStart === 'number' && typeof selEnd === 'number') {
    try {
      input.setSelectionRange(selStart, selEnd);
    } catch {
      // Ignore non-selectable input types
    }
  }
}

function toggleFieldPasswordVisibility(inputId: string, btnId: string): void {
  const input = document.getElementById(inputId) as HTMLInputElement | null;
  const btn = document.getElementById(btnId);
  if (!input || !btn) return;
  const nextVisible = input.type === 'password';
  const selStart = input.selectionStart;
  const selEnd = input.selectionEnd;
  input.type = nextVisible ? 'text' : 'password';
  const label = nextVisible ? 'Hide text' : 'Show text';
  btn.setAttribute('title', label);
  btn.setAttribute('aria-label', label);
  btn.setAttribute('aria-pressed', nextVisible ? 'true' : 'false');
  const svg = btn.querySelector('svg');
  if (svg) svg.innerHTML = nextVisible ? EYE_OFF_SVG : EYE_OPEN_SVG;
  input.focus();
  if (typeof selStart === 'number' && typeof selEnd === 'number') {
    try {
      input.setSelectionRange(selStart, selEnd);
    } catch {
      // Ignore
    }
  }
}

function updateEmailDomainBarVisibility(kind: TvInputKind = currentRemoteInputKind): void {
  const bar = document.getElementById('emailDomainBar');
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  if (!bar) return;
  const visible = shouldShowEmailDomainChips(kind, activeFocusedInput, input ? input.value : '');
  bar.style.display = visible ? 'flex' : 'none';
}

function insertEmailDomain(domain: string): void {
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  if (!input) return;
  const nextVal = applyEmailDomainSuggestion(input.value, domain);
  input.value = nextVal;
  input.focus();
  try {
    input.setSelectionRange(nextVal.length, nextVal.length);
  } catch {
    // Ignore email input selection restrictions on older WebViews
  }
  lastLocalEditAtMs = Date.now();
  isSearchInputDirty = true;
  updateCopyTvInputButtonVisibility();
  updateEmailDomainBarVisibility(currentRemoteInputKind);
  scheduleLiveTvMirror(true);
}

function renderFocusedInputState(incoming?: TvFocusedInput | null): void {
  const active = Boolean(incoming && incoming.active);
  activeFocusedInput = active && incoming ? incoming : null;

  const cue = formatFocusedInputCue(activeFocusedInput);
  const banner = document.getElementById('liveInputBanner');
  const appEl = document.getElementById('liveInputAppLabel');
  const previewEl = document.getElementById('liveInputPreview');
  const bannerCopyBtn = document.getElementById('liveInputCopyBtn');
  const searchOrb = document.getElementById('openSearchSheetBtn');

  if (searchOrb) {
    searchOrb.classList.toggle('has-live-input', cue.visible);
  }
  if (banner) {
    banner.classList.toggle('visible', cue.visible && !dynamicController?.isActiveAndHandlingFocusedInput());
  }
  if (appEl && cue.visible) {
    appEl.textContent = `${cue.appLabel} · TV Input`;
  }
  if (previewEl && cue.visible) {
    previewEl.textContent = cue.previewText;
  }
  if (bannerCopyBtn) {
    bannerCopyBtn.style.display = cue.canCopy ? 'inline-flex' : 'none';
  }

  const inputKind = classifyRemoteInputContext(activeFocusedInput, currentStatus?.activeScreen ?? 1);
  if (inputKind !== 'password') {
    isRemotePasswordVisible = false;
  }
  currentRemoteInputKind = inputKind;

  const primaryState = resolvePrimarySubmitButtonState(inputKind);
  const titleEl = document.getElementById('searchSheetTitle');
  const subEl = document.getElementById('searchSheetSub');
  const primaryBtn = document.getElementById('searchPrimaryBtn');
  const primaryIcon = document.getElementById('searchPrimaryIcon');
  const primaryLabel = document.getElementById('searchPrimaryLabel');
  const clearBtn = document.getElementById('clearTvInputBtn');
  const geminiBtn = document.getElementById('geminiSearchBtn');
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  const activelyTyping = isComposingIme || liveMirrorInFlight || Date.now() - lastLocalEditAtMs < 1400;

  if (primaryIcon) {
    primaryIcon.style.display = primaryState.showSearchIcon ? 'inline-block' : 'none';
  }
  if (primaryLabel) {
    primaryLabel.textContent = primaryState.label;
    primaryLabel.style.display = primaryState.label ? 'inline' : 'none';
  }
  if (primaryBtn) {
    primaryBtn.setAttribute('aria-label', primaryState.ariaLabel);
    primaryBtn.setAttribute('title', primaryState.ariaLabel);
  }

  if (active && activeFocusedInput) {
    const appName = (activeFocusedInput.appLabel || '').trim() || 'TV';
    if (titleEl) titleEl.textContent = `Typing in ${appName}`;
    if (subEl) {
      subEl.style.display = 'block';
      subEl.textContent =
        inputKind === 'password'
          ? 'Password field · Typing mirrors live to TV'
          : inputKind === 'email'
            ? 'Email field · Typing mirrors live to TV'
            : 'Live sync · Typing mirrors straight to TV';
    }
    if (clearBtn) clearBtn.style.display = 'inline-flex';
    if (geminiBtn) geminiBtn.style.display = 'none';
    if (input) {
      applyRemoteInputAttributes(input, inputKind, isRemotePasswordVisible);
      input.placeholder =
        inputKind === 'password'
          ? 'Type password for TV...'
          : inputKind === 'email'
            ? activeFocusedInput.hint || 'Enter email address...'
            : activeFocusedInput.hint || `Type in ${appName}...`;
      const decision = resolveTvInputSyncDecision(
        lastSyncedTvInputSig,
        activeFocusedInput,
        isSearchInputDirty || activelyTyping
      );
      if (decision.shouldSync) {
        input.value = decision.nextValue;
        lastSyncedTvInputSig = decision.nextSig;
        lastMirroredTvText = decision.nextValue;
      }
    }
  } else {
    lastSyncedTvInputSig = '';
    if (titleEl) titleEl.textContent = 'Keyboard & AI Search';
    if (subEl) subEl.style.display = 'none';
    if (clearBtn) clearBtn.style.display = 'none';
    if (geminiBtn) geminiBtn.style.display = 'inline-flex';
    if (input) {
      applyRemoteInputAttributes(input, 'search', false);
      input.placeholder = 'Type or search on TV...';
    }
  }

  updatePasswordToggleUi(inputKind);
  updateEmailDomainBarVisibility(inputKind);
  updateCopyTvInputButtonVisibility();
  updateFastInputPollingState();
}

function flushLiveTvMirror(textToSend: string): void {
  const hasFocused = Boolean(activeFocusedInput?.active);
  const onSearch = Boolean(currentStatus && currentStatus.activeScreen === 0);
  const decision = resolveLiveMirrorDecision(textToSend, lastMirroredTvText, hasFocused, onSearch);
  if (!decision.shouldMirror) return;

  if (liveMirrorInFlight) {
    liveMirrorQueuedText = decision.value;
    return;
  }

  liveMirrorInFlight = true;
  const sentValue = decision.value;
  const subEl = document.getElementById('searchSheetSub');
  void remoteService
    .updateTvInputField(sentValue, false)
    .then((ok) => {
      if (ok) {
        lastMirroredTvText = sentValue;
        isSearchInputDirty = false;
        if (activeFocusedInput?.active && !activeFocusedInput.isPassword) {
          activeFocusedInput = { ...activeFocusedInput, text: sentValue };
          lastSyncedTvInputSig = buildTvInputSyncSignature(activeFocusedInput);
        }
        if (subEl && activeFocusedInput?.active) {
          const appName = (activeFocusedInput.appLabel || '').trim() || 'TV';
          subEl.textContent = activeFocusedInput.isPassword
            ? `Synced live to ${appName} password field`
            : `Synced live to ${appName}`;
        }
      }
    })
    .finally(() => {
      liveMirrorInFlight = false;
      if (liveMirrorQueuedText !== null) {
        const nextVal = liveMirrorQueuedText;
        liveMirrorQueuedText = null;
        if (nextVal !== lastMirroredTvText) {
          flushLiveTvMirror(nextVal);
        }
      }
    });
}

function scheduleLiveTvMirror(immediate: boolean = false): void {
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  if (!input) return;
  const val = input.value;
  if (liveMirrorTimer) {
    clearTimeout(liveMirrorTimer);
    liveMirrorTimer = null;
  }
  if (immediate) {
    flushLiveTvMirror(val);
    return;
  }
  liveMirrorTimer = setTimeout(() => {
    liveMirrorTimer = null;
    const latest = document.getElementById('remoteTextInput') as HTMLInputElement | null;
    if (latest) flushLiveTvMirror(latest.value);
  }, 55);
}

function clearTvInputField(): void {
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  if (input) {
    input.value = '';
    input.focus();
  }
  lastLocalEditAtMs = Date.now();
  isSearchInputDirty = true;
  updateCopyTvInputButtonVisibility();
  scheduleLiveTvMirror(true);
}

function openSearchSheet(): void {
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  isSearchInputDirty = false;
  isComposingIme = false;
  isRemotePasswordVisible = false;
  lastLocalEditAtMs = 0;
  renderFocusedInputState(activeFocusedInput);
  if (activeFocusedInput?.active && input) {
    const initial = activeFocusedInput.isPassword ? '' : activeFocusedInput.text || '';
    input.value = initial;
    lastMirroredTvText = initial;
    lastSyncedTvInputSig = buildTvInputSyncSignature(activeFocusedInput);
  } else if (currentStatus && currentStatus.activeScreen === 0 && input && !input.value) {
    lastMirroredTvText = '';
  }
  updateEmailDomainBarVisibility(currentRemoteInputKind);
  updateCopyTvInputButtonVisibility();
  openSheet('search');
  updateFastInputPollingState();
  // Refresh status immediately so any text already on the TV populates the phone box right away
  void refreshStatus().then(() => {
    const el = document.getElementById('remoteTextInput') as HTMLInputElement | null;
    if (
      el &&
      activeFocusedInput?.active &&
      !isSearchInputDirty &&
      !isComposingIme &&
      Date.now() - lastLocalEditAtMs > 1200
    ) {
      const freshVal = activeFocusedInput.isPassword ? '' : activeFocusedInput.text || '';
      if (el.value !== freshVal) {
        el.value = freshVal;
        lastMirroredTvText = freshVal;
        lastSyncedTvInputSig = buildTvInputSyncSignature(activeFocusedInput);
        updateEmailDomainBarVisibility(currentRemoteInputKind);
        updateCopyTvInputButtonVisibility();
        try {
          el.setSelectionRange(freshVal.length, freshVal.length);
        } catch {
          // Ignore non-selectable input types
        }
      }
    }
  });
  setTimeout(() => {
    const el = document.getElementById('remoteTextInput') as HTMLInputElement | null;
    if (el) {
      el.focus();
      try {
        const len = el.value.length;
        el.setSelectionRange(len, len);
      } catch {
        // Ignore non-selectable input types
      }
    }
  }, 120);
}

async function toggleTheme(): Promise<void> {
  const currentDark = document.documentElement.getAttribute('data-theme') !== 'light';
  localThemeOverride = !currentDark;
  applyTheme(localThemeOverride);
  await sendKey('theme');
  showToast(localThemeOverride ? 'Dark Twilight Aurora' : 'Light Pearl Glass');
}

function getBackButtonSide(): BackButtonSide {
  return resolveBackButtonSide(readStorage(STORAGE_BACK_BTN_SIDE));
}

function applyBackButtonSide(side: BackButtonSide): void {
  const clean = resolveBackButtonSide(side);
  const row = document.getElementById('thumbNavRow');
  if (row) {
    row.setAttribute('data-back-side', clean);
  }
  document.getElementById('backSideLeftBtn')?.classList.toggle('active', clean === 'left');
  document.getElementById('backSideRightBtn')?.classList.toggle('active', clean === 'right');
}

function setBackButtonSide(side: BackButtonSide): void {
  const clean = resolveBackButtonSide(side);
  writeStorage(STORAGE_BACK_BTN_SIDE, clean);
  applyBackButtonSide(clean);
  showToast(clean === 'right' ? 'Back button moved to Right' : 'Back button moved to Left');
}

function syncActiveDockTabUi(tab: UnifiedDockTabId): void {
  document.querySelectorAll<HTMLElement>('.dock-tab').forEach((btn) => {
    btn.classList.toggle('active', btn.dataset.tab === tab);
  });
}

function syncUnifiedDockVisibility(): void {
  const visibleTabs = resolveUnifiedDockTabs(currentStatus?.enabledTabs, currentRole);
  const allTabs: UnifiedDockTabId[] = ['home', 'apps', 'gaming', 'mirror', 'smarthome', 'settings'];
  for (const tab of allTabs) {
    const visible = visibleTabs.includes(tab);
    document.querySelectorAll<HTMLElement>(`.dock-tab[data-tab="${tab}"]`).forEach((el) => {
      el.style.display = visible ? '' : 'none';
    });
  }
  const dock = document.getElementById('bottomDock');
  if (dock) {
    dock.classList.toggle('six-tabs', visibleTabs.length >= 6);
  }
  const shLabel = document.getElementById('dockSmartHomeLabel');
  if (shLabel) {
    shLabel.textContent = visibleTabs.length >= 6 ? 'Smart' : 'Smart Home';
  }
  const curTab = dynamicController?.getActiveDockTab() || 'home';
  if (!visibleTabs.includes(curTab)) {
    syncActiveDockTabUi('home');
    dynamicController?.handleDockTabTap('home');
  } else {
    syncActiveDockTabUi(curTab);
  }
}

function selectUnifiedDockTab(tab: UnifiedDockTabId): void {
  dismissOkIdleHintForSession();
  if (typeof navigator !== 'undefined' && navigator.vibrate) {
    navigator.vibrate(8);
  }
  dynamicController?.handleDockTabTap(tab);
  if (tab === 'gaming') void loadGamingZone(false);
  if (tab === 'smarthome') {
    if (cachedSmartHomeDevices.length === 0) {
      cachedSmartHomeDevices = loadCachedSmartHomeDevices(getActiveSmartHomeCacheKey());
      smartHomeLoadState = cachedSmartHomeDevices.length > 0 ? 'ready' : 'loading';
      renderSmartHomeSection(cachedSmartHomeDevices);
    }
    void loadSmartHomeDevices(false);
  }
  if (tab === 'mirror') void refreshMirrorTabState();
  scheduleLiveBurstPolls();
  void refreshStatus();
}

function toggleRemoteDynamicSearch(): void {
  if (typeof navigator !== 'undefined' && navigator.vibrate) {
    navigator.vibrate(8);
  }
  dynamicController?.toggleRemoteSearch();
}

function switchTab(tabId: string): void {
  const map: Record<string, UnifiedDockTabId> = {
    home: 'home',
    apps: 'apps',
    gaming: 'gaming',
    mirror: 'mirror',
    cast: 'mirror',
    smarthome: 'smarthome',
    settings: 'settings',
  };
  const target = map[tabId] || 'home';
  selectUnifiedDockTab(target);
}

function startVoiceTranscriptForDynamic(onTranscript: (text: string) => void): void {
  const SpeechRec = window.SpeechRecognition || window.webkitSpeechRecognition;
  if (!SpeechRec) {
    const manual = prompt('Speak or type what to search on TV:');
    if (manual && manual.trim()) {
      onTranscript(manual.trim());
    }
    return;
  }
  const rec = new SpeechRec();
  rec.lang = 'en-US';
  rec.interimResults = false;
  showToast('Listening...');
  rec.onresult = (e) => {
    const transcript = (e.results[0]?.[0]?.transcript || '').trim();
    if (transcript) {
      showToast(`"${transcript}"`);
      onTranscript(transcript);
    }
  };
  rec.onerror = () => {};
  rec.onend = () => {};
  rec.start();
}

function initDynamicController(): void {
  const bridge: DynamicHostBridge = {
    getService: () => remoteService,
    getStatus: () => currentStatus,
    getRole: () => currentRole,
    getGamingStatus: () => cachedGamingStatus,
    getShowHiddenGames: () => showHiddenGames,
    getSmartHomeDevices: () =>
      currentStatus && Array.isArray(currentStatus.smartHome) && currentStatus.smartHome.length > 0
        ? currentStatus.smartHome
        : cachedSmartHomeDevices,
    getSmartHomeLoadState: () => smartHomeLoadState,
    refreshSmartHome: (showFeedback: boolean) => {
      void loadSmartHomeDevices(showFeedback);
    },
    getMirrorStatus: () => cachedMirrorStatus,
    refreshMirrorState: () => {
      void refreshMirrorTabState();
    },
    isNativeScreenMirrorSupported: () => Boolean(nativeBridge?.isNativeScreenMirrorSupported?.()),
    isNativeMirrorRunning: () => nativeMirrorRunning,
    isNotificationPrivacyGranted: () => Boolean(nativeBridge?.isNotificationPrivacyGranted?.()),
    getMirrorQuality: () => mirrorQualityPref,
    getMirrorAudioEnabled: () => mirrorAudioPref,
    getLocalCastAlbumState: () => buildLocalCastAlbumSnapshot(),
    navigateCastAlbum: (delta: number) => {
      void navigateCastAlbum(delta);
    },
    jumpToCastAlbumIndex: (index: number) => {
      void jumpToCastAlbumIndex(index);
    },
    toggleCastSlideshow: () => {
      toggleCastSlideshow();
    },
    seekCastVideoToMs: (positionMs: number) => {
      void seekCastVideoToMs(positionMs);
    },
    sendCastZoom: (scale: number, panX: number, panY: number) => {
      void remoteService.mirrorAction(scale <= 1.01 ? 'zoom_reset' : 'zoom', {
        scale,
        panX,
        panY,
      });
    },
    openMirrorOptionsSheet: () => {
      dynamicController?.renderMirrorOptionsSheetBody();
      openSheet('mirror-options');
    },
    isNativeApk: () => IS_NATIVE_APK,
    isDynamicTabActive: () => true,
    onActiveDockTabChanged: (tab: UnifiedDockTabId) => {
      syncActiveDockTabUi(tab);
    },
    onRemoteSearchStateChanged: (open: boolean) => {
      const btn = document.getElementById('openSearchSheetBtn');
      if (btn) {
        btn.classList.toggle('is-active', open);
        btn.setAttribute('aria-pressed', open ? 'true' : 'false');
      }
    },
    sendKey: (key: string) => {
      void sendKey(key as RemoteKeyName);
    },
    launchApp: (pkg: string) => {
      void launchApp(pkg);
    },
    toggleTvPower: () => {
      void toggleTvPower();
    },
    runSmartRoutine: (routineId: SmartHomeRoutineId) => {
      void runSmartRoutine(routineId);
    },
    toggleSmartDevice: (deviceId: string) => {
      void toggleDevice(deviceId);
    },
    openSmartDeviceSheet: (deviceId: string) => {
      selectSmartDevice(deviceId);
    },
    wakeGamingLaptop: () => {
      void wakeGamingLaptop();
    },
    openGamingPcSheet: () => {
      openSheet('gaming-pc');
    },
    openSmartRoutinesSheet: () => {
      openSheet('routines');
    },
    getLocalAppIconDataUri:
      nativeBridge && typeof nativeBridge.getLocalAppIconDataUri === 'function'
        ? (tvPkg: string, appLabel: string) => {
            try {
              return nativeBridge.getLocalAppIconDataUri!(tvPkg, appLabel) || '';
            } catch {
              return '';
            }
          }
        : undefined,
    unlockWithBiometricOrSheet: () => {
      if (nativeBridge && nativeBridge.isBiometricAvailable() && nativeBridge.hasSavedPcUnlockPin()) {
        unlockPcWithFingerprint();
      } else {
        openSheet('gaming-pc');
      }
    },
    launchGamingItem: (gameId: string, title: string) => {
      void launchGamingItem(gameId, title);
    },
    refreshGamingStatus: async (force?: boolean) => {
      await loadGamingZone(Boolean(force));
      return cachedGamingStatus;
    },
    openTvModalExternalLink: () => {
      void openTvModalExternalLink();
    },
    copyTvModalCode: () => {
      void copyTvModalCode();
    },
    triggerTvModalAction: (actionId: string) => {
      void triggerTvModalAction(actionId);
    },
    startVoiceSearch: (onTranscript: (text: string) => void) => {
      startVoiceTranscriptForDynamic(onTranscript);
    },
    showToast: (message: string) => {
      showToast(message);
    },
    saveScreenshotNative:
      nativeBridge && typeof nativeBridge.saveScreenshotToGallery === 'function'
        ? (base64Png: string, filename: string) => {
            try {
              const raw = nativeBridge.saveScreenshotToGallery!(base64Png, filename);
              return raw ? (JSON.parse(raw) as { ok: boolean; uri?: string; displayName?: string }) : null;
            } catch {
              return null;
            }
          }
        : undefined,
    shareScreenshotNative:
      nativeBridge && typeof nativeBridge.shareSavedScreenshot === 'function'
        ? (uri: string) => {
            try {
              nativeBridge.shareSavedScreenshot!(uri);
            } catch {
              // Ignore native share exception
            }
          }
        : undefined,
    readStorage: (key: string) => readStorage(key),
    writeStorage: (key: string, val: string) => writeStorage(key, val),
  };
  dynamicController = new DynamicTabController(bridge);
}

async function sendKey(key: RemoteKeyName): Promise<void> {
  dismissOkIdleHintForSession();
  if (typeof navigator !== 'undefined' && navigator.vibrate) {
    navigator.vibrate(key === 'hold_ok' ? [18, 30, 18] : 10);
  }
  if (activeRealtimeBridge) {
    activeRealtimeBridge.sendKey(key);
    return;
  }
  const ok = await remoteService.sendKey(key);
  if (!ok && !isPaired) return;
  if (key === 'users' || key === 'sideshelf' || key === 'theme' || key === 'ok' || key === 'hold_ok' || key === 'trakt' || key === 'back') {
    scheduleLiveBurstPolls();
    setTimeout(() => void refreshStatus(), 320);
  }
}

async function writeToPhoneClipboard(text: string): Promise<boolean> {
  if (!text) return false;
  if (typeof navigator !== 'undefined' && navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
    try {
      await navigator.clipboard.writeText(text);
      return true;
    } catch {
      // Fall back to execCommand for non-HTTPS LAN http://<tv-ip>:8484 origins
    }
  }
  try {
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.setAttribute('readonly', 'true');
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    ta.style.pointerEvents = 'none';
    document.body.appendChild(ta);
    ta.focus();
    ta.select();
    const ok = document.execCommand('copy');
    document.body.removeChild(ta);
    return ok;
  } catch {
    return false;
  }
}

async function copyTvInputToPhone(ev?: Event): Promise<void> {
  if (ev) ev.stopPropagation();
  if (activeFocusedInput?.active && activeFocusedInput.isPassword) {
    showToast('Password fields cannot be copied');
    return;
  }
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  const sheetOpen = Boolean(document.getElementById('sheet-search')?.classList.contains('visible'));
  const textToCopy =
    (sheetOpen && input && input.value) ||
    (activeFocusedInput?.active ? activeFocusedInput.text : '') ||
    (input ? input.value : '');
  if (!textToCopy) {
    showToast('Nothing to copy yet');
    return;
  }
  const ok = await writeToPhoneClipboard(textToCopy);
  const src = activeFocusedInput?.appLabel || 'TV';
  showToast(ok ? `Copied from ${src}` : 'Select text in box to copy');
}

async function submitText(submit: boolean): Promise<void> {
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  const rawValue = input ? input.value : '';

  if (activeFocusedInput?.active) {
    const ok = await remoteService.updateTvInputField(rawValue, submit);
    if (ok) {
      isSearchInputDirty = false;
      const appName = (activeFocusedInput.appLabel || '').trim() || 'TV';
      if (!activeFocusedInput.isPassword) {
        activeFocusedInput = { ...activeFocusedInput, text: rawValue };
        lastSyncedTvInputSig = buildTvInputSyncSignature(activeFocusedInput);
        renderFocusedInputState(activeFocusedInput);
      }
      showToast(submit ? `Sent to ${appName}` : `Updated ${appName}`);
      if (submit) {
        closeSheet('search');
      }
      setTimeout(() => void refreshStatus(), 260);
    }
    return;
  }

  const text = rawValue.trim();
  if (!text) {
    if (submit) await sendKey('search');
    return;
  }
  const ok = await remoteService.sendText(text, submit);
  if (ok) {
    isSearchInputDirty = false;
    showToast(submit ? `Unified Search on TV: ${text}` : 'Copied to TV clipboard');
    if (submit && input) {
      input.value = '';
      updateCopyTvInputButtonVisibility();
      setTimeout(() => void refreshStatus(), 300);
    }
  }
}

async function askGeminiAi(): Promise<void> {
  const input = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  const box = document.getElementById('aiResultBox');
  const query =
    (input && input.value.trim()) ||
    'Suggest a great high-rated sci-fi thriller series or movie to watch tonight';
  showToast('Asking Gemini AI...');
  if (box) {
    box.style.display = 'block';
    box.textContent = 'Gemini AI is thinking...';
  }
  try {
    const res = await remoteService.askGeminiAi(query, false);
    if (box) {
      const top = res.topItem;
      const summary = res.summary || (res.titles && res.titles.join(', ')) || 'Recommendation ready';
      if (top && top.deepLink) {
        box.innerHTML = `
          <div style="display:flex; align-items:center; justify-content:space-between; gap:10px;">
            <div style="min-width:0;">
              <div style="font-weight:700; color:var(--ink);">${escapeHtml(top.name)}</div>
              <div style="font-size:11.5px; color:var(--ink-72); margin-top:2px;">${escapeHtml(summary)}</div>
            </div>
            <button class="btn pill-focus btn-chip" style="flex-shrink:0;" onclick="quickCastUrl('${escapeAttr(top.deepLink)}', '${escapeAttr(top.name)}')">Open on TV</button>
          </div>
        `;
      } else {
        box.textContent = summary;
      }
    }
  } catch {
    if (box) box.textContent = 'Could not reach Gemini AI on TV';
  }
}

function startVoiceInput(): void {
  const SpeechRec = window.SpeechRecognition || window.webkitSpeechRecognition;
  const btn = document.getElementById('voiceBtn');
  if (!SpeechRec) {
    const manual = prompt(
      'Speak or type a voice command (e.g. "Movie time", "Turn on water boiler", "Severance"):'
    );
    if (manual && manual.trim()) {
      void remoteService.sendVoiceCommand(manual.trim());
      showToast(`Voice: "${manual.trim()}"`);
    }
    return;
  }
  const rec = new SpeechRec();
  rec.lang = 'en-US';
  rec.interimResults = false;
  btn?.classList.add('listening');
  showToast('Listening...');
  rec.onresult = async (e) => {
    const transcript = e.results[0][0].transcript;
    btn?.classList.remove('listening');
    showToast(`"${transcript}"`);
    await remoteService.sendVoiceCommand(transcript);
    setTimeout(() => void refreshStatus(), 350);
  };
  rec.onerror = () => btn?.classList.remove('listening');
  rec.onend = () => btn?.classList.remove('listening');
  rec.start();
}

/* ==========================================================================
   GAMING BROWSER & BIOMETRIC FINGERPRINT UNLOCK
   ========================================================================== */
async function loadGamingZone(forceRefresh: boolean): Promise<void> {
  if (!isPaired) return;
  const mySeq = tvSwitchSeq;
  try {
    const st = forceRefresh
      ? await remoteService.syncGamingLibrary()
      : await remoteService.getGamingStatus();
    if (mySeq !== tvSwitchSeq) return;
    renderGamingZone(st);
  } catch {
    // Handled via auth listener or offline state
  }
}

async function syncGamingWithPc(): Promise<void> {
  showToast('Syncing library with Laptop Gaming Agent...');
  await loadGamingZone(true);
}

async function wakeGamingLaptop(): Promise<void> {
  showToast('Sending Wake-on-LAN to Gaming PC...');
  try {
    const st = await remoteService.wakeGamingPc();
    renderGamingZone(st);
  } catch {
    showToast('Failed to send Wake-on-LAN');
  }
}

function toggleShowHiddenGames(): void {
  showHiddenGames = !showHiddenGames;
  lastGamingSig = ''; // Force re-render
  const btn = document.getElementById('toggleHiddenGamesBtn');
  const span = btn?.querySelector('span');
  if (span) span.textContent = showHiddenGames ? 'Hide Hidden' : 'Show Hidden';
  void loadGamingZone(false);
}

async function unlockGamingLaptop(): Promise<void> {
  const pinEl = document.getElementById('gamingPinInput') as HTMLInputElement | null;
  const pin = pinEl ? pinEl.value.trim() : '';
  if (!pin) {
    if (nativeBridge && nativeBridge.isBiometricAvailable() && nativeBridge.hasSavedPcUnlockPin()) {
      unlockPcWithFingerprint();
      return;
    }
    showToast('Enter your Windows Hello PIN first');
    return;
  }
  showToast('Unlocking Windows Laptop...');
  try {
    const st = await remoteService.unlockLaptop(pin);
    if (pinEl) pinEl.value = '';
    renderGamingZone(st);
    showToast('Windows PC unlocked');
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Failed to unlock PC');
  }
}

function unlockPcWithFingerprint(): void {
  if (!nativeBridge || !nativeBridge.isBiometricAvailable()) {
    showToast('Fingerprint unlock is available in the Native Android Remote App');
    return;
  }
  if (!nativeBridge.hasSavedPcUnlockPin()) {
    showToast('Type your Windows PIN once and tap Save PIN to Fingerprint');
    return;
  }
  nativeBridge.authenticatePcUnlock();
}

function savePinToFingerprint(): void {
  if (!nativeBridge || !nativeBridge.isBiometricAvailable()) {
    showToast('Fingerprint hardware unavailable');
    return;
  }
  const pinEl = document.getElementById('gamingPinInput') as HTMLInputElement | null;
  const pin = pinEl ? pinEl.value.trim() : '';
  if (!pin) {
    showToast('Enter your Windows PIN in the box first, then tap Save PIN to Fingerprint');
    return;
  }
  nativeBridge.enrollPcUnlockPin(pin);
}

function clearSavedFingerprintPin(): void {
  if (!nativeBridge) return;
  nativeBridge.clearSavedPcUnlockPin();
  refreshBiometricUiState();
  showToast('Cleared saved fingerprint PC PIN');
}

async function launchGamingItem(gameId: string, title: string): Promise<void> {
  const pinEl = document.getElementById('gamingPinInput') as HTMLInputElement | null;
  const pin = pinEl && currentRole === 'ADMIN' ? pinEl.value.trim() : '';
  showToast(`Launching ${title} on TV...`);
  try {
    const st = await remoteService.launchGame(gameId, pin);
    if (pinEl) pinEl.value = '';
    renderGamingZone(st);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Could not launch game');
  }
}

async function setGamingItemHidden(gameId: string, hidden: boolean, ev?: Event): Promise<void> {
  if (ev) ev.stopPropagation();
  try {
    const st = await remoteService.setGameHidden(gameId, hidden);
    lastGamingSig = '';
    renderGamingZone(st);
  } catch {
    showToast('Could not update game visibility');
  }
}

function renderGamingZone(gz: GamingStatus | null): void {
  if (!gz) return;
  cachedGamingStatus = gz;
  const sig = JSON.stringify({ gz, showHiddenGames });
  if (sig !== lastGamingSig) {
    lastGamingSig = sig;
  }
  dynamicController?.onExternalDataUpdated();
}

/* ==========================================================================
   SMART-HOME RICH CONTROLS & ROUTINES
   ========================================================================== */
async function loadSmartHomeDevices(showFeedback: boolean = false): Promise<void> {
  if (activeRealtimeBridge) return;
  if (!isPaired || !remoteService.getBaseUrl()) {
    if (cachedSmartHomeDevices.length === 0) {
      smartHomeLoadState = 'error';
      renderSmartHomeSection([]);
    }
    return;
  }
  if (cachedSmartHomeDevices.length === 0) {
    smartHomeLoadState = 'loading';
    renderSmartHomeSection([]);
  }
  const mySeq = tvSwitchSeq;
  try {
    const res = await remoteService.getSmartHomeDevices();
    if (mySeq !== tvSwitchSeq) return;
    const list = Array.isArray(res.devices) ? res.devices : [];
    cachedSmartHomeDevices = list;
    saveCachedSmartHomeDevices(getActiveSmartHomeCacheKey(), list);
    smartHomeLoadState = 'ready';
    if (currentStatus) {
      currentStatus.smartHome = list;
    }
    lastSmartHomeSig = JSON.stringify({ devices: list, selected: selectedSmartDeviceId });
    renderSmartHomeSection(list);
    if (showFeedback) {
      showToast(
        list.length > 0
          ? `Synced ${list.length} smart device${list.length === 1 ? '' : 's'}`
          : 'No smart devices found yet — tap Scan WiZ'
      );
    }
  } catch (err) {
    if (err instanceof RemoteUnauthorizedError) return;
    if (cachedSmartHomeDevices.length === 0) {
      smartHomeLoadState = 'error';
      renderSmartHomeSection([]);
    }
    if (showFeedback) {
      showToast('Could not reach TV for Smart Home devices');
    }
  }
}

async function runSmartRoutine(routineId: SmartHomeRoutineId): Promise<void> {
  showToast(
    routineId === 'discover_wiz' ? 'Scanning Wi-Fi for WiZ bulbs...' : 'Running Smart-Home action...'
  );
  try {
    const updated = await remoteService.executeSmartHomeRoutine(routineId);
    lastSmartHomeSig = '';
    renderStatus(updated);
    if (routineId === 'discover_wiz') {
      await loadSmartHomeDevices(true);
    }
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Smart-Home action failed');
  }
}

async function toggleDevice(deviceId: string): Promise<void> {
  selectedSmartDeviceId = deviceId;
  try {
    const updated = await remoteService.toggleSmartHomeDevice(deviceId);
    lastSmartHomeSig = '';
    renderStatus(updated);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Device action failed');
  }
}

function selectSmartDevice(deviceId: string, ev?: Event): void {
  if (ev) ev.stopPropagation();
  selectedSmartDeviceId = deviceId;
  lastSmartHomeSig = '';
  const list =
    currentStatus && Array.isArray(currentStatus.smartHome) && currentStatus.smartHome.length > 0
      ? currentStatus.smartHome
      : cachedSmartHomeDevices;
  if (list.length > 0) {
    renderSmartHomeSection(list);
  }
  openSheet('device');
}

function renderSelectedSmartDeviceControls(d: SmartHomeDevice): string {
  const isOn = Boolean(d.isOn || d.on);
  const statusTxt = d.statusText || d.status || (isOn ? 'On' : 'Off');
  const temp = d.targetTempCelsius || d.targetTemp || 23;
  const mode = (d.acMode || 'cool').toLowerCase();
  const fan = (d.fanLevel || 'auto').toLowerCase();
  const dim = d.brightness || 100;
  const ct = d.colorTempK || 2700;
  const timer = d.timerMinutes || 15;
  const proto = (d.protocol || '').toUpperCase();

  let controlsRows = '';
  if (proto === 'SENSIBO_AC' || proto === 'TUYA_AC') {
    controlsRows = `
      <div class="tv-row">
        <div class="device-controls-row">
          <span class="controls-label">Temp</span>
          <button class="btn btn-chip" onclick="adjustTemp('${escapeAttr(d.id)}', -1, event)">-1°C</button>
          <span style="font-size:13.5px; font-weight:700; min-width:40px; text-align:center;">${temp}°C</span>
          <button class="btn btn-chip" onclick="adjustTemp('${escapeAttr(d.id)}', 1, event)">+1°C</button>
        </div>
        <div class="device-controls-row">
          <span class="controls-label">Mode</span>
          ${['cool', 'heat', 'dry', 'fan']
            .map(
              (m) => `
            <button class="btn btn-chip ${mode === m ? 'pill-focus' : ''}" onclick="setAcParams('${escapeAttr(d.id)}', '${m}', ${temp}, '${fan}', event)">${m.charAt(0).toUpperCase() + m.slice(1)}</button>
          `
            )
            .join('')}
        </div>
        <div class="device-controls-row">
          <span class="controls-label">Fan</span>
          ${['auto', 'low', 'medium', 'high']
            .map(
              (f) => `
            <button class="btn btn-chip ${fan === f ? 'pill-focus' : ''}" onclick="setAcParams('${escapeAttr(d.id)}', '${mode}', ${temp}, '${f}', event)">${f.charAt(0).toUpperCase() + f.slice(1)}</button>
          `
            )
            .join('')}
        </div>
      </div>
    `;
  } else if (proto === 'WIZ_LIGHT') {
    controlsRows = `
      <div class="tv-row">
        <div class="device-controls-row">
          <span class="controls-label">Dim</span>
          ${[10, 20, 50, 75, 100]
            .map(
              (pct) => `
            <button class="btn btn-chip ${isOn && dim === pct ? 'pill-focus' : ''}" onclick="setLightParams('${escapeAttr(d.id)}', ${pct}, ${ct}, event)">${pct}%</button>
          `
            )
            .join('')}
        </div>
        <div class="device-controls-row">
          <span class="controls-label">Tone</span>
          <button class="btn btn-chip ${isOn && ct <= 3000 ? 'pill-focus' : ''}" onclick="setLightParams('${escapeAttr(d.id)}', ${dim}, 2700, event)">Warm</button>
          <button class="btn btn-chip ${isOn && ct > 3000 && ct < 5000 ? 'pill-focus' : ''}" onclick="setLightParams('${escapeAttr(d.id)}', ${dim}, 4200, event)">Daylight</button>
          <button class="btn btn-chip ${isOn && ct >= 5000 ? 'pill-focus' : ''}" onclick="setLightParams('${escapeAttr(d.id)}', ${dim}, 6000, event)">Cool</button>
        </div>
      </div>
    `;
  } else if (proto === 'SWITCHER_BOILER') {
    controlsRows = `
      <div class="tv-row">
        <div class="device-controls-row">
          <span class="controls-label">Timer</span>
          ${[15, 30, 45, 60]
            .map(
              (m) => `
            <button class="btn btn-chip ${isOn && timer === m ? 'pill-focus' : ''}" onclick="setBoilerTimer('${escapeAttr(d.id)}', ${m}, event)">${m}m</button>
          `
            )
            .join('')}
        </div>
      </div>
    `;
  }

  return `
    <div class="tv-row is-active">
      <div class="tv-row-head">
        <div class="tv-row-main">
          <span class="dot ${isOn ? 'dot-emerald' : 'dot-amber'}"></span>
          <div style="min-width:0;">
            <div class="tv-row-title">${escapeHtml(d.name)}</div>
            <div class="tv-row-sub">${escapeHtml(statusTxt)}</div>
          </div>
        </div>
        <button class="btn btn-chip ${isOn ? 'btn-blue' : 'pill-focus'}" onclick="toggleDevice('${escapeAttr(d.id)}')" style="flex-shrink:0;">
          ${isOn ? 'Turn Off' : 'Turn On'}
        </button>
      </div>
    </div>
    ${controlsRows}
  `;
}

function renderSmartHomeSection(devices: SmartHomeDevice[]): void {
  const controlsPanel = document.getElementById('smartDeviceControlsPanel');

  if (!devices || devices.length === 0) {
    const emptyMsg =
      smartHomeLoadState === 'loading'
        ? 'Loading smart devices from your TV...'
        : smartHomeLoadState === 'error'
          ? 'Could not load smart devices from TV. Make sure your TV is awake on the same Wi-Fi, then tap Retry.'
          : 'No smart devices detected yet. Tap Scan WiZ to discover bulbs on Wi-Fi or Retry to sync from TV.';
    if (controlsPanel) {
      controlsPanel.style.display = 'flex';
      controlsPanel.innerHTML = `<div class="tv-row"><div class="tv-row-sub">${escapeHtml(emptyMsg)}</div></div>`;
    }
    dynamicController?.onExternalDataUpdated();
    return;
  }

  const activeDev =
    devices.find((d) => d.id === selectedSmartDeviceId) || devices[0];
  selectedSmartDeviceId = activeDev.id;

  const sheetTitle = document.getElementById('deviceSheetTitle');
  if (sheetTitle) sheetTitle.textContent = activeDev.name;

  if (controlsPanel) {
    controlsPanel.style.display = 'flex';
    controlsPanel.innerHTML = renderSelectedSmartDeviceControls(activeDev);
  }
  dynamicController?.onExternalDataUpdated();
}

async function adjustTemp(deviceId: string, tempDelta: number, ev?: Event): Promise<void> {
  if (ev) ev.stopPropagation();
  try {
    const updated = await remoteService.adjustAcTemperature(deviceId, tempDelta);
    renderStatus(updated);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'AC update failed');
  }
}

async function setAcParams(
  deviceId: string,
  acMode: string,
  targetTemp: number,
  fanLevel: string,
  ev?: Event
): Promise<void> {
  if (ev) ev.stopPropagation();
  try {
    const updated = await remoteService.setAcParameters(deviceId, true, acMode, targetTemp, fanLevel);
    renderStatus(updated);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'AC update failed');
  }
}

async function setLightParams(
  deviceId: string,
  brightness: number,
  colorTempK: number,
  ev?: Event
): Promise<void> {
  if (ev) ev.stopPropagation();
  try {
    const updated = await remoteService.setLightParameters(deviceId, true, brightness, colorTempK);
    renderStatus(updated);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Light update failed');
  }
}

async function setBoilerTimer(deviceId: string, timerMinutes: number, ev?: Event): Promise<void> {
  if (ev) ev.stopPropagation();
  showToast(`Water Boiler: On (${timerMinutes}m Timer)`);
  try {
    const updated = await remoteService.setBoilerTimer(deviceId, timerMinutes);
    renderStatus(updated);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Boiler update failed');
  }
}

/* ==========================================================================
   PHONE MIRRORING, CAST, APPS, PROFILES, PAIRED DEVICES ADMIN & SYSTEM
   ========================================================================== */
function extractTvHostForMirror(baseUrl: string): string {
  try {
    return new URL(baseUrl).hostname || '';
  } catch {
    return baseUrl.replace(/^https?:\/\//i, '').split(/[/:]/)[0] || '';
  }
}

async function startAndroidScreenMirror(): Promise<void> {
  if (!nativeBridge?.startNativeScreenMirrorWithAuth && !nativeBridge?.startNativeScreenMirror) {
    showToast('Install SoarTV Remote APK for 1-tap Android screen mirroring');
    return;
  }
  const devName = nativeBridge.getDeviceName?.() || 'Android Phone';
  const tvName = currentStatus?.tvName || cachedMirrorStatus?.tvName || 'SoarTV';

  // Preferred path: ask Android's screen-capture consent dialog FIRST without touching the TV.
  // Only after the user taps "Share screen" does ScreenMirrorService arm /api/mirror/start on the TV,
  // so pressing "Cancel" leaves the TV completely undisturbed and never leaves a stuck mirror session!
  if (nativeBridge.startNativeScreenMirrorWithAuth) {
    const baseUrl = remoteService.getBaseUrl();
    if (!baseUrl) {
      showToast('TV Wi-Fi address unavailable');
      return;
    }
    nativeBridge.startNativeScreenMirrorWithAuth(
      baseUrl,
      remoteService.getAuthToken() || '',
      tvName,
      mirrorQualityPref,
      mirrorAudioPref,
      devName
    );
    return;
  }

  // Legacy APK fallback (pre-v2.27): arm first, and cancel cleanly if permission is declined.
  showToast('Preparing TV mirror receiver...');
  const startRes = await remoteService.startMirrorSession({
    deviceName: devName,
    platform: 'android',
    quality: mirrorQualityPref,
    audioEnabled: mirrorAudioPref,
  });
  if (!startRes || !startRes.ok || !startRes.sessionToken) {
    showToast('Could not start TV mirror receiver');
    return;
  }
  const tvHost = extractTvHostForMirror(startRes.lanUrl || remoteService.getBaseUrl());
  if (!tvHost) {
    showToast('TV Wi-Fi address unavailable');
    return;
  }
  nativeBridge.startNativeScreenMirror?.(
    tvHost,
    startRes.tcpPort || 8486,
    startRes.sessionToken,
    startRes.tvName || tvName,
    mirrorQualityPref,
    mirrorAudioPref
  );
}

async function stopPhoneMirroring(): Promise<void> {
  nativeMirrorRunning = false;
  clearLocalCastAlbum(true);
  try {
    nativeBridge?.stopNativeScreenMirror?.();
  } catch {
    // Ignore native stop errors
  }
  await remoteService.mirrorAction('stop');
  if (cachedMirrorStatus?.session) {
    cachedMirrorStatus = {
      ...cachedMirrorStatus,
      session: {
        ...cachedMirrorStatus.session,
        active: false,
        mode: 'idle',
        albumIndex: -1,
        albumTotal: 0,
        albumItems: [],
      },
    };
  }
  showToast('Stopped mirroring on TV');
  dynamicController?.onExternalDataUpdated();
  setTimeout(() => void refreshMirrorTabState(), 400);
}

function cycleMirrorQuality(): void {
  mirrorQualityPref =
    mirrorQualityPref === '1080p' ? '720p' : mirrorQualityPref === '720p' ? 'smooth' : '1080p';
  const label =
    mirrorQualityPref === 'smooth'
      ? '720p · 30fps'
      : mirrorQualityPref === '720p'
        ? '720p · 60fps'
        : '1080p · 60fps';
  showToast(`Mirror quality: ${label}`);
  dynamicController?.onExternalDataUpdated();
  if (document.getElementById('sheet-mirror-options')?.classList.contains('visible')) {
    dynamicController?.renderMirrorOptionsSheetBody();
  }
}

function toggleMirrorAudio(): void {
  mirrorAudioPref = !mirrorAudioPref;
  showToast(mirrorAudioPref ? 'TV-only audio mirroring: On' : 'Phone audio mirroring: Off');
  dynamicController?.onExternalDataUpdated();
  if (document.getElementById('sheet-mirror-options')?.classList.contains('visible')) {
    dynamicController?.renderMirrorOptionsSheetBody();
  }
}

function openPhoneCastSettings(): void {
  if (nativeBridge?.openAndroidCastSettings) {
    nativeBridge.openAndroidCastSettings();
  } else {
    showToast('Open Android Quick Settings -> Cast / Smart View');
  }
}

function openNotificationPrivacySettings(): void {
  if (nativeBridge?.openNotificationPrivacySettings) {
    nativeBridge.openNotificationPrivacySettings();
    showToast('Enable SoarTV Remote under Do Not Disturb access');
  } else {
    showToast('Open Android Settings -> Do Not Disturb access -> SoarTV Remote');
  }
}

function openMirrorOptionsSheet(): void {
  dynamicController?.renderMirrorOptionsSheetBody();
  openSheet('mirror-options');
}

async function triggerMirrorAction(
  action: PhoneMirrorRemoteAction,
  extra: Record<string, unknown> = {}
): Promise<void> {
  const ok = await remoteService.mirrorAction(action, extra);
  if (ok) {
    if (action === 'rotate' && cachedMirrorStatus?.session) {
      const nextRot = ((cachedMirrorStatus.session.photoRotationDeg || 0) + 90) % 360;
      cachedMirrorStatus = {
        ...cachedMirrorStatus,
        session: { ...cachedMirrorStatus.session, photoRotationDeg: nextRot },
      };
      dynamicController?.onExternalDataUpdated();
    } else if (action === 'play_pause' && cachedMirrorStatus?.session) {
      cachedMirrorStatus = {
        ...cachedMirrorStatus,
        session: { ...cachedMirrorStatus.session, mediaPaused: !cachedMirrorStatus.session.mediaPaused },
      };
      dynamicController?.onExternalDataUpdated();
    }
    const labels: Record<PhoneMirrorRemoteAction, string> = {
      open_waiting: 'Opened Mirror QR Screen on TV',
      stop: 'Stopped mirroring on TV',
      play_pause: 'Toggled Play / Pause',
      rotate: 'Rotated photo on TV',
      zoom: 'Zoom updated on TV',
      zoom_reset: 'Reset zoom on TV',
      next: 'Next item on TV',
      prev: 'Previous item on TV',
      jump: 'Switched item on TV',
      seek: 'Updated playback position',
      rewind: 'Rewound 10s',
      fast_forward: 'Skipped ahead 10s',
      launch_airplay: 'AirPlay active on TV — open iOS Control Center -> Screen Mirroring',
      install_airplay: 'Opened Play Store on TV for AirPlay Receiver',
      open_cast_settings: 'Opened TV Cast Settings',
      cast_url: 'Opened link on TV',
    };
    showToast(labels[action] || 'Sent to TV');
    setTimeout(() => void refreshMirrorTabState(), 350);
  } else if (action === 'launch_airplay') {
    showToast('No AirPlay receiver app installed on TV yet');
  }
}

interface InternalCastAlbumEntry extends LocalCastAlbumItem {
  file: File;
  tvAlbumIndex: number;
  uploadPromise?: Promise<boolean>;
}

const CAST_ALBUM_MAX_FILES = 50;
const CAST_SLIDESHOW_INTERVAL_MS = 5000;
let localCastBatchId = '';
let localCastEntries: InternalCastAlbumEntry[] = [];
let localCastIndex = -1;
let localCastSlideshowActive = false;
let localCastSlideshowTimer: ReturnType<typeof setInterval> | null = null;
let localCastGeneration = 0;
let lastLocalJumpAtMs = 0;

function detectCastFileKind(file: File): 'photo' | 'video' {
  const t = (file.type || '').toLowerCase();
  if (t.startsWith('video/')) return 'video';
  const n = (file.name || '').toLowerCase();
  if (/\.(mp4|mov|webm|mkv|m4v|3gp)$/.test(n)) return 'video';
  return 'photo';
}

function buildLocalCastAlbumSnapshot(): LocalCastAlbumState | null {
  if (localCastEntries.length === 0) return null;
  let uploadedCount = 0;
  for (const e of localCastEntries) {
    if (e.uploaded) uploadedCount++;
  }
  return {
    batchId: localCastBatchId,
    items: localCastEntries.map((e) => ({
      id: e.id,
      name: e.name,
      kind: e.kind,
      previewUrl: e.previewUrl,
      uploaded: e.uploaded,
      uploading: e.uploading,
      failed: e.failed,
    })),
    currentIndex: localCastIndex,
    slideshowActive: localCastSlideshowActive,
    uploadedCount,
    totalCount: localCastEntries.length,
  };
}

function stopCastSlideshowTimer(): void {
  localCastSlideshowActive = false;
  if (localCastSlideshowTimer) {
    clearInterval(localCastSlideshowTimer);
    localCastSlideshowTimer = null;
  }
}

function clearLocalCastAlbum(revokeUrls: boolean = true): void {
  localCastGeneration++;
  stopCastSlideshowTimer();
  if (revokeUrls && typeof URL !== 'undefined' && typeof URL.revokeObjectURL === 'function') {
    for (const e of localCastEntries) {
      if (e.previewUrl) {
        try {
          URL.revokeObjectURL(e.previewUrl);
        } catch {
          // Ignore object URL revoke failures
        }
      }
    }
  }
  localCastBatchId = '';
  localCastEntries = [];
  localCastIndex = -1;
}

async function uploadSingleCastEntry(
  entry: InternalCastAlbumEntry,
  gen: number,
  showOnTv: boolean,
  append: boolean
): Promise<boolean> {
  if (gen !== localCastGeneration) return false;
  if (entry.uploaded) return true;
  // Never start a duplicate parallel upload of the same photo/video if background sync already owns it!
  if (entry.uploadPromise) {
    return entry.uploadPromise;
  }

  const run = (async (): Promise<boolean> => {
    entry.uploading = true;
    entry.failed = false;
    dynamicController?.onExternalDataUpdated();

    let res = await remoteService.uploadMirrorMedia(entry.file, {
      batchId: localCastBatchId,
      show: showOnTv,
      append,
    });

    // One automatic retry on transient LAN/socket hiccups (never retry 413/415/401)
    if (
      !res.ok &&
      gen === localCastGeneration &&
      res.error !== 'file_too_large' &&
      res.error !== 'unsupported_media_type' &&
      res.error !== 'unauthorized'
    ) {
      await new Promise((r) => setTimeout(r, 380));
      if (gen !== localCastGeneration) return false;
      res = await remoteService.uploadMirrorMedia(entry.file, {
        batchId: localCastBatchId,
        show: showOnTv,
        append,
      });
    }

    if (gen !== localCastGeneration) return false;
    entry.uploading = false;
    if (res.ok) {
      entry.uploaded = true;
      entry.tvAlbumIndex =
        typeof res.itemIndex === 'number'
          ? res.itemIndex
          : typeof res.albumIndex === 'number'
            ? res.albumIndex
            : entry.tvAlbumIndex;
      if (res.albumId) localCastBatchId = res.albumId;
      if (showOnTv && cachedMirrorStatus?.session) {
        cachedMirrorStatus = {
          ...cachedMirrorStatus,
          session: {
            ...cachedMirrorStatus.session,
            active: true,
            mode: entry.kind,
            mediaTitle: entry.name,
            albumId: localCastBatchId,
            albumIndex: localCastIndex,
            albumTotal: localCastEntries.length,
            photoRotationDeg: 0,
            mediaPaused: false,
          },
        };
      }
    } else {
      entry.failed = true;
    }
    dynamicController?.onExternalDataUpdated();
    return Boolean(res.ok);
  })();

  entry.uploadPromise = run;
  try {
    return await run;
  } finally {
    if (entry.uploadPromise === run) {
      entry.uploadPromise = undefined;
    }
  }
}

async function pumpBackgroundCastUploads(gen: number, appendMode: boolean): Promise<void> {
  for (let i = 0; i < localCastEntries.length; i++) {
    if (gen !== localCastGeneration) return;
    const entry = localCastEntries[i];
    if (entry.uploaded || entry.uploading || entry.failed) continue;
    await uploadSingleCastEntry(entry, gen, false, appendMode || i > 0);
  }
  if (gen === localCastGeneration) {
    setTimeout(() => void refreshMirrorTabState(), 300);
  }
}

async function uploadMirrorMediaFile(input: HTMLInputElement | null, append: boolean = false): Promise<void> {
  const fileList = input?.files;
  if (!fileList || fileList.length === 0) return;
  const picked: File[] = [];
  for (let i = 0; i < fileList.length && picked.length < CAST_ALBUM_MAX_FILES; i++) {
    const f = fileList[i];
    if (f) picked.push(f);
  }
  if (input) input.value = '';
  if (picked.length === 0) return;

  const isAppend = Boolean(append && localCastEntries.length > 0 && localCastBatchId);
  if (!isAppend) {
    clearLocalCastAlbum(true);
    localCastBatchId = `alb_${Date.now()}`;
  }
  const gen = localCastGeneration;
  const startIdx = localCastEntries.length;

  const newEntries: InternalCastAlbumEntry[] = picked.map((file, i) => {
    const kind = detectCastFileKind(file);
    let previewUrl = '';
    if (kind === 'photo' && typeof URL !== 'undefined' && typeof URL.createObjectURL === 'function') {
      try {
        previewUrl = URL.createObjectURL(file);
      } catch {
        previewUrl = '';
      }
    }
    return {
      id: `loc_${Date.now()}_${startIdx + i}`,
      file,
      name: file.name || `${kind === 'video' ? 'Video' : 'Photo'} ${startIdx + i + 1}`,
      kind,
      previewUrl,
      uploaded: false,
      uploading: false,
      failed: false,
      tvAlbumIndex: -1,
    };
  });

  localCastEntries = localCastEntries.concat(newEntries);
  if (!isAppend || localCastIndex < 0) {
    localCastIndex = 0;
  }
  dynamicController?.onExternalDataUpdated();

  const firstEntry = newEntries[0];
  const shouldShowFirst = !isAppend;
  showToast(
    picked.length > 1
      ? isAppend
        ? `Adding ${picked.length} items to album...`
        : `Casting ${picked.length} items — showing #1 now...`
      : `Sending ${firstEntry.name} to TV...`
  );

  const firstOk = await uploadSingleCastEntry(firstEntry, gen, shouldShowFirst, isAppend);
  if (gen !== localCastGeneration) return;
  if (!firstOk) {
    showToast(`Cast failed for ${firstEntry.name}`);
    if (!isAppend && localCastEntries.length === 1) {
      clearLocalCastAlbum(true);
      dynamicController?.onExternalDataUpdated();
    }
    return;
  }

  if (picked.length === 1 && !isAppend) {
    showToast(`Now showing on TV: ${firstEntry.name}`);
    setTimeout(() => void refreshMirrorTabState(), 350);
  } else {
    void pumpBackgroundCastUploads(gen, isAppend);
  }
}

async function jumpToCastAlbumIndex(targetIndex: number, fromSlideshow: boolean = false): Promise<void> {
  if (!fromSlideshow && localCastSlideshowActive) {
    stopCastSlideshowTimer();
  }
  if (localCastEntries.length > 0) {
    const clamped = Math.max(0, Math.min(localCastEntries.length - 1, targetIndex));
    const gen = localCastGeneration;
    localCastIndex = clamped;
    lastLocalJumpAtMs = Date.now();
    const entry = localCastEntries[clamped];
    if (cachedMirrorStatus?.session) {
      cachedMirrorStatus = {
        ...cachedMirrorStatus,
        session: {
          ...cachedMirrorStatus.session,
          active: true,
          mode: entry.kind,
          mediaTitle: entry.name,
          albumIndex: clamped,
          albumTotal: localCastEntries.length,
          photoRotationDeg: 0,
        },
      };
    }
    dynamicController?.onExternalDataUpdated();

    if (entry.uploaded && entry.tvAlbumIndex >= 0) {
      await remoteService.mirrorAction('jump', { index: entry.tvAlbumIndex });
    } else if (entry.uploaded) {
      await remoteService.mirrorAction('jump', { index: clamped });
    } else if (entry.uploading && entry.uploadPromise) {
      // Background upload is already transferring this item — wait for it cleanly and jump TV!
      showToast(`Loading ${entry.name} on TV...`);
      const ok = await entry.uploadPromise;
      if (gen === localCastGeneration && localCastIndex === clamped) {
        if (ok && entry.tvAlbumIndex >= 0) {
          await remoteService.mirrorAction('jump', { index: entry.tvAlbumIndex });
        } else if (!ok) {
          showToast(`Could not load ${entry.name}`);
        }
      }
    } else {
      // Prioritize uploading this item immediately if user tapped ahead of background sync!
      const ok = await uploadSingleCastEntry(entry, gen, true, true);
      if (!ok && gen === localCastGeneration) {
        showToast(`Could not load ${entry.name}`);
      }
    }
    if (entry.kind === 'video' && localCastSlideshowActive) {
      stopCastSlideshowTimer();
      dynamicController?.onExternalDataUpdated();
    }
    setTimeout(() => void refreshMirrorTabState(), 250);
    return;
  }

  // Fallback when viewing an album cast from another device (TV holds the album)
  const tvTot = cachedMirrorStatus?.session?.albumTotal || 0;
  if (tvTot > 0) {
    const clamped = Math.max(0, Math.min(tvTot - 1, targetIndex));
    await remoteService.mirrorAction('jump', { index: clamped });
    setTimeout(() => void refreshMirrorTabState(), 250);
  }
}

async function navigateCastAlbum(delta: number, fromSlideshow: boolean = false): Promise<void> {
  if (localCastEntries.length > 1) {
    const nextIdx = resolveNextAlbumIndex(localCastIndex, localCastEntries.length, delta);
    if (nextIdx >= 0) {
      await jumpToCastAlbumIndex(nextIdx, fromSlideshow);
    }
    return;
  }
  await triggerMirrorAction(delta >= 0 ? 'next' : 'prev');
}

function toggleCastSlideshow(): void {
  const total = Math.max(localCastEntries.length, cachedMirrorStatus?.session?.albumTotal || 0);
  if (total <= 1) {
    showToast('Add 2+ photos to start a slideshow');
    return;
  }
  if (localCastSlideshowActive) {
    stopCastSlideshowTimer();
    showToast('Slideshow paused');
  } else {
    localCastSlideshowActive = true;
    localCastSlideshowTimer = setInterval(() => {
      void navigateCastAlbum(1, true);
    }, CAST_SLIDESHOW_INTERVAL_MS);
    showToast('Slideshow started (5s per photo)');
  }
  dynamicController?.onExternalDataUpdated();
}

async function seekCastVideoToMs(positionMs: number): Promise<void> {
  const safeMs = Math.max(0, Math.floor(positionMs));
  if (cachedMirrorStatus?.session) {
    cachedMirrorStatus = {
      ...cachedMirrorStatus,
      session: { ...cachedMirrorStatus.session, mediaPositionMs: safeMs },
    };
  }
  await remoteService.mirrorAction('seek', { positionMs: safeMs });
  setTimeout(() => void refreshMirrorTabState(), 300);
}

let lastMirrorPanelSig = '';

async function refreshMirrorTabState(): Promise<void> {
  const prevNativeRunning = nativeMirrorRunning;
  try {
    const rawNative = nativeBridge?.getNativeMirrorState?.();
    if (rawNative) {
      const parsed = JSON.parse(rawNative) as { active?: boolean };
      nativeMirrorRunning = Boolean(parsed?.active);
    }
  } catch {
    // Ignore bridge JSON errors
  }
  if (nativeMirrorRunning !== prevNativeRunning) {
    lastMirrorPanelSig = '';
    dynamicController?.onExternalDataUpdated();
  }
  if (!isPaired) return;
  const mySeq = tvSwitchSeq;
  const st = await remoteService.getMirrorStatus();
  if (mySeq !== tvSwitchSeq) return;
  if (!st || !st.ok) return;
  cachedMirrorStatus = st;
  // Sync local cast album cleanly when TV exits cast mode or steps album via TV remote D-pad
  const tvMode = st.session?.mode || 'idle';
  if ((tvMode === 'idle' || tvMode === 'waiting') && localCastEntries.length > 0) {
    const anyUploading = localCastEntries.some((e) => e.uploading);
    if (!anyUploading) {
      clearLocalCastAlbum(true);
    }
  } else if (
    (tvMode === 'photo' || tvMode === 'video') &&
    localCastEntries.length > 0 &&
    typeof st.session?.albumIndex === 'number' &&
    st.session.albumIndex >= 0 &&
    !localCastEntries[localCastIndex]?.uploading &&
    Date.now() - lastLocalJumpAtMs >= 3000
  ) {
    const matchIdx = localCastEntries.findIndex((e) => e.tvAlbumIndex === st.session.albumIndex);
    if (matchIdx >= 0 && matchIdx !== localCastIndex) {
      localCastIndex = matchIdx;
    }
  }
  const privacyGranted = Boolean(nativeBridge?.isNotificationPrivacyGranted?.());
  const sig = JSON.stringify({
    st,
    nativeMirrorRunning,
    privacyGranted,
    localCastIndex,
    localCastSlideshowActive,
    localCastLen: localCastEntries.length,
  });
  if (sig === lastMirrorPanelSig) return;
  lastMirrorPanelSig = sig;
  dynamicController?.onExternalDataUpdated();
}

async function castToTv(): Promise<void> {
  const urlInput = document.getElementById('castUrlInput') as HTMLInputElement | null;
  const titleInput = document.getElementById('castTitleInput') as HTMLInputElement | null;
  const url = urlInput ? urlInput.value.trim() : '';
  if (!url) {
    showToast('Enter an http://, https://, or stremio:// URL first');
    return;
  }
  const title = (titleInput && titleInput.value.trim()) || 'Cast Link';
  const sender = (currentStatus && currentStatus.activeUser && currentStatus.activeUser.displayName) || 'Phone';
  const ok = await remoteService.castMedia(url, title, sender);
  if (ok) {
    showToast(`Opening on TV: ${title}`);
    if (urlInput) urlInput.value = '';
    if (titleInput) titleInput.value = '';
  } else {
    showToast('Only http://, https://, or stremio:// links are allowed');
  }
}

async function quickCastUrl(url: string, title: string): Promise<void> {
  const ok = await remoteService.castMedia(url, title, 'Remote');
  if (ok) showToast(`Opening ${title} on TV...`);
}

async function launchApp(pkg: string): Promise<void> {
  const ok = await remoteService.launchApp(pkg);
  if (ok) showToast('Launching on TV...');
}

async function setLauncherMode(mode: 'soartv' | 'original' | 'settings'): Promise<void> {
  const ok = await remoteService.setLauncherMode(mode);
  if (ok) {
    showToast(
      mode === 'original' ? 'Restoring Native TV Launcher...' : 'Opening SoarTV Settings on TV...'
    );
  }
}

function getInstalledRemoteVersionInfo(): RemoteApkVersionInfo {
  if (nativeBridge && typeof nativeBridge.getInstalledRemoteVersion === 'function') {
    try {
      const raw = nativeBridge.getInstalledRemoteVersion();
      if (raw) {
        const parsed = JSON.parse(raw) as Partial<RemoteApkVersionInfo>;
        return {
          versionCode: Number(parsed.versionCode) || 0,
          versionName: String(parsed.versionName || '').trim(),
          buildHash: String(parsed.buildHash || '').trim(),
        };
      }
    } catch {
      // Ignore parse failures on older APK builds
    }
  }
  return { versionCode: 0, versionName: '', buildHash: '' };
}

async function checkRemoteApkUpdate(showFeedback: boolean = false): Promise<boolean> {
  const statusEl = document.getElementById('remoteUpdateStatusText');
  const badgeEl = document.getElementById('remoteUpdateBadge');
  const installBtn = document.getElementById('installRemoteUpdateBtn') as HTMLButtonElement | null;
  const verEl = document.getElementById('remoteInstalledVerText');

  const installed = getInstalledRemoteVersionInfo();
  if (verEl) {
    verEl.textContent = installed.versionName
      ? `Installed v${installed.versionName}`
      : IS_NATIVE_APK
        ? 'Installed Remote APK'
        : 'Web Remote';
  }

  const base = remoteService.getBaseUrl();
  if (!base) {
    if (statusEl) statusEl.textContent = 'Connect to a TV to check for Remote updates';
    if (installBtn) installBtn.style.display = 'none';
    if (showFeedback) showToast('Connect to a TV first');
    return false;
  }

  if (showFeedback && statusEl) {
    statusEl.textContent = 'Checking connected TV for updates...';
  }

  const available = await remoteService.getRemoteApkVersion(3000);
  const apkUrl = `${base.replace(/\/+$/, '')}/SoarTV-Remote.apk?t=${Date.now()}`;
  cachedRemoteApkUpdateUrl = apkUrl;

  if (!available) {
    // Older TV APK without remote_version.json: still offer one-tap reinstall/update in native APK
    cachedRemoteApkUpdateReady = IS_NATIVE_APK;
    if (statusEl) {
      statusEl.textContent = IS_NATIVE_APK
        ? 'Tap Install Update to fetch the latest Remote APK from your TV'
        : 'Connected TV is ready';
    }
    if (badgeEl) {
      badgeEl.style.display = 'none';
    }
    if (installBtn) {
      installBtn.style.display = IS_NATIVE_APK ? 'inline-flex' : 'none';
    }
    if (showFeedback) showToast('Ready to install Remote APK from TV');
    return false;
  }

  const cmp = compareRemoteApkVersions(installed, available);
  cachedRemoteApkUpdateReady = cmp.updateAvailable;

  if (cmp.updateAvailable) {
    if (badgeEl) {
      badgeEl.style.display = 'inline-flex';
      badgeEl.textContent = available.versionName ? `v${available.versionName} Ready` : 'Update Ready';
    }
    if (statusEl) {
      statusEl.textContent = available.versionName
        ? `New Remote version ${available.versionName} is ready on your TV`
        : 'A newer Remote app update is ready on your TV';
    }
    if (installBtn) {
      installBtn.style.display = 'inline-flex';
    }
    if (showFeedback) {
      showToast(available.versionName ? `Update ready: v${available.versionName}` : 'Remote app update available!');
    }
    return true;
  }

  if (badgeEl) {
    badgeEl.style.display = 'inline-flex';
    badgeEl.textContent = 'Up to date';
  }
  if (statusEl) {
    statusEl.textContent = available.versionName
      ? `Remote app v${available.versionName} is up to date`
      : 'Remote app is up to date';
  }
  if (installBtn) {
    installBtn.style.display = 'none';
  }
  if (showFeedback) {
    showToast('SoarTV Remote is up to date');
  }
  return false;
}

function installRemoteApkUpdateNow(): void {
  const base = remoteService.getBaseUrl();
  const apkUrl =
    cachedRemoteApkUpdateUrl ||
    (base ? `${base.replace(/\/+$/, '')}/SoarTV-Remote.apk?t=${Date.now()}` : '/SoarTV-Remote.apk');
  if (IS_NATIVE_APK && nativeBridge && typeof nativeBridge.installRemoteApkUpdate === 'function') {
    const started = nativeBridge.installRemoteApkUpdate(apkUrl);
    if (started) {
      showToast('Downloading Remote update...');
      return;
    }
  }
  if (IS_NATIVE_APK && nativeBridge && typeof nativeBridge.openExternalUrl === 'function') {
    nativeBridge.openExternalUrl(apkUrl);
    showToast('Opening Remote APK download...');
    return;
  }
  window.location.href = apkUrl;
}

async function checkAllUpdates(): Promise<void> {
  const foundRemote = await checkRemoteApkUpdate(true);
  if (!foundRemote && currentRole === 'ADMIN') {
    const statusEl = document.getElementById('remoteUpdateStatusText');
    if (statusEl) {
      statusEl.textContent = 'Remote is up to date · Also checking TV for updates...';
    }
    await triggerSelfUpdate();
  }
}

async function triggerSelfUpdate(): Promise<void> {
  const tokenInput = document.getElementById('githubTokenInput') as HTMLInputElement | null;
  const githubToken = tokenInput ? tokenInput.value.trim() : '';
  const ok = await remoteService.triggerSelfUpdate(githubToken, '');
  if (tokenInput) tokenInput.value = '';
  if (ok) showToast('Checking TV Launcher releases for updates...');
}

async function switchUser(username: string): Promise<void> {
  try {
    const updated = await remoteService.switchUserProfile(username);
    renderStatus(updated);
    showToast(`Switched user to ${username}`);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Could not switch profile');
  }
}

async function createUserProfile(): Promise<void> {
  const nameInput = document.getElementById('newProfileName') as HTMLInputElement | null;
  const traktInput = document.getElementById('newProfileTrakt') as HTMLInputElement | null;
  const displayName = nameInput ? nameInput.value.trim() : '';
  if (!displayName) return;
  try {
    const updated = await remoteService.addUserProfile(
      displayName,
      traktInput ? traktInput.value.trim() : ''
    );
    renderStatus(updated);
    if (nameInput) nameInput.value = '';
    if (traktInput) traktInput.value = '';
    showToast(`Saved profile: ${displayName}`);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Could not save profile');
  }
}

/* ==========================================================================
   ADMIN PAIRED DEVICES & GUEST MANAGEMENT
   ========================================================================== */
async function refreshPairedDevices(): Promise<void> {
  if (currentRole !== 'ADMIN' || !isPaired) return;
  try {
    const devices = await remoteService.listPairedDevices();
    renderPairedDevicesList(devices);
  } catch {
    // Handled via auth listener
  }
}

function renderPairedDevicesList(devices: PairedDeviceInfo[]): void {
  const container = document.getElementById('pairedDevicesList');
  if (!container) return;
  const sig = JSON.stringify(devices);
  if (sig === lastAdminDevicesSig) return;
  lastAdminDevicesSig = sig;

  if (!devices || devices.length === 0) {
    container.innerHTML =
      '<div class="glass device-item"><span class="tv-sub">No paired devices recorded yet.</span></div>';
    return;
  }

  container.innerHTML = devices
    .map((d) => {
      const roleLabel =
        d.role === 'ADMIN'
          ? 'Admin'
          : d.role === 'HOUSEHOLD'
            ? 'Household'
            : d.expired
              ? 'Guest · Expired'
              : `Guest · ${d.daysRemaining || 30}d left`;
      const youTag = d.isCurrentDevice ? ' · This Phone' : '';
      const emailSub = d.googleEmail ? ` · ${escapeHtml(d.googleEmail)}` : '';
      return `
        <div class="tv-row ${d.isCurrentDevice ? 'is-active' : ''}">
          <div class="device-admin-row">
            <div style="min-width:0; flex:1;">
              <div class="tv-row-title">
                <span class="dot ${d.expired ? 'dot-amber' : 'dot-emerald'}"></span>
                <span>${escapeHtml(d.deviceName)}</span>
                <span class="status-pill ${d.role === 'ADMIN' ? 'connected' : ''}" style="padding:2px 8px; font-size:10px;">${escapeHtml(roleLabel)}</span>
              </div>
              <div class="tv-row-sub">${escapeHtml(d.deviceId)}${youTag}${emailSub}</div>
            </div>
            <div style="display:flex; align-items:center; gap:6px; flex-shrink:0; flex-wrap:wrap; justify-content:flex-end;">
              <button class="btn btn-chip" onclick="renamePairedDevicePrompt('${escapeAttr(d.deviceId)}', '${escapeAttr(d.deviceName)}')">
                Rename
              </button>
              <select aria-label="Device Role" class="role-select" onchange="changePairedDeviceRole('${escapeAttr(d.deviceId)}', this.value)">
                <option value="GUEST" ${d.role === 'GUEST' ? 'selected' : ''}>Guest (30d)</option>
                <option value="HOUSEHOLD" ${d.role === 'HOUSEHOLD' ? 'selected' : ''}>Household</option>
                <option value="ADMIN" ${d.role === 'ADMIN' ? 'selected' : ''}>Admin</option>
              </select>
              <button class="btn btn-chip btn-danger" onclick="revokePairedDevice('${escapeAttr(d.deviceId)}')">
                Revoke
              </button>
            </div>
          </div>
        </div>
      `;
    })
    .join('');
}

async function renamePairedDevicePrompt(deviceId: string, currentName: string): Promise<void> {
  const next = typeof window !== 'undefined' ? window.prompt('Enter phone nickname:', currentName || '') : null;
  if (next === null) return;
  const clean = next.trim();
  if (!clean) {
    showToast('Nickname cannot be empty');
    return;
  }
  try {
    const updated = await remoteService.renamePairedDevice(deviceId, clean);
    lastAdminDevicesSig = '';
    renderPairedDevicesList(updated);
    showToast(`Renamed to ${clean}`);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Failed to rename device');
  }
}

async function revokePairedDevice(deviceId: string): Promise<void> {
  try {
    const updated = await remoteService.revokeDevice(deviceId);
    lastAdminDevicesSig = '';
    renderPairedDevicesList(updated);
    showToast('Revoked remote device access');
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Failed to revoke device');
  }
}

async function changePairedDeviceRole(deviceId: string, role: string): Promise<void> {
  const validRole: RemoteRole =
    role === 'ADMIN' ? 'ADMIN' : role === 'HOUSEHOLD' ? 'HOUSEHOLD' : 'GUEST';
  try {
    const updated = await remoteService.setDeviceRole(deviceId, validRole);
    lastAdminDevicesSig = '';
    renderPairedDevicesList(updated);
    showToast(`Updated role to ${validRole}`);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Failed to update role');
  }
}

let latestAdminInvite: AdminInviteResponse | null = null;

function sanitizeInlineQrSvg(rawSvg?: string): string {
  if (!rawSvg) return '';
  const trimmed = rawSvg.trim();
  if (!trimmed.startsWith('<svg ') || !trimmed.endsWith('</svg>')) return '';
  if (/script|onload|onerror|javascript:/i.test(trimmed)) return '';
  return trimmed;
}

async function quickInviteAdmin(): Promise<void> {
  const details = document.getElementById('adminDevicesDisclosure') as HTMLDetailsElement | null;
  if (details) {
    details.open = true;
  }
  await createAdminInvite('ADMIN');
  document.getElementById('adminInviteResultBox')?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
}

async function createAdminInvite(role: RemoteRole): Promise<void> {
  try {
    const inv: AdminInviteResponse = await remoteService.createInvite(role);
    latestAdminInvite = inv;
    const box = document.getElementById('adminInviteResultBox');
    const roleLabel =
      inv.role === 'ADMIN' ? 'Admin' : inv.role === 'HOUSEHOLD' ? 'Household' : 'Guest (30d)';
    const digits = (inv.code || '').replace(/\D/g, '');
    const formattedCode = digits.length === 6 ? `${digits.slice(0, 3)} ${digits.slice(3)}` : inv.code;
    const safeQrSvg = sanitizeInlineQrSvg(inv.qrSvg);
    if (box) {
      box.style.display = 'flex';
      box.innerHTML = `
        <div style="display:flex; flex-direction:column; gap:10px; width:100%;">
          <div style="display:flex; align-items:center; justify-content:space-between; gap:8px;">
            <div style="min-width:0; flex:1;">
              <div class="tv-row-title">${escapeHtml(roleLabel)} Invite · <span style="letter-spacing:0.12em;">${escapeHtml(formattedCode)}</span></div>
              <div class="tv-row-sub">QR shown on TV &amp; below for 5 min · Same Wi-Fi</div>
            </div>
          </div>
          ${safeQrSvg ? `<div class="invite-qr-card">${safeQrSvg}</div>` : ''}
          <div class="tv-row-sub" style="text-align:center;">
            Scan with iPhone or Android camera — pairs as <strong>${escapeHtml(roleLabel)}</strong> &amp; prompts to install the app.
          </div>
          <div class="input-row">
            <button class="btn pill-focus" style="flex:1;" onclick="shareInviteLink()">Share Invite</button>
            <button class="btn" style="flex:1;" onclick="copyInviteLink('${escapeAttr(inv.pairUrl)}')">Copy Link</button>
          </div>
          <div class="tv-row-sub" style="font-size:10.5px; text-align:center; opacity:0.84;">
            iPhone tip: Connect to home Wi-Fi &amp; allow Safari Local Network in iOS Settings, then Share &rarr; Add to Home Screen.
          </div>
        </div>
      `;
    }
    showToast(`${roleLabel} invite ready: ${formattedCode}`);
  } catch (err) {
    showToast(err instanceof Error ? err.message : 'Could not create invite');
  }
}

async function shareInviteLink(): Promise<void> {
  if (!latestAdminInvite) return;
  const tvName = currentStatus?.tvModel || currentAuthConfig?.tvName || 'SoarTV';
  const shareText = buildInviteShareText(
    latestAdminInvite.role,
    latestAdminInvite.code,
    latestAdminInvite.pairUrl,
    tvName
  );
  if (typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
    try {
      await navigator.share({
        title: `SoarTV ${latestAdminInvite.role} Remote Invite`,
        text: shareText,
        url: latestAdminInvite.pairUrl,
      });
      return;
    } catch {
      // User cancelled or WebView blocked share; fall back cleanly to clipboard copy
    }
  }
  const copied = await writeToPhoneClipboard(shareText);
  showToast(copied ? 'Invite message & link copied to clipboard' : latestAdminInvite.pairUrl);
}

async function copyInviteLink(url: string): Promise<void> {
  const ok = await writeToPhoneClipboard(url);
  showToast(ok ? 'Copied pairing & download link' : url);
}

/* ==========================================================================
   STATUS RENDERING WITH DIFFED DOM UPDATES (PERF-15)
   ========================================================================== */
function renderStatus(st: TvStatus | null): void {
  if (!st) return;
  currentStatus = st;
  document.getElementById('statusDot')?.classList.remove('offline');
  const friendlyTvName = st.tvName || currentAuthConfig?.tvName || st.tvModel || 'SoarTV';
  updateActiveTvNameUi(friendlyTvName, st.tvModel || '');

  if (typeof st.screenOn === 'boolean') {
    lastKnownTvScreenOn = st.screenOn;
    updateTvPowerButtonUi();
  }
  if (st.tvDeviceId || st.tvMac || st.tvName) {
    recordActiveTvInDirectory({
      deviceId: st.tvDeviceId || activeTvDeviceId,
      tvName: friendlyTvName,
      roomName: st.tvRoom || currentAuthConfig?.tvRoom || '',
      platform: currentAuthConfig?.tvPlatform || 'android-tv',
      brand: st.tvBrand || currentAuthConfig?.tvBrand || '',
      model: st.tvModel || '',
      mdnsHost: currentAuthConfig?.mdnsHost || '',
      macAddress: st.tvMac || currentAuthConfig?.tvMac || '',
    });
  }

  if (st.authRole && st.authRole !== currentRole) {
    applyRoleVisibility(st.authRole);
  }

  if (typeof st.darkMode === 'boolean') {
    if (localThemeOverride === null) {
      applyTheme(st.darkMode);
    } else if (st.darkMode === localThemeOverride) {
      localThemeOverride = null;
    }
  }

  if (st.enabledTabs) {
    syncUnifiedDockVisibility();
  }

  renderFocusedInputState(st.focusedInput);
  renderActiveTvModal(st.activeModal);

  if (st.activeUser) {
    const userTxt = document.getElementById('activeUserText');
    if (userTxt) userTxt.textContent = st.activeUser.displayName || st.activeUser.display_name || st.activeUser.username || 'Main';
  }

  const traktTitle = document.getElementById('traktStatusTitle');
  const traktSub = document.getElementById('traktStatusSub');
  const traktDot = document.getElementById('traktStatusDot');
  if (traktTitle && traktSub) {
    if (st.traktConnected) {
      traktTitle.textContent = `Trakt Connected: @${st.traktUser || 'trakt'}`;
      traktSub.textContent = 'Watch List, Ratings & Favorites synced';
      if (traktDot) traktDot.className = 'dot dot-emerald';
    } else {
      traktTitle.textContent = 'Connect Private Trakt Account';
      traktSub.textContent = 'Tap to open trakt.tv/activate code on TV';
      if (traktDot) traktDot.className = 'dot dot-amber';
    }
  }

  if (Array.isArray(st.shelfApps)) {
    const shelfSig = JSON.stringify(st.shelfApps);
    if (shelfSig !== lastShelfSig) {
      lastShelfSig = shelfSig;
      dynamicController?.onExternalDataUpdated();
    }
  }

  if (Array.isArray(st.smartHome)) {
    if (st.smartHome.length > 0 || cachedSmartHomeDevices.length === 0) {
      cachedSmartHomeDevices = st.smartHome;
      if (st.smartHome.length > 0) {
        saveCachedSmartHomeDevices(getActiveSmartHomeCacheKey(), st.smartHome);
      }
      smartHomeLoadState = 'ready';
      const shSig = JSON.stringify({ devices: st.smartHome, selected: selectedSmartDeviceId });
      if (shSig !== lastSmartHomeSig) {
        lastSmartHomeSig = shSig;
        renderSmartHomeSection(st.smartHome);
      }
    }
  }

  if (st.mirrorStatus) {
    const mirrorSig = JSON.stringify(st.mirrorStatus);
    if (mirrorSig !== lastMirrorSig) {
      lastMirrorSig = mirrorSig;
      cachedMirrorStatus = st.mirrorStatus;
      dynamicController?.onExternalDataUpdated();
    }
  }

  const usersList = document.getElementById('userProfilesList');
  if (usersList && Array.isArray(st.users)) {
    const usersSig = JSON.stringify({
      users: st.users,
      active: st.activeUser ? st.activeUser.username : '',
    });
    if (usersSig !== lastUsersSig) {
      lastUsersSig = usersSig;
      usersList.innerHTML = st.users
        .map((u) => {
          const active = st.activeUser && st.activeUser.username === u.username;
          const displayName = u.displayName || u.display_name || u.username;
          const trakt = u.traktUsername || u.trakt_username || '';
          return `
            <button class="btn ${active ? 'pill-focus' : ''}" onclick="switchUser('${escapeAttr(u.username)}')">
              <span>${escapeHtml(displayName)}</span>
              ${trakt ? `<span style="font-size:11px; opacity:0.7;">(@${escapeHtml(trakt)})</span>` : ''}
            </button>
          `;
        })
        .join('');
    }
  }
}

let consecutiveOfflinePolls = 0;
let lanRecoveryInFlight = false;

async function refreshStatus(): Promise<void> {
  if (activeRealtimeBridge) return;
  if (!isPaired || !remoteService.getBaseUrl()) return;
  const mySeq = tvSwitchSeq;
  try {
    const st = await remoteService.getStatus();
    if (mySeq !== tvSwitchSeq) return;
    consecutiveOfflinePolls = 0;
    renderStatus(st);
  } catch (err) {
    if (mySeq !== tvSwitchSeq) return;
    if (!(err instanceof RemoteUnauthorizedError)) {
      document.getElementById('statusDot')?.classList.add('offline');
      consecutiveOfflinePolls++;
      if (consecutiveOfflinePolls >= 2 && !lanRecoveryInFlight) {
        lanRecoveryInFlight = true;
        const prevBase = remoteService.getBaseUrl();
        const hasNativeDiscovery = Boolean(nativeBridge && typeof nativeBridge.discoverTv === 'function');
        if (hasNativeDiscovery) {
          try {
            const nativeFound = TvRemoteService.normalizeHostInput(nativeBridge!.discoverTv!(prevBase) || '');
            if (nativeFound && nativeFound !== prevBase) {
              const sameTv = await isCandidateUrlForSelectedTv(nativeFound);
              if (mySeq !== tvSwitchSeq) {
                lanRecoveryInFlight = false;
                return;
              }
              if (sameTv) {
                remoteService.setBaseUrl(nativeFound);
                writeStorage(STORAGE_BASE_URL, nativeFound);
                syncApkDownloadLinks();
                consecutiveOfflinePolls = 0;
                lanRecoveryInFlight = false;
                showToast('Reconnected to SoarTV');
                void refreshStatus();
                void pollLiveState();
                return;
              }
            }
          } catch {
            // Fall through to Supabase / mDNS lookup
          }
        }
        const activeKnown = knownHouseholdTvs.find((t) => t.deviceId === activeTvDeviceId) || null;
        void TvRemoteService.resolveReachableTv(
          activeKnown,
          prevBase,
          getHouseholdDirectoryCreds(),
          undefined,
          { skipSlowSubnetScan: hasNativeDiscovery }
        )
          .then(async (resolved) => {
            if (mySeq !== tvSwitchSeq) return;
            if (
              resolved &&
              resolved.mode === 'lan' &&
              resolved.baseUrl &&
              resolved.baseUrl !== remoteService.getBaseUrl()
            ) {
              const sameTv = await isCandidateUrlForSelectedTv(resolved.baseUrl);
              if (mySeq !== tvSwitchSeq || !sameTv) return;
              remoteService.setBaseUrl(resolved.baseUrl);
              writeStorage(STORAGE_BASE_URL, resolved.baseUrl);
              syncApkDownloadLinks();
              consecutiveOfflinePolls = 0;
              showToast('Reconnected to SoarTV');
              void refreshStatus();
              void pollLiveState();
            }
          })
          .finally(() => {
            lanRecoveryInFlight = false;
          });
      }
    }
  }
}

/* ==========================================================================
   NATIVE ANDROID CALLBACKS & INTERACTION INITIALIZATION
   ========================================================================== */
function registerNativeCallbacksAndGlobals(): void {
  window.onSoarTvDiscovered = (discoveredUrl: string) => {
    const normalized = TvRemoteService.normalizeHostInput(discoveredUrl);
    if (!normalized) return;
    const currentBase = remoteService.getBaseUrl();
    if (!currentBase && !activeTvDeviceId) {
      remoteService.setBaseUrl(normalized);
      writeStorage(STORAGE_BASE_URL, normalized);
      syncApkDownloadLinks();
      void bootstrapConnectionAndAuth({ silentOffline: Boolean(remoteService.getAuthToken()) });
    } else if (normalized !== currentBase) {
      // Another TV replied on LAN — refresh the multi-TV directory without yanking away from the user's chosen TV
      void refreshHouseholdTvDirectory(false);
    }
  };

  window.onRemoteApkUpdateState = (state: string, message: string) => {
    const statusEl = document.getElementById('remoteUpdateStatusText');
    if (statusEl && message) {
      statusEl.textContent = message;
    }
    if (message) {
      showToast(message);
    }
    if (state === 'downloading') {
      const btn = document.getElementById('installRemoteUpdateBtn') as HTMLButtonElement | null;
      if (btn) btn.disabled = true;
    } else {
      const btn = document.getElementById('installRemoteUpdateBtn') as HTMLButtonElement | null;
      if (btn) btn.disabled = false;
    }
  };

  window.onSoarTvQrScanned = (rawUri: string) => {
    if (!rawUri) return;
    void handleScannedQrPayload(rawUri);
  };

  window.onSoarTvNativeQrDetected = async () => {
    if (qrVerifyInFlight) return;
    if (!activePairRequestId) {
      await requestTvPairPrompt(true);
    }
    if (!activePairRequestId || !remoteService.getBaseUrl()) {
      showToast('Show QR on TV first, then scan again');
      return;
    }
    qrVerifyInFlight = true;
    try {
      const verified = await remoteService.verifyPairing({
        requestId: activePairRequestId,
        clientId: getOrCreateClientId(),
        qrCameraDetected: true,
        deviceName: detectDeviceName(),
      });
      await completePairingSuccess(verified.token, verified.role);
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'QR expired — tap Show QR on TV and scan again');
      void requestTvPairPrompt(true);
    } finally {
      qrVerifyInFlight = false;
    }
  };

  window.onSoarTvNativeQrClosed = (reason: string) => {
    if (reason && reason.trim()) {
      showToast(reason.trim());
    }
  };

  window.onSoarTvGoogleAuthCallback = async (accessToken: string) => {
    if (!accessToken) return;
    showToast('Verifying Google Admin account with TV...');
    try {
      const res = await remoteService.exchangeGoogleToken(accessToken, detectDeviceName());
      await completePairingSuccess(res.token, res.role);
      if (Array.isArray(res.devices)) {
        lastAdminDevicesSig = '';
        renderPairedDevicesList(res.devices);
      }
    } catch (err) {
      if (err instanceof RemoteForbiddenError) {
        showToast('Google account is not in the TV owner whitelist');
      } else {
        showToast(err instanceof Error ? err.message : 'Google Admin verification failed');
      }
    }
  };

  window.onBiometricEnrollResult = (ok: boolean, errorMessage: string) => {
    refreshBiometricUiState();
    if (ok) {
      const pinEl = document.getElementById('gamingPinInput') as HTMLInputElement | null;
      if (pinEl) pinEl.value = '';
      showToast('Saved Windows PIN to Android Fingerprint KeyStore');
    } else if (errorMessage && errorMessage !== 'Cancelled') {
      showToast(errorMessage);
    }
  };

  window.onBiometricPcPinReady = async (pin: string) => {
    if (!pin) return;
    showToast('Fingerprint verified — unlocking Gaming PC...');
    try {
      const st = await remoteService.unlockLaptop(pin);
      renderGamingZone(st);
      showToast('Gaming PC unlocked wirelessly');
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Could not reach Gaming PC');
    }
  };

  window.onBiometricPcPinError = (errorMessage: string) => {
    refreshBiometricUiState();
    if (errorMessage && errorMessage !== 'Cancelled') {
      showToast(errorMessage);
    }
  };

  // Expose DOM event handlers on window for clean declarative HTML attributes
  Object.assign(window, {
    openQrPairScanner,
    startQrScanner,
    stopQrScanner,
    scanQrImageFile,
    closePairingOverlayManual,
    handlePairingBackdropClick,
    openPairingOverlayManual,
    rePairAsAdmin,
    requestTvPairPrompt,
    submitSixDigitPairCode,
    signInWithGoogleAdmin,
    toggleFullscreen,
    dismissApkBanner,
    toggleTheme,
    openSheet,
    closeSheet,
    closeAllSheets,
    handleSheetBackdropClick,
    openSearchSheet,
    selectUnifiedDockTab,
    toggleRemoteDynamicSearch,
    setBackButtonSide,
    switchTab,
    selectHouseholdTv,
    startRenameHouseholdTv,
    cancelRenameHouseholdTv,
    saveRenameHouseholdTv,
    requestRemoveHouseholdTv,
    cancelRemoveHouseholdTv,
    confirmRemoveHouseholdTv,
    refreshHouseholdTvDirectory,
    toggleAddTvPanel,
    addAnotherTvByQr,
    addTvByAddress,
    toggleTvPower,
    sendKey,
    submitText,
    clearTvInputField,
    copyTvInputToPhone,
    toggleRemotePasswordVisibility,
    toggleFieldPasswordVisibility,
    insertEmailDomain,
    dismissMirroredTvModalLocally,
    handleTvModalBackdropClick,
    copyTvModalCode,
    openTvModalExternalLink,
    triggerTvModalAction,
    askGeminiAi,
    startVoiceInput,
    syncGamingWithPc,
    wakeGamingLaptop,
    toggleShowHiddenGames,
    unlockGamingLaptop,
    unlockPcWithFingerprint,
    savePinToFingerprint,
    clearSavedFingerprintPin,
    launchGamingItem,
    setGamingItemHidden,
    loadSmartHomeDevices,
    runSmartRoutine,
    toggleDevice,
    selectSmartDevice,
    adjustTemp,
    setAcParams,
    setLightParams,
    setBoilerTimer,
    startAndroidScreenMirror,
    stopPhoneMirroring,
    cycleMirrorQuality,
    toggleMirrorAudio,
    openPhoneCastSettings,
    openNotificationPrivacySettings,
    openMirrorOptionsSheet,
    triggerMirrorAction,
    uploadMirrorMediaFile,
    navigateCastAlbum,
    jumpToCastAlbumIndex,
    toggleCastSlideshow,
    seekCastVideoToMs,
    dynStepCastZoom: (delta: number) => dynamicController?.stepCastZoom(delta),
    dynResetCastZoom: () => dynamicController?.resetCastZoom(),
    refreshMirrorTabState,
    castToTv,
    quickCastUrl,
    launchApp,
    setLauncherMode,
    triggerSelfUpdate,
    checkAllUpdates,
    checkRemoteApkUpdate,
    installRemoteApkUpdateNow,
    openTvSwitcherFromPill,
    switchUser,
    createUserProfile,
    refreshPairedDevices,
    renamePairedDevicePrompt,
    revokePairedDevice,
    changePairedDeviceRole,
    quickInviteAdmin,
    createAdminInvite,
    shareInviteLink,
    copyInviteLink,
    openInstallAppSheet,
    dynCloseRemoteSearch: () => dynamicController?.closeRemoteSearch(),
    dynReturnToLiveGameStream: () => dynamicController?.returnToLiveGameStream(),
    dynClearAppsFilter: () => dynamicController?.clearAppsFilter(),
    dynOpenPlaybackFromMini: () => dynamicController?.openPlaybackFromMini(),
    dynSubmitSearch: () => dynamicController?.submitSearch(),
    dynClearSearch: () => dynamicController?.clearSearch(),
    dynVoiceSearch: () => dynamicController?.triggerVoiceSearch(),
    dynPickHistory: (q: string) => dynamicController?.pickSearchHistory(q),
    dynClearSearchHistory: () => dynamicController?.clearSearchHistory(),
    dynExecuteSuggestion: (
      type: string,
      id: string,
      title: string,
      stremioLink: string,
      encodedPath: string,
      kind: string,
      imdbId: string,
      rowType: string
    ) => void dynamicController?.executeSuggestion(type, id, title, stremioLink, encodedPath, kind, imdbId, rowType),
    dynExecYoutube: (q: string) => dynamicController?.execYoutubeSearch(q),
    dynAskGemini: (q: string) => void dynamicController?.askGeminiFromDynamic(q),
    dynSetHomeSubTab: (sub: 'tv' | 'movie') => dynamicController?.setHomeSubTab(sub),
    dynToggleHomeSection: (key: string) => dynamicController?.toggleHomeSection(key),
    dynToggleHomeGenre: (genreKey: string) => void dynamicController?.toggleHomeGenreRow(genreKey),
    dynRunHomeItemAction: (action: string, delta: number) => void dynamicController?.runHomeItemAction(action, delta),
    dynMediaCmd: (action: string, extra?: Record<string, unknown>) => void dynamicController?.sendMediaCommand(action, extra || {}),
    dynSeekToMs: (positionMs: number) => void dynamicController?.seekToMs(positionMs),
    dynSeekStart: () => dynamicController?.onSeekSliderStart(),
    dynSeekEnd: () => dynamicController?.onSeekSliderEnd(),
    dynOpenSubtitlesSheet: () => void dynamicController?.openSubtitlesSheet(),
    dynRefreshSubtitlesSheet: () => void dynamicController?.refreshSubtitlesSheetNow(),
    dynCloseSubtitlesSheet: () => void dynamicController?.closeSubtitlesSheet(),
    dynSubtitleDelay: (dir: -1 | 1) => void dynamicController?.subtitleDelay(dir),
    dynSelectSubtitleLanguage: (index: number, label: string) => void dynamicController?.selectSubtitleLanguage(index, label),
    dynSelectSubtitleTrack: (index: number, label: string) => void dynamicController?.selectSubtitleTrack(index, label),
    dynOpenComfortSheet: () => dynamicController?.openComfortSheet(),
    dynSelectStremioStream: (index: number, signature: string) => void dynamicController?.selectStremioStream(index, signature),
    dynScrollStremioStreams: (direction: 'left' | 'right') => void dynamicController?.scrollStremioStreams(direction),
    dynSelectStremioAddon: (label: string) => void dynamicController?.selectStremioAddon(label),
    dynRefreshStremioStreams: () => void dynamicController?.refreshStremioStreams(),
    dynCaptureScreenshot: () => void dynamicController?.captureScreenshot(),
    dynShareScreenshot: () => void dynamicController?.shareLastScreenshot(),
    dynToggleRoomLights: () => dynamicController?.toggleRoomLights(),
    dynSetSleepTimer: (action: 'set' | 'add' | 'end_of_show' | 'off', value: number) =>
      void dynamicController?.setSleepTimer(action, value),
    dynUnlockPc: () => {
      if (nativeBridge && nativeBridge.isBiometricAvailable() && nativeBridge.hasSavedPcUnlockPin()) {
        unlockPcWithFingerprint();
      } else {
        openSheet('gaming-pc');
      }
    },
    dynOpenControllerScanner: () => void dynamicController?.openControllerScanner(),
    dynCloseControllersSheet: () => dynamicController?.closeControllersSheet(),
    dynPairController: (address: string) => void dynamicController?.pairDiscoveredController(address),
    dynOpenControllerEdit: (descriptor: string) => dynamicController?.openControllerEdit(descriptor),
    dynPickControllerColor: (hex: string) => dynamicController?.pickControllerEditColor(hex),
    dynSaveControllerEdit: () => void dynamicController?.saveControllerEdit(),
    dynResetControllerTag: () => void dynamicController?.resetControllerTag(),
    dynUnpairController: () => void dynamicController?.unpairController(),
    dynToggleGamePause: () => void dynamicController?.toggleGamePause(),
    dynStreamCmd: (
      action: 'pause_toggle' | 'mouse_move' | 'mouse_click' | 'mouse_scroll' | 'text' | 'toggle_stats' | 'quit_game',
      extra?: Record<string, unknown>
    ) => void remoteService.sendStreamCommand(action, extra || {}),
    dynSendStreamText: () => dynamicController?.sendStreamText(),
    dynQuitGameStream: () => dynamicController?.quitGameStream(),
    dynClearSettingsSearch: () => dynamicController?.clearSettingsSearch(),
    dynSettingAction: (action: 'jump' | 'toggle', encodedPath: string, title: string) =>
      void dynamicController?.performSettingsAction(action, encodedPath, title),
    dynToggleSmartDevice: (deviceId: string) => void toggleDevice(deviceId),
    dynTuneSmartDevice: (deviceId: string) => selectSmartDevice(deviceId),
    dynOpenAppManage: (pkg: string) => dynamicController?.openAppManageSheet(pkg),
    dynManageApp: (action: string) => void dynamicController?.runAppManage(action),
    dynSubmitInlineInput: (submit: boolean) => dynamicController?.submitInlineInput(submit),
    dynClearInlineInput: () => dynamicController?.clearInlineInput(),
    dynAppendEmailDomain: (domain: string) => dynamicController?.appendEmailDomain(domain),
    dynTriggerThumbAction: () => dynamicController?.triggerContextualThumbAction(),
  });
}

function initNativeAndBannerState(): void {
  const b = document.getElementById('apkInstallBanner');
  const fsBtn = document.getElementById('fullscreenBtn');
  const tab5Btn = document.getElementById('tab5ApkDownloadBtn');
  const bannerTitle = document.getElementById('installBannerTitle');
  const bannerSub = document.getElementById('installBannerSub');
  const apkLink = document.getElementById('apkDownloadLink');
  const iosBtn = document.getElementById('iosInstallGuideBtn');
  const ua = typeof navigator !== 'undefined' ? navigator.userAgent || '' : '';
  const isStandalonePwa =
    (typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(display-mode: standalone)').matches) ||
    Boolean(
      typeof navigator !== 'undefined' &&
        (navigator as Navigator & { standalone?: boolean }).standalone
    );
  if (typeof document !== 'undefined') {
    document.documentElement.classList.toggle('ios-standalone', isIosStandaloneWebApp(ua, isStandalonePwa));
  }
  const platform = getInstallPlatform();

  if (platform === 'installed_app') {
    if (b) b.classList.add('hidden');
    if (fsBtn) fsBtn.style.display = 'none';
    if (IS_NATIVE_APK && tab5Btn) tab5Btn.style.display = 'none';
    return;
  }

  if (platform === 'ios_browser') {
    if (bannerTitle) bannerTitle.textContent = 'Add SoarTV to iPhone Home Screen';
    if (bannerSub) bannerSub.textContent = 'Full-screen app icon · Keeps your access automatically';
    if (apkLink) apkLink.style.display = 'none';
    if (iosBtn) iosBtn.style.display = 'inline-flex';
  } else {
    if (bannerTitle) bannerTitle.textContent = 'Install SoarTV Remote App';
    if (bannerSub) bannerSub.textContent = 'Edge-to-edge · Hardware Volume · Fingerprint';
    if (apkLink) apkLink.style.display = 'inline-flex';
    if (iosBtn) iosBtn.style.display = 'none';
  }

  try {
    if (sessionStorage.getItem('soartv_hide_apk_banner') === '1' && b) {
      b.classList.add('hidden');
    }
  } catch {
    // Ignore
  }
}

function applyOkPadVisualState(
  shell: HTMLElement,
  orb: HTMLElement,
  vis: OkPadVisualState
): void {
  orb.style.setProperty('--ok-dx', `${vis.offsetX}px`);
  orb.style.setProperty('--ok-dy', `${vis.offsetY}px`);
  shell.classList.toggle('is-pressed', vis.pressed);
  shell.classList.toggle('is-hinting', vis.hintActive);
  shell.classList.toggle('is-sliding', Boolean(vis.activeDir));
  shell.classList.toggle('is-hold-triggered', vis.holdTriggered);
  if (vis.activeDir) {
    shell.setAttribute('data-dir', vis.activeDir);
  } else {
    shell.removeAttribute('data-dir');
  }
}

function openTvSwitcherFromPill(): void {
  if (Date.now() < suppressTvPillClickUntilMs) return;
  openSheet('tvs');
}

function initTvPillSwipeGesture(): void {
  const pill = document.getElementById('tvScreenTriggerBtn');
  if (!pill) return;

  let pointerId: number | null = null;
  let startX = 0;
  let startY = 0;
  let swiped = false;

  pill.addEventListener('pointerdown', (e) => {
    if (e.button !== 0 && e.pointerType === 'mouse') return;
    pointerId = e.pointerId;
    startX = e.clientX;
    startY = e.clientY;
    swiped = false;
    try {
      pill.setPointerCapture(e.pointerId);
    } catch {
      // Ignore capture errors
    }
  });

  pill.addEventListener('pointermove', (e) => {
    if (pointerId !== e.pointerId || swiped) return;
    const dx = e.clientX - startX;
    const dy = e.clientY - startY;
    if (Math.abs(dy) >= 22 && Math.abs(dy) > Math.abs(dx) * 1.15) {
      swiped = true;
      suppressTvPillClickUntilMs = Date.now() + 420;
      const dir: 'next' | 'prev' = dy < 0 ? 'next' : 'prev';
      const nextTv = resolveNextTvInCycle(
        knownHouseholdTvs,
        activeTvDeviceId,
        remoteService.getBaseUrl(),
        dir
      );
      if (typeof navigator !== 'undefined' && navigator.vibrate) {
        try {
          navigator.vibrate(12);
        } catch {
          // Ignore
        }
      }
      if (!nextTv) {
        showToast(
          knownHouseholdTvs.length <= 1
            ? 'Only 1 TV saved · Tap to add another TV'
            : 'No other TV found'
        );
        return;
      }
      const nameEl = document.getElementById('tvPillName');
      if (nameEl) {
        nameEl.classList.remove('tv-pill-slide-up', 'tv-pill-slide-down');
        void nameEl.offsetWidth;
        nameEl.classList.add(dir === 'next' ? 'tv-pill-slide-up' : 'tv-pill-slide-down');
      }
      void selectHouseholdTv(nextTv.deviceId);
    }
  });

  const endSwipe = (e: PointerEvent) => {
    if (pointerId !== e.pointerId) return;
    pointerId = null;
    try {
      if (pill.hasPointerCapture(e.pointerId)) {
        pill.releasePointerCapture(e.pointerId);
      }
    } catch {
      // Ignore
    }
  };
  pill.addEventListener('pointerup', endSwipe);
  pill.addEventListener('pointercancel', endSwipe);
}

function dismissSheetByOverlayId(overlayId: string): void {
  if (!overlayId) return;
  if (overlayId === 'sheet-subtitles') {
    void dynamicController?.closeSubtitlesSheet();
    return;
  }
  if (overlayId === 'sheet-controllers') {
    dynamicController?.closeControllersSheet();
    return;
  }
  if (overlayId === 'sheet-tv-modal') {
    dismissMirroredTvModalLocally();
    return;
  }
  if (overlayId === 'pairingOverlay') {
    if (isPaired) {
      closePairingOverlayManual();
    }
    return;
  }
  if (overlayId.startsWith('sheet-')) {
    closeSheet(overlayId.slice('sheet-'.length));
    return;
  }
  document.getElementById(overlayId)?.classList.remove('visible');
}

function initSheetSwipeToDismiss(): void {
  const overlays = document.querySelectorAll<HTMLElement>('.sheet-overlay');
  overlays.forEach((overlay) => {
    const card = overlay.querySelector<HTMLElement>('.sheet-card');
    const handle = card?.querySelector<HTMLElement>('.sheet-handle');
    if (!card || !handle) return;

    let pointerId: number | null = null;
    let startX = 0;
    let startY = 0;
    let lastY = 0;
    let lastTime = 0;
    let prevY = 0;
    let prevTime = 0;
    let startedOnHandle = false;
    let startedOnHead = false;
    let dragging = false;
    let dismissing = false;
    let snapCleanupTimer: ReturnType<typeof setTimeout> | null = null;

    const resetStyles = () => {
      if (snapCleanupTimer) {
        clearTimeout(snapCleanupTimer);
        snapCleanupTimer = null;
      }
      card.classList.remove('is-dragging', 'is-snapping');
      overlay.classList.remove('is-dragging-sheet', 'is-snapping-sheet');
      card.style.transform = '';
      overlay.style.opacity = '';
    };

    const snapBack = () => {
      card.classList.remove('is-dragging');
      overlay.classList.remove('is-dragging-sheet');
      card.classList.add('is-snapping');
      overlay.classList.add('is-snapping-sheet');
      card.style.transform = 'translate3d(0, 0, 0)';
      overlay.style.opacity = '';
      if (snapCleanupTimer) clearTimeout(snapCleanupTimer);
      snapCleanupTimer = setTimeout(resetStyles, 230);
    };

    card.addEventListener('pointerdown', (e) => {
      if (dismissing) return;
      if (e.button !== 0 && e.pointerType === 'mouse') return;
      const target = e.target as HTMLElement | null;
      if (!target) return;
      // Never hijack taps on buttons, links, inputs, selects, or disclosure summaries
      if (target.closest('button, a, input, select, textarea, label, summary')) return;

      const onHandle = Boolean(target.closest('.sheet-handle'));
      const onHead = Boolean(target.closest('.sheet-head'));
      if (!onHandle && !onHead && card.scrollTop > 1) return;

      if (snapCleanupTimer) {
        clearTimeout(snapCleanupTimer);
        snapCleanupTimer = null;
      }
      pointerId = e.pointerId;
      startX = e.clientX;
      startY = e.clientY;
      lastY = e.clientY;
      prevY = e.clientY;
      const now = performance.now();
      lastTime = now;
      prevTime = now;
      startedOnHandle = onHandle;
      startedOnHead = onHead;
      dragging = false;

      if (onHandle) {
        try {
          card.setPointerCapture(e.pointerId);
        } catch {
          // Ignore capture errors
        }
      }
    });

    card.addEventListener('pointermove', (e) => {
      if (pointerId !== e.pointerId || dismissing) return;
      const dx = e.clientX - startX;
      const dy = e.clientY - startY;

      if (!dragging) {
        const threshold = startedOnHandle ? 4 : startedOnHead ? 8 : 12;
        if (!startedOnHandle && card.scrollTop > 1) {
          pointerId = null;
          return;
        }
        if (Math.abs(dx) > Math.abs(dy) * 1.15 && Math.abs(dx) > 10 && !startedOnHandle) {
          pointerId = null;
          return;
        }
        if (dy < threshold && !(startedOnHandle && dy < -threshold)) {
          return;
        }
        dragging = true;
        card.classList.remove('is-snapping');
        overlay.classList.remove('is-snapping-sheet');
        card.classList.add('is-dragging');
        overlay.classList.add('is-dragging-sheet');
        try {
          if (!card.hasPointerCapture(e.pointerId)) {
            card.setPointerCapture(e.pointerId);
          }
        } catch {
          // Ignore capture errors
        }
      }

      const now = performance.now();
      if (now - lastTime >= 16) {
        prevY = lastY;
        prevTime = lastTime;
      }
      lastY = e.clientY;
      lastTime = now;

      const visualDy = dy >= 0 ? dy : dy * 0.16;
      card.style.transform = `translate3d(0, ${visualDy.toFixed(1)}px, 0)`;
      if (dy > 0) {
        const nextOpacity = Math.max(0.45, 1 - dy / 460);
        overlay.style.opacity = nextOpacity.toFixed(3);
      } else {
        overlay.style.opacity = '';
      }
    });

    const finishDrag = (e: PointerEvent, cancelled: boolean) => {
      if (pointerId !== e.pointerId) return;
      pointerId = null;
      try {
        if (card.hasPointerCapture(e.pointerId)) {
          card.releasePointerCapture(e.pointerId);
        }
      } catch {
        // Ignore release errors
      }
      if (!dragging) return;
      dragging = false;

      if (cancelled) {
        snapBack();
        return;
      }

      const dy = e.clientY - startY;
      const dt = Math.max(1, performance.now() - prevTime);
      const velocity = (e.clientY - prevY) / dt;
      const canDismiss = overlay.id !== 'pairingOverlay' || isPaired;

      if (canDismiss && shouldDismissSheetSwipe(dy, velocity)) {
        dismissing = true;
        card.classList.remove('is-dragging');
        overlay.classList.remove('is-dragging-sheet');
        card.classList.add('is-snapping');
        overlay.classList.add('is-snapping-sheet');
        card.style.transform = 'translate3d(0, 110%, 0)';
        overlay.style.opacity = '0';
        if (typeof navigator !== 'undefined' && navigator.vibrate) {
          try {
            navigator.vibrate(8);
          } catch {
            // Ignore
          }
        }
        snapCleanupTimer = setTimeout(() => {
          dismissSheetByOverlayId(overlay.id);
          resetStyles();
          dismissing = false;
        }, 175);
      } else {
        snapBack();
      }
    };

    card.addEventListener('pointerup', (e) => finishDrag(e, false));
    card.addEventListener('pointercancel', (e) => finishDrag(e, true));
  });
}

function initOkPadOrb(): void {
  const shell = document.getElementById('okPadShell');
  const orb = document.getElementById('okPadOrb');
  if (!shell || !orb) return;

  okPadController?.dispose();
  okPadController = new OkPadGestureController({
    onTapOk: () => {
      void sendKey('ok');
    },
    onHoldOk: () => {
      void sendKey('hold_ok');
      showToast('Context Menu');
    },
    onDirection: (dir) => {
      void sendKey(dir);
    },
    onVisualStateChange: (vis) => {
      applyOkPadVisualState(shell, orb, vis);
    },
  });

  let activePointerId: number | null = null;

  // Bind directly to the generous invisible halo (`#okPadShell`) so blind-use taps & drags
  // that land slightly off-center around the visual OK button still register gracefully!
  shell.addEventListener('pointerdown', (e) => {
    if (e.button !== 0 && e.pointerType === 'mouse') return;
    if (activePointerId !== null) return;
    dismissOkIdleHintForSession();
    activePointerId = e.pointerId;
    try {
      shell.setPointerCapture(e.pointerId);
    } catch {
      // Ignore pointer capture errors on synthetic events
    }
    okPadController?.onPointerDown(e.clientX, e.clientY);
  });

  shell.addEventListener('pointermove', (e) => {
    if (activePointerId !== e.pointerId) return;
    okPadController?.onPointerMove(e.clientX, e.clientY);
  });

  const finishPointer = (e: PointerEvent, cancelled: boolean) => {
    if (activePointerId !== e.pointerId) return;
    activePointerId = null;
    try {
      if (shell.hasPointerCapture(e.pointerId)) {
        shell.releasePointerCapture(e.pointerId);
      }
    } catch {
      // Ignore release errors
    }
    if (cancelled) {
      okPadController?.onPointerCancel();
    } else {
      okPadController?.onPointerUp();
    }
  };

  shell.addEventListener('pointerup', (e) => finishPointer(e, false));
  shell.addEventListener('pointercancel', (e) => finishPointer(e, true));
  shell.addEventListener('contextmenu', (e) => e.preventDefault());

  // Stop the subtle idle chevron animation once per app session after the first interactive tap
  const mainViewport = document.getElementById('mainViewport');
  mainViewport?.addEventListener(
    'click',
    () => {
      dismissOkIdleHintForSession();
    },
    { capture: true, once: true }
  );
}

function initKeyboardAndSheetListeners(): void {
  // Live keystroke, IME composition & native paste mirroring straight to TV + Enter/Done submits
  const remoteInputEl = document.getElementById('remoteTextInput') as HTMLInputElement | null;
  remoteInputEl?.addEventListener('compositionstart', () => {
    isComposingIme = true;
    lastLocalEditAtMs = Date.now();
  });
  remoteInputEl?.addEventListener('compositionend', () => {
    isComposingIme = false;
    lastLocalEditAtMs = Date.now();
    isSearchInputDirty = true;
    updateCopyTvInputButtonVisibility();
    updateEmailDomainBarVisibility(currentRemoteInputKind);
    scheduleLiveTvMirror(false);
  });
  remoteInputEl?.addEventListener('input', () => {
    lastLocalEditAtMs = Date.now();
    isSearchInputDirty = true;
    updateCopyTvInputButtonVisibility();
    updateEmailDomainBarVisibility(currentRemoteInputKind);
    scheduleLiveTvMirror(false);
  });
  remoteInputEl?.addEventListener('paste', () => {
    lastLocalEditAtMs = Date.now();
    isSearchInputDirty = true;
    setTimeout(() => {
      updateCopyTvInputButtonVisibility();
      updateEmailDomainBarVisibility(currentRemoteInputKind);
      if (activeFocusedInput?.active || (currentStatus && currentStatus.activeScreen === 0)) {
        scheduleLiveTvMirror(true);
      } else if (remoteInputEl && remoteInputEl.value.trim()) {
        void remoteService.sendText(remoteInputEl.value.trim(), false);
      }
    }, 0);
  });
  remoteInputEl?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !isComposingIme) {
      e.preventDefault();
      void submitText(true);
    }
  });
  document.getElementById('addTvHostInput')?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      void addTvByAddress();
    }
  });
  document.getElementById('pairCodeInput')?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      void submitSixDigitPairCode();
    }
  });

  // Escape key closes open sheets or remote search cleanly
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      closeAllSheets();
      dynamicController?.closeRemoteSearch();
    }
  });
}

function initVisibilityAwarePolling(): void {
  // PERF-15: Pause background polling when phone screen is off or tab is hidden
  setInterval(() => {
    const action = resolveOfflineReconnectAction({
      isPaired,
      hasSavedToken: Boolean(remoteService.getAuthToken()),
      hasBaseUrl: Boolean(remoteService.getBaseUrl()),
      isHidden: document.visibilityState === 'hidden',
    });
    if (action === 'poll_status') {
      void refreshStatus();
    } else if (action === 'retry_bootstrap') {
      void bootstrapConnectionAndAuth({ silentOffline: true });
    }
  }, 4000);

  window.onSoarTvMirrorState = (state: string, message: string) => {
    nativeMirrorRunning = state === 'active' || state === 'connecting';
    if (state === 'cancelled') {
      // Defense-in-depth: if a TV waiting session was armed by an older flow, close it immediately
      if (cachedMirrorStatus?.session?.active && cachedMirrorStatus.session.mode === 'waiting') {
        void remoteService.mirrorAction('stop');
        cachedMirrorStatus = {
          ...cachedMirrorStatus,
          session: { ...cachedMirrorStatus.session, active: false, mode: 'idle' },
        };
      }
      if (message) showToast(message);
      dynamicController?.onExternalDataUpdated();
      void refreshMirrorTabState();
      return;
    }
    if (message) showToast(message);
    dynamicController?.onExternalDataUpdated();
    void refreshMirrorTabState();
  };

  setInterval(() => {
    if (document.visibilityState === 'hidden') return;
    if (dynamicController?.getActiveDockTab() === 'mirror') {
      void refreshMirrorTabState();
    }
  }, 2500);

  document.addEventListener('visibilitychange', () => {
    updateFastInputPollingState();
    if (document.visibilityState === 'visible') {
      void refreshMirrorTabState();
      if (isPaired) {
        wakeTvOnRemoteActivity();
        void pollLiveState();
        void refreshStatus();
      } else if (remoteService.getAuthToken() && remoteService.getBaseUrl()) {
        void bootstrapConnectionAndAuth({ silentOffline: true });
      } else if (activePairRequestId && !pairPollTimer) {
        startPairingPollLoop();
      }
    }
  });
}

function initKeyboardViewportLift(): void {
  if (typeof window === 'undefined') return;
  let baselineHeight = Math.max(window.innerHeight, window.visualViewport?.height ?? 0);
  const updateOffset = () => {
    const vv = window.visualViewport;
    const vvHeight = vv ? vv.height : window.innerHeight;
    const vvOffsetTop = vv ? vv.offsetTop : 0;
    if (window.innerHeight > baselineHeight) {
      baselineHeight = window.innerHeight;
    }
    const kbOffset = computeKeyboardOffsetPx(window.innerHeight, vvHeight, vvOffsetTop);
    const resizedShrink = Math.max(0, baselineHeight - Math.min(window.innerHeight, vvHeight));
    const keyboardOpen = kbOffset > 100 || resizedShrink > 130;
    document.documentElement.style.setProperty('--kb-offset', `${kbOffset}px`);
    document.documentElement.classList.toggle('kb-open', keyboardOpen);
  };
  window.visualViewport?.addEventListener('resize', updateOffset);
  window.visualViewport?.addEventListener('scroll', updateOffset);
  window.addEventListener('resize', updateOffset);
  updateOffset();
}

function bootCompanionRemote(): void {
  if (typeof document === 'undefined') return;
  initDynamicController();
  registerNativeCallbacksAndGlobals();
  initNativeAndBannerState();
  initKeyboardViewportLift();
  applyBackButtonSide(getBackButtonSide());
  applyRoleVisibility(currentRole);
  syncUnifiedDockVisibility();
  const activeSavedTv = knownHouseholdTvs.find(
    (t) =>
      (activeTvDeviceId && t.deviceId === activeTvDeviceId) ||
      (Boolean(t.lanIp) && TvRemoteService.buildTvBaseUrl(t) === remoteService.getBaseUrl())
  );
  if (activeSavedTv) {
    updateActiveTvNameUi(activeSavedTv.deviceName, activeSavedTv.model);
  }
  updateTvPowerButtonUi();
  renderHouseholdTvSwitcher();
  cachedSmartHomeDevices = loadCachedSmartHomeDevices(getActiveSmartHomeCacheKey());
  if (cachedSmartHomeDevices.length > 0) {
    smartHomeLoadState = 'ready';
    renderSmartHomeSection(cachedSmartHomeDevices);
  }
  dynamicController?.onTabActivated();
  initOkPadOrb();
  initTvPillSwipeGesture();
  initSheetSwipeToDismiss();
  initKeyboardAndSheetListeners();
  initVisibilityAwarePolling();
  void bootstrapConnectionAndAuth();
}

bootCompanionRemote();

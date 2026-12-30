/**
 * Strict TypeScript domain interfaces and service class for the SoarTV Companion Remote App.
 * Encapsulates all HTTP/REST communication, hardware-backed Bearer authentication, QR/6-digit
 * pairing, Google Admin OAuth recovery, Role-Based Access Control (RBAC), and wireless PC unlock
 * with the TV Launcher's embedded RemoteControlServer (:8484).
 */

export type RemoteRole = 'GUEST' | 'HOUSEHOLD' | 'ADMIN';

export interface UserProfile {
  id: string;
  username: string;
  displayName: string;
  avatarColor: string;
  traktUsername: string;
  isDefault: boolean;
  display_name?: string;
  avatar_color?: string;
  trakt_username?: string;
  is_default?: boolean;
}

export interface SmartHomeDevice {
  id: string;
  name: string;
  protocol: 'SENSIBO_AC' | 'WIZ_LIGHT' | 'SWITCHER_BOILER' | 'TUYA_AC' | string;
  icon?: string;
  symbol?: string;
  isOn: boolean;
  on?: boolean;
  statusText: string;
  status?: string;
  targetTempCelsius: number;
  targetTemp?: number;
  acMode?: 'cool' | 'heat' | 'dry' | 'fan' | string;
  fanLevel?: 'auto' | 'low' | 'medium' | 'high' | string;
  brightness?: number;
  colorTempK?: number;
  timerMinutes?: number;
  macAddress?: string;
  currentIp?: string;
}

export interface PhoneMirrorAlbumItem {
  id: string;
  kind: 'photo' | 'video' | string;
  title: string;
  index: number;
}

export interface LocalCastAlbumItem {
  id: string;
  name: string;
  kind: 'photo' | 'video';
  previewUrl: string;
  uploaded: boolean;
  uploading: boolean;
  failed: boolean;
}

export interface LocalCastAlbumState {
  batchId: string;
  items: LocalCastAlbumItem[];
  currentIndex: number;
  slideshowActive: boolean;
  uploadedCount: number;
  totalCount: number;
}

export function resolveNextAlbumIndex(current: number, total: number, delta: number): number {
  if (total <= 0) return -1;
  const base = current < 0 ? 0 : current;
  const m = (base + delta) % total;
  return m < 0 ? m + total : m;
}

export interface CastZoomTransform {
  scale: number;
  panX: number;
  panY: number;
}

export const CAST_ZOOM_MIN = 1;
export const CAST_ZOOM_MAX = 6;

export function clampCastZoomTransform(
  rawScale: number,
  rawPanX: number,
  rawPanY: number
): CastZoomTransform {
  if (!Number.isFinite(rawScale) || rawScale <= 1.01) {
    return { scale: 1, panX: 0, panY: 0 };
  }
  const scale = Math.max(CAST_ZOOM_MIN, Math.min(CAST_ZOOM_MAX, rawScale));
  const maxPan = Math.max(0, (scale - 1) * 0.5);
  const px = Number.isFinite(rawPanX) ? Math.max(-maxPan, Math.min(maxPan, rawPanX)) : 0;
  const py = Number.isFinite(rawPanY) ? Math.max(-maxPan, Math.min(maxPan, rawPanY)) : 0;
  return {
    scale: Math.round(scale * 1000) / 1000,
    panX: Math.round(px * 10000) / 10000,
    panY: Math.round(py * 10000) / 10000,
  };
}

export function computePinchZoomStep(
  start: CastZoomTransform,
  startDistPx: number,
  curDistPx: number,
  deltaMidX: number,
  deltaMidY: number,
  stageWidthPx: number,
  stageHeightPx: number
): CastZoomTransform {
  const safeStartDist = Math.max(10, startDistPx);
  const ratio = Math.max(0.1, curDistPx) / safeStartDist;
  const safeW = Math.max(80, stageWidthPx);
  const safeH = Math.max(80, stageHeightPx);
  return clampCastZoomTransform(
    start.scale * ratio,
    start.panX + deltaMidX / safeW,
    start.panY + deltaMidY / safeH
  );
}

export function resolveCastSwipeDirection(
  deltaX: number,
  deltaY: number,
  minDistancePx: number = 42
): -1 | 1 | 0 {
  if (Math.abs(deltaX) < minDistancePx) return 0;
  if (Math.abs(deltaY) > Math.abs(deltaX) * 0.85) return 0;
  return deltaX < 0 ? 1 : -1;
}

export interface PhoneMirrorSessionState {
  active: boolean;
  mode: 'idle' | 'waiting' | 'screen' | 'photo' | 'video' | string;
  deviceName: string;
  platform: string;
  quality: string;
  audioEnabled: boolean;
  videoWidth: number;
  videoHeight: number;
  mediaTitle: string;
  updatedAtMs: number;
  albumId?: string;
  albumIndex?: number;
  albumTotal?: number;
  mediaPaused?: boolean;
  mediaPositionMs?: number;
  mediaDurationMs?: number;
  photoRotationDeg?: number;
  albumItems?: PhoneMirrorAlbumItem[];
}

export interface PhoneMirrorStatusResponse {
  ok: boolean;
  tvName: string;
  lanUrl: string;
  quickCastUrl: string;
  tcpPort: number;
  googleCastAvailable: boolean;
  airPlayAvailable: boolean;
  airPlayAppName: string;
  airPlayPackage: string;
  session: PhoneMirrorSessionState;
}

export interface PhoneMirrorStartResponse {
  ok: boolean;
  tcpPort: number;
  sessionToken: string;
  tvName: string;
  lanUrl: string;
}

export type PhoneMirrorRemoteAction =
  | 'open_waiting'
  | 'stop'
  | 'play_pause'
  | 'rotate'
  | 'zoom'
  | 'zoom_reset'
  | 'next'
  | 'prev'
  | 'jump'
  | 'seek'
  | 'rewind'
  | 'fast_forward'
  | 'launch_airplay'
  | 'install_airplay'
  | 'open_cast_settings'
  | 'cast_url';

export interface ShelfAppItem {
  pkg: string;
  label: string;
}

export interface GamingGameItem {
  id: string;
  title: string;
  category: 'system' | 'steam' | 'standalone' | string;
  cmd: string;
  hidden: boolean;
  imageUrl?: string;
  lastPlayedAt?: number;
}

export interface GamingControllerTelemetry {
  descriptor: string;
  name: string;
  deviceName?: string;
  customName?: string;
  color: string;
  colorName?: string;
  tagged: boolean;
  connected: boolean;
  batteryPercent: number;
  charging: boolean;
  powerStatus?: string;
}

export interface GamingStatus {
  laptopIp: string;
  awake: boolean;
  locked: boolean;
  hdmiConnected: boolean;
  sunshineRunning: boolean;
  batteryPercent?: number;
  batteryCharging?: boolean;
  batteryFull?: boolean;
  controllerSummary?: string;
  connectedControllers?: string[];
  controllers?: GamingControllerTelemetry[];
  allKnownControllers?: GamingControllerTelemetry[];
  continuePlaying?: GamingGameItem[];
  games: GamingGameItem[];
}

/**
 * Formats a connected controller's pill label with battery percentage or connected-to-power state.
 */
export function formatControllerBadgeLabel(
  ctrl: Pick<GamingControllerTelemetry, 'name' | 'batteryPercent' | 'charging'>
): string {
  const base = (ctrl.name || '').trim() || 'Gamepad';
  if (typeof ctrl.batteryPercent === 'number' && ctrl.batteryPercent >= 0) {
    return `${base} · ${ctrl.batteryPercent}%`;
  }
  if (ctrl.charging) {
    return `${base} · Connected to Power`;
  }
  return base;
}

export type RemoteDockTabId = 'dynamic' | 'remote' | 'gaming' | 'smarthome' | 'cast' | 'apps';
export type DefaultStartupTab = 'remote' | 'dynamic';
export type BackButtonSide = 'left' | 'right';
export type SmartHomeIconKind = 'ac' | 'lightbulb' | 'shower' | 'device';

/**
 * Resolves the persisted side placement (`'left'` default, or `'right'`) for the Back button
 * flanking the centered OK-Pad orb above the bottom dock.
 */
export function resolveBackButtonSide(savedPref?: string | null): BackButtonSide {
  return (savedPref || '').trim().toLowerCase() === 'right' ? 'right' : 'left';
}

export interface ResolvedTabVisibility {
  gaming: boolean;
  mirror: boolean;
  smarthome: boolean;
  visibleDockTabs: RemoteDockTabId[];
  visibleScreenIndices: number[];
}

export const SOARTV_THEME_META = {
  dark: {
    themeColor: '#0E1024',
    navColor: '#0A1522',
  },
  light: {
    themeColor: '#F7F9FF',
    navColor: '#EEF3FC',
  },
} as const;

/**
 * Resolves a quick tap at normalized coordinates `(relX, relY)` in `[0..1]` on the Liquid Glass
 * Clickpad into directional edge clicks (`up`/`down`/`left`/`right`) or center `ok`.
 */
export function resolveTouchpadTapAction(
  relX: number,
  relY: number
): 'up' | 'down' | 'left' | 'right' | 'ok' {
  const dx = relX - 0.5;
  const dy = relY - 0.5;
  const edgeThreshold = 0.28;
  if (Math.abs(dx) < edgeThreshold && Math.abs(dy) < edgeThreshold) {
    return 'ok';
  }
  if (Math.abs(dx) > Math.abs(dy)) {
    return dx < 0 ? 'left' : 'right';
  }
  return dy < 0 ? 'up' : 'down';
}

/**
 * Returns the Twilight Aurora (Dark) or Luminous Pearl Glass (Light) system bar colors.
 */
export function getThemeColorMeta(dark: boolean): { themeColor: string; navColor: string } {
  return dark ? SOARTV_THEME_META.dark : SOARTV_THEME_META.light;
}

/**
 * Resolves visible TV Top-Bar screen indices and mobile Bottom Dock tabs from `TvStatus.enabledTabs`
 * so hidden optional TV tabs (Gaming, Phone Mirroring, Smart-Home) never appear on the phone remote.
 */
export function resolveTabVisibility(enabledTabs?: TvStatus['enabledTabs']): ResolvedTabVisibility {
  const gaming = enabledTabs ? enabledTabs.gaming !== false : true;
  const mirror = enabledTabs ? enabledTabs.mirror !== false : true;
  const smarthome = enabledTabs ? enabledTabs.smarthome !== false : true;

  const visibleDockTabs: RemoteDockTabId[] = ['dynamic', 'remote'];
  if (gaming) visibleDockTabs.push('gaming');
  if (smarthome) visibleDockTabs.push('smarthome');
  if (mirror) visibleDockTabs.push('cast');
  visibleDockTabs.push('apps');

  const visibleScreenIndices: number[] = [0, 1, 2];
  if (gaming) visibleScreenIndices.push(3);
  if (mirror) visibleScreenIndices.push(4);
  if (smarthome) visibleScreenIndices.push(5);
  visibleScreenIndices.push(6);

  return {
    gaming,
    mirror,
    smarthome,
    visibleDockTabs,
    visibleScreenIndices,
  };
}

/**
 * Resolves the fallback mobile dock tab when the currently active tab becomes disabled by `enabledTabs`.
 */
export function resolveFallbackDockTab(
  activeTabId: string,
  visibility: ResolvedTabVisibility
): RemoteDockTabId {
  if (visibility.visibleDockTabs.includes(activeTabId as RemoteDockTabId)) {
    return activeTabId as RemoteDockTabId;
  }
  return 'remote';
}

/**
 * Resolves the user's preferred startup tab (`'remote'` default, or `'dynamic'` when chosen in Settings).
 */
export function resolveInitialDockTab(
  savedPref?: string | null,
  visibility?: ResolvedTabVisibility
): DefaultStartupTab {
  const clean = (savedPref || '').trim().toLowerCase();
  if (clean === 'dynamic') {
    if (!visibility || visibility.visibleDockTabs.includes('dynamic')) {
      return 'dynamic';
    }
  }
  return 'remote';
}

/**
 * Maps a Smart-Home device protocol/symbol to its monochrome vector icon kind matching `smarthome.webp`.
 */
export function resolveSmartHomeIconKind(
  device: Pick<SmartHomeDevice, 'protocol' | 'icon' | 'symbol'>
): SmartHomeIconKind {
  const proto = (device.protocol || '').toUpperCase();
  const sym = (device.symbol || device.icon || '').toLowerCase();
  if (proto === 'SENSIBO_AC' || proto === 'TUYA_AC' || sym === 'ac' || sym === 'snowflake') {
    return 'ac';
  }
  if (proto === 'WIZ_LIGHT' || sym === 'lightbulb' || sym === 'lamp') {
    return 'lightbulb';
  }
  if (proto === 'SWITCHER_BOILER' || sym === 'shower' || sym === 'flame' || sym === 'boiler') {
    return 'shower';
  }
  return 'device';
}

/**
 * Formats a game card subtitle below 16:9 artwork matching `GamingScreenRenderer.formatGameSubtitle`.
 */
export function formatGameSubtitle(
  game: Pick<GamingGameItem, 'category' | 'hidden' | 'lastPlayedAt'>
): string {
  const cat = (game.category || '').toLowerCase();
  let base = 'PC Game';
  if (cat === 'steam') base = 'Steam';
  else if (cat === 'heroic') base = 'Heroic Games';
  else if (cat === 'epic' || cat === 'legendary') base = 'Epic Games';
  if (game.hidden) return `${base} · Hidden`;
  if (typeof game.lastPlayedAt === 'number' && game.lastPlayedAt > 0) {
    return `${base} · Recently Played`;
  }
  return base;
}

export type TvInputKind = 'search' | 'email' | 'password' | 'username' | 'text';

export const EMAIL_DOMAIN_SUGGESTIONS = [
  '@gmail.com',
  '@outlook.com',
  '@hotmail.com',
  '@icloud.com',
  '@yahoo.com',
] as const;

export interface TvFocusedInput {
  active: boolean;
  text: string;
  hint?: string;
  packageName?: string;
  appLabel?: string;
  isPassword?: boolean;
  inputKind?: TvInputKind | string;
  revision?: number;
  updatedAtMs?: number;
}

export interface RemoteInputAttributes {
  type: 'search' | 'email' | 'password' | 'text';
  inputMode: 'search' | 'email' | 'text';
  autocomplete: string;
  autocorrect: 'on' | 'off';
  autocapitalize: 'none' | 'sentences';
  spellcheck: boolean;
  enterKeyHint: 'search' | 'done';
  name: string;
}

export interface PrimarySubmitButtonState {
  showSearchIcon: boolean;
  label: string;
  ariaLabel: string;
}

export interface TvPowerResult {
  ok: boolean;
  action: 'on' | 'off' | 'toggle';
  screenOn?: boolean;
  method?: string;
  message?: string;
}

export interface SmartHomeStatusResponse {
  ok: boolean;
  enabled?: boolean;
  tvRoom?: string;
  devices: SmartHomeDevice[];
  lightRooms?: string[];
}

/**
 * Normalizes a raw TV `inputKind` token into a supported {@link TvInputKind} or empty string.
 */
export function normalizeTvInputKind(raw?: string | null): TvInputKind | '' {
  const clean = (raw || '').trim().toLowerCase();
  if (
    clean === 'search' ||
    clean === 'email' ||
    clean === 'password' ||
    clean === 'username' ||
    clean === 'text'
  ) {
    return clean;
  }
  return '';
}

/**
 * Classifies the active remote keyboard context (`search`, `email`, `password`, `username`, or
 * general `text`) from the TV's `focusedInput` metadata and active launcher screen so autofill,
 * keyboard suggestions, email-domain chips, password visibility, and the Search/Done action button
 * all behave natively.
 */
export function classifyRemoteInputContext(
  focusedInput: TvFocusedInput | null | undefined,
  activeScreen: number = 1
): TvInputKind {
  if (!focusedInput || !focusedInput.active) {
    return 'search';
  }
  if (focusedInput.isPassword) {
    return 'password';
  }
  const explicit = normalizeTvInputKind(focusedInput.inputKind);
  if (explicit && explicit !== 'text') {
    return explicit;
  }

  const hint = (focusedInput.hint || '').trim().toLowerCase();
  const appLabel = (focusedInput.appLabel || '').trim().toLowerCase();
  const pkg = (focusedInput.packageName || '').trim().toLowerCase();

  if (
    hint.includes('password') ||
    hint.includes('passcode') ||
    hint.includes('secret') ||
    /\bpin\b/.test(hint) ||
    hint.includes('סיסמ')
  ) {
    return 'password';
  }
  if (
    hint.includes('email') ||
    hint.includes('e-mail') ||
    hint.includes('gmail') ||
    hint.includes('outlook') ||
    hint.includes('mail') ||
    hint.includes('אימייל') ||
    hint.includes('מייל') ||
    hint.includes('דוא"ל')
  ) {
    return 'email';
  }
  if (
    hint.includes('search') ||
    hint.includes('find ') ||
    hint === 'find' ||
    hint.includes('query') ||
    hint.includes('look for') ||
    hint.includes('movies') ||
    hint.includes('shows') ||
    hint.includes('חיפוש') ||
    hint.includes('חפש')
  ) {
    return 'search';
  }
  if (
    hint.includes('username') ||
    hint.includes('user name') ||
    hint.includes('account') ||
    hint.includes('sign in') ||
    hint.includes('log in') ||
    hint.includes('login') ||
    hint.includes('phone number') ||
    hint.includes('שם משתמש') ||
    hint.includes('התחבר')
  ) {
    return 'username';
  }
  if (
    activeScreen === 0 &&
    (!pkg || pkg === 'io.soartv' || appLabel === 'soartv')
  ) {
    return 'search';
  }
  return 'text';
}

/**
 * Resolves HTML input attributes that unlock mobile OS keyboard autofill, predictive auto-completion,
 * and spellcheck appropriate to the active TV text field kind.
 */
export function resolveRemoteInputAttrs(
  kind: TvInputKind,
  passwordVisible: boolean = false
): RemoteInputAttributes {
  switch (kind) {
    case 'password':
      return {
        type: passwordVisible ? 'text' : 'password',
        inputMode: 'text',
        autocomplete: 'current-password',
        autocorrect: 'off',
        autocapitalize: 'none',
        spellcheck: false,
        enterKeyHint: 'done',
        name: 'password',
      };
    case 'email':
      return {
        type: 'email',
        inputMode: 'email',
        autocomplete: 'email',
        autocorrect: 'off',
        autocapitalize: 'none',
        spellcheck: false,
        enterKeyHint: 'done',
        name: 'email',
      };
    case 'username':
      return {
        type: 'text',
        inputMode: 'email',
        autocomplete: 'username',
        autocorrect: 'off',
        autocapitalize: 'none',
        spellcheck: false,
        enterKeyHint: 'done',
        name: 'username',
      };
    case 'search':
      return {
        type: 'search',
        inputMode: 'search',
        autocomplete: 'on',
        autocorrect: 'on',
        autocapitalize: 'sentences',
        spellcheck: true,
        enterKeyHint: 'search',
        name: 'q',
      };
    case 'text':
    default:
      return {
        type: 'text',
        inputMode: 'text',
        autocomplete: 'on',
        autocorrect: 'on',
        autocapitalize: 'sentences',
        spellcheck: true,
        enterKeyHint: 'done',
        name: 'tv_input',
      };
  }
}

/**
 * Resolves whether the keyboard sheet's primary submit button displays ONLY the search icon
 * (when inserting text into a search box) or ONLY the `"Done"` label without a search icon
 * (for passwords, emails, renaming, and all other non-search forms).
 */
export function resolvePrimarySubmitButtonState(kind: TvInputKind): PrimarySubmitButtonState {
  if (kind === 'search') {
    return {
      showSearchIcon: true,
      label: '',
      ariaLabel: 'Search',
    };
  }
  return {
    showSearchIcon: false,
    label: 'Done',
    ariaLabel: 'Done',
  };
}

/**
 * Determines whether quick email-domain chips (`@gmail.com`, `@outlook.com`, etc.) should be shown.
 */
export function shouldShowEmailDomainChips(
  kind: TvInputKind,
  focusedInput: TvFocusedInput | null | undefined,
  currentValue: string
): boolean {
  if (kind === 'password' || kind === 'search') {
    return false;
  }
  if (kind === 'email' || kind === 'username') {
    return true;
  }
  const val = (currentValue || '').trim();
  if (val.includes('@') && !/\s/.test(val)) {
    return true;
  }
  const hint = (focusedInput?.hint || '').toLowerCase();
  return hint.includes('email') || hint.includes('mail') || hint.includes('account') || hint.includes('login');
}

/**
 * Appends or replaces the email domain suffix on `currentValue` (e.g. `"alex"` -> `"alex@gmail.com"`,
 * `"alex@gm"` -> `"alex@gmail.com"`, `"alex@yahoo.com"` -> `"alex@outlook.com"`).
 */
export function applyEmailDomainSuggestion(currentValue: string, domain: string): string {
  const cleanDomain = (domain || '').trim();
  if (!cleanDomain) return currentValue || '';
  const normalizedDomain = cleanDomain.startsWith('@') ? cleanDomain : `@${cleanDomain}`;
  const raw = (currentValue || '').replace(/\s+$/, '');
  if (!raw) {
    return normalizedDomain;
  }
  const atIdx = raw.lastIndexOf('@');
  if (atIdx >= 0) {
    return `${raw.slice(0, atIdx)}${normalizedDomain}`;
  }
  return `${raw}${normalizedDomain}`;
}

/**
 * Validates and normalizes an Ethernet/Wi-Fi MAC address (`aa:bb:cc:dd:ee:ff`) for Wake-on-LAN.
 */
export function normalizeMacAddress(raw?: string | null): string {
  if (!raw) return '';
  const hex = raw.trim().replace(/[:.\-\s]/g, '').toLowerCase();
  if (!/^[0-9a-f]{12}$/.test(hex)) return '';
  if (hex === '000000000000' || hex === 'ffffffffffff' || hex === '020000000000') {
    return '';
  }
  return hex.match(/.{2}/g)?.join(':') ?? '';
}

/**
 * Merges Household TV lists from cached storage, LAN discovery, and Supabase cloud directory
 * without losing saved MAC addresses, room labels, or creating duplicate entries.
 */
export function mergeHouseholdTvLists(
  existing: HouseholdTvDevice[],
  incoming: HouseholdTvDevice[]
): HouseholdTvDevice[] {
  const result: HouseholdTvDevice[] = [];

  const isPlaceholderId = (id: string): boolean => !id || id.startsWith('lan:');
  const isGenericName = (name: string): boolean => {
    const clean = (name || '').trim().toLowerCase();
    return !clean || clean === 'soartv' || clean === 'tv';
  };

  const findMatchIndex = (item: HouseholdTvDevice): number => {
    const itemId = (item.deviceId || '').trim();
    const itemIp = (item.lanIp || '').trim();
    const itemPort = item.remotePort || 8484;
    const itemMdns = (item.mdnsHost || '').trim().toLowerCase();
    return result.findIndex((cur) => {
      const curId = (cur.deviceId || '').trim();
      if (!isPlaceholderId(itemId) && !isPlaceholderId(curId) && curId === itemId) {
        return true;
      }
      if (itemIp && cur.lanIp && cur.lanIp.trim() === itemIp && (cur.remotePort || 8484) === itemPort) {
        return true;
      }
      if (itemMdns && cur.mdnsHost && cur.mdnsHost.trim().toLowerCase() === itemMdns) {
        return true;
      }
      if (itemId && curId && curId === itemId) {
        return true;
      }
      return false;
    });
  };

  const upsert = (item: HouseholdTvDevice, preferIncoming: boolean): void => {
    if (!item) return;
    const cleanMac = normalizeMacAddress(item.macAddress);
    const normalized: HouseholdTvDevice = {
      ...item,
      deviceId: (item.deviceId || '').trim() || (item.lanIp ? `lan:${item.lanIp.trim()}` : ''),
      deviceName: (item.deviceName || '').trim() || 'SoarTV',
      roomName: (item.roomName || '').trim(),
      platform: (item.platform || 'android-tv').trim(),
      brand: (item.brand || '').trim(),
      model: (item.model || '').trim(),
      lanIp: (item.lanIp || '').trim(),
      remotePort: item.remotePort > 0 && item.remotePort <= 65535 ? item.remotePort : 8484,
      mdnsHost: (item.mdnsHost || '').trim(),
      realtimeChannel: (item.realtimeChannel || '').trim(),
      lastSeenAt: (item.lastSeenAt || '').trim(),
      macAddress: cleanMac || undefined,
    };
    if (!normalized.deviceId && !normalized.lanIp && !normalized.realtimeChannel) return;

    const idx = findMatchIndex(normalized);
    if (idx < 0) {
      result.push(normalized);
      return;
    }
    const prev = result[idx];
    const pickId = !isPlaceholderId(normalized.deviceId)
      ? normalized.deviceId
      : prev.deviceId;
    const pickName = preferIncoming
      ? !isGenericName(normalized.deviceName)
        ? normalized.deviceName
        : prev.deviceName
      : !isGenericName(prev.deviceName)
        ? prev.deviceName
        : normalized.deviceName;
    result[idx] = {
      deviceId: pickId,
      deviceName: pickName || 'SoarTV',
      roomName: preferIncoming ? normalized.roomName || prev.roomName : prev.roomName || normalized.roomName,
      platform: preferIncoming ? normalized.platform || prev.platform : prev.platform || normalized.platform,
      brand: preferIncoming ? normalized.brand || prev.brand : prev.brand || normalized.brand,
      model: preferIncoming ? normalized.model || prev.model : prev.model || normalized.model,
      lanIp: preferIncoming ? normalized.lanIp || prev.lanIp : prev.lanIp || normalized.lanIp,
      remotePort: normalized.remotePort || prev.remotePort || 8484,
      mdnsHost: preferIncoming ? normalized.mdnsHost || prev.mdnsHost : prev.mdnsHost || normalized.mdnsHost,
      realtimeChannel: preferIncoming
        ? normalized.realtimeChannel || prev.realtimeChannel
        : prev.realtimeChannel || normalized.realtimeChannel,
      lastSeenAt: preferIncoming ? normalized.lastSeenAt || prev.lastSeenAt : prev.lastSeenAt || normalized.lastSeenAt,
      macAddress: normalized.macAddress || prev.macAddress || undefined,
    };
  };

  for (const item of existing || []) upsert(item, false);
  for (const item of incoming || []) upsert(item, true);
  return sortHouseholdTvsStable(result);
}

/**
 * Deterministically sorts saved/discovered household TVs by display name (tie-broken by deviceId/IP)
 * so background Wi-Fi or cloud refreshes never jump or shuffle rows under the user's finger.
 */
export function sortHouseholdTvsStable(list: HouseholdTvDevice[]): HouseholdTvDevice[] {
  return [...(list || [])].sort((a, b) => {
    const nameA = (a.deviceName || a.roomName || a.lanIp || a.deviceId || '').trim().toLowerCase();
    const nameB = (b.deviceName || b.roomName || b.lanIp || b.deviceId || '').trim().toLowerCase();
    if (nameA !== nameB) return nameA.localeCompare(nameB);
    const idA = (a.deviceId || a.lanIp || '').trim().toLowerCase();
    const idB = (b.deviceId || b.lanIp || '').trim().toLowerCase();
    return idA.localeCompare(idB);
  });
}

/**
 * Cycles forward (`'next'`, slide up) or backward (`'prev'`, slide down) through the stable
 * household TV list for quick swipe switching on the top-left TV pill.
 */
export function resolveNextTvInCycle(
  list: HouseholdTvDevice[],
  activeDeviceId: string,
  activeBaseUrl: string,
  direction: 'next' | 'prev'
): HouseholdTvDevice | null {
  const stable = sortHouseholdTvsStable(list || []);
  if (stable.length < 2) return null;
  const cleanId = (activeDeviceId || '').trim();
  const cleanUrl = (activeBaseUrl || '').trim().replace(/\/+$/, '');
  let curIdx = stable.findIndex(
    (tv) =>
      (Boolean(cleanId) && tv.deviceId === cleanId) ||
      (Boolean(cleanUrl) && Boolean(tv.lanIp) && TvRemoteService.buildTvBaseUrl(tv) === cleanUrl)
  );
  if (curIdx < 0) curIdx = 0;
  const delta = direction === 'prev' ? -1 : 1;
  const nextIdx = (curIdx + delta + stable.length) % stable.length;
  return stable[nextIdx] || null;
}

export interface RemoteApkVersionInfo {
  versionCode: number;
  versionName: string;
  buildHash: string;
}

export interface RemoteApkUpdateCheckResult {
  updateAvailable: boolean;
  installedLabel: string;
  availableLabel: string;
  reason: 'newer_code' | 'newer_build' | 'up_to_date' | 'unknown';
}

/**
 * Compares the currently installed Android Companion Remote APK against the TV's bundled
 * `remote_version.json` metadata (`versionCode` and `buildHash`), detecting both release bumps
 * and incremental same-versionCode rebuilds.
 */
export function compareRemoteApkVersions(
  installed: Partial<RemoteApkVersionInfo> | null | undefined,
  available: Partial<RemoteApkVersionInfo> | null | undefined
): RemoteApkUpdateCheckResult {
  const instCode = typeof installed?.versionCode === 'number' && Number.isFinite(installed.versionCode) ? installed.versionCode : 0;
  const availCode = typeof available?.versionCode === 'number' && Number.isFinite(available.versionCode) ? available.versionCode : 0;
  const instName = (installed?.versionName || '').trim();
  const availName = (available?.versionName || '').trim();
  const instHash = (installed?.buildHash || '').trim().toLowerCase();
  const availHash = (available?.buildHash || '').trim().toLowerCase();

  const installedLabel = instName ? `v${instName}` : instCode > 0 ? `v${instCode}` : '';
  const availableLabel = availName ? `v${availName}` : availCode > 0 ? `v${availCode}` : '';

  if (availCode <= 0 && !availHash) {
    return { updateAvailable: false, installedLabel, availableLabel, reason: 'unknown' };
  }
  if (instCode > 0 && availCode > instCode) {
    return { updateAvailable: true, installedLabel, availableLabel, reason: 'newer_code' };
  }
  if (availCode >= instCode && Boolean(availHash) && availHash !== instHash) {
    return { updateAvailable: true, installedLabel, availableLabel, reason: 'newer_build' };
  }
  return { updateAvailable: false, installedLabel, availableLabel, reason: 'up_to_date' };
}

/**
 * Sanitizes a user-supplied TV display name (collapsing whitespace, stripping control chars, max 48 chars).
 */
export function sanitizeTvDisplayName(raw?: string | null): string {
  return (raw || '')
    .replace(/[\r\n\t]+/g, ' ')
    .replace(/[\x00-\x1F\x7F]/g, '')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 48);
}

/**
 * Immutably renames a TV in a household TV list by `deviceId`.
 */
export function renameHouseholdTvInList(
  list: HouseholdTvDevice[],
  deviceId: string,
  newName: string
): HouseholdTvDevice[] {
  const cleanId = (deviceId || '').trim();
  const cleanName = sanitizeTvDisplayName(newName);
  if (!cleanId || !cleanName) return list;
  return (list || []).map((tv) => (tv.deviceId === cleanId ? { ...tv, deviceName: cleanName } : tv));
}

/**
 * Immutably removes a TV from a household TV list by `deviceId`.
 */
export function removeHouseholdTvFromList(
  list: HouseholdTvDevice[],
  deviceId: string
): HouseholdTvDevice[] {
  const cleanId = (deviceId || '').trim();
  if (!cleanId) return list;
  return (list || []).filter((tv) => tv.deviceId !== cleanId);
}

/**
 * Filters out TVs explicitly removed on this phone (matching `deviceId` or `lan:<ip>`) so passive
 * background directory refreshes do not silently re-add removed TVs.
 */
export function filterRemovedHouseholdTvs(
  list: HouseholdTvDevice[],
  removedKeys: string[]
): HouseholdTvDevice[] {
  if (!removedKeys || removedKeys.length === 0) return list || [];
  const blocked = new Set(removedKeys.map((k) => (k || '').trim()).filter(Boolean));
  if (blocked.size === 0) return list || [];
  return (list || []).filter((tv) => {
    const id = (tv.deviceId || '').trim();
    const lanKey = tv.lanIp ? `lan:${tv.lanIp.trim()}` : '';
    return !blocked.has(id) && (!lanKey || !blocked.has(lanKey));
  });
}

/**
 * Applies phone-local custom TV nicknames over discovered TVs so user renames persist across LAN/cloud
 * refreshes even on older TV APK builds or temporarily offline TVs.
 */
export function applyCustomTvNames(
  list: HouseholdTvDevice[],
  customNames: Record<string, string>
): HouseholdTvDevice[] {
  if (!customNames || Object.keys(customNames).length === 0) return list || [];
  return (list || []).map((tv) => {
    const byId = tv.deviceId ? sanitizeTvDisplayName(customNames[tv.deviceId]) : '';
    const byIp = tv.lanIp ? sanitizeTvDisplayName(customNames[`lan:${tv.lanIp}`]) : '';
    const chosen = byId || byIp;
    return chosen ? { ...tv, deviceName: chosen } : tv;
  });
}

export interface TvInputSyncDecision {
  shouldSync: boolean;
  nextValue: string;
  nextSig: string;
}

export interface FocusedInputCue {
  visible: boolean;
  appLabel: string;
  previewText: string;
  canCopy: boolean;
}

export interface LiveMirrorDecision {
  shouldMirror: boolean;
  mode: 'focused_input' | 'search' | 'none';
  value: string;
}

/**
 * Decides whether a phone keystroke or clipboard paste should mirror immediately to the TV
 * without requiring the user to press a separate Paste or Confirm button.
 */
export function resolveLiveMirrorDecision(
  currentValue: string,
  lastMirroredValue: string,
  hasFocusedInput: boolean,
  onSearchScreen: boolean
): LiveMirrorDecision {
  const safeVal = typeof currentValue === 'string' ? currentValue : '';
  if (!hasFocusedInput && !onSearchScreen) {
    return { shouldMirror: false, mode: 'none', value: safeVal };
  }
  if (safeVal === lastMirroredValue) {
    return { shouldMirror: false, mode: hasFocusedInput ? 'focused_input' : 'search', value: safeVal };
  }
  return {
    shouldMirror: true,
    mode: hasFocusedInput ? 'focused_input' : 'search',
    value: safeVal,
  };
}

/**
 * Computes the keyboard lift offset in CSS pixels from `window.visualViewport` metrics so bottom
 * sheets always rise cleanly above mobile software keyboards on iOS Safari and Android Chrome while
 * staying 0 when the native APK container has already resized the WebView.
 */
export function computeKeyboardOffsetPx(
  layoutInnerHeight: number,
  visualViewportHeight: number,
  visualViewportOffsetTop: number = 0
): number {
  if (!Number.isFinite(layoutInnerHeight) || !Number.isFinite(visualViewportHeight)) {
    return 0;
  }
  const top = Number.isFinite(visualViewportOffsetTop) ? visualViewportOffsetTop : 0;
  const raw = Math.round(layoutInnerHeight - visualViewportHeight - top);
  return raw > 48 ? raw : 0;
}

/**
 * Builds a deterministic signature for a live TV focused input snapshot so the Companion Remote
 * only pushes TV-originated updates into the phone keyboard when the TV text actually changes.
 */
export function buildTvInputSyncSignature(input?: TvFocusedInput | null): string {
  if (!input || !input.active) return '';
  const pkg = (input.packageName || '').trim();
  const rev = typeof input.revision === 'number' ? input.revision : 0;
  const pwd = input.isPassword ? '1' : '0';
  const txt = input.isPassword ? '' : input.text || '';
  return `${pkg}|${rev}|${pwd}|${txt}`;
}

/**
 * Decides whether an incoming `/api/status` `focusedInput` snapshot should populate the phone's
 * keyboard box, strictly avoiding clobbering unsent edits while the user is actively typing.
 */
export function resolveTvInputSyncDecision(
  prevSyncSig: string,
  incoming: TvFocusedInput | null | undefined,
  isUserEditingDirty: boolean
): TvInputSyncDecision {
  if (!incoming || !incoming.active) {
    return { shouldSync: false, nextValue: '', nextSig: '' };
  }
  const nextSig = buildTvInputSyncSignature(incoming);
  if (nextSig === prevSyncSig) {
    return { shouldSync: false, nextValue: '', nextSig };
  }
  if (isUserEditingDirty) {
    return { shouldSync: false, nextValue: '', nextSig: prevSyncSig };
  }
  return {
    shouldSync: true,
    nextValue: incoming.isPassword ? '' : incoming.text || '',
    nextSig,
  };
}

/**
 * Formats the whisper-quiet floating Liquid Glass input cue shown on the Remote tab only while
 * a TV text field is actually focused (e.g. `Netflix · "mean gilrs"`).
 */
export function formatFocusedInputCue(input?: TvFocusedInput | null): FocusedInputCue {
  if (!input || !input.active) {
    return { visible: false, appLabel: '', previewText: '', canCopy: false };
  }
  const appLabel = (input.appLabel || '').trim() || 'TV';
  if (input.isPassword) {
    return { visible: true, appLabel, previewText: 'Password field', canCopy: false };
  }
  const rawText = input.text || '';
  if (rawText.trim().length > 0) {
    return { visible: true, appLabel, previewText: rawText, canCopy: true };
  }
  const hint = (input.hint || '').trim();
  return {
    visible: true,
    appLabel,
    previewText: hint || 'Type on TV...',
    canCopy: false,
  };
}

export interface TvModalAction {
  id: string;
  label: string;
  style?: 'primary' | 'blue' | 'secondary' | 'danger' | string;
}

export interface TvActiveModal {
  active: boolean;
  id?: string;
  kind?: 'qr_link' | 'actions' | string;
  title?: string;
  subtitle?: string;
  url?: string;
  code?: string;
  primaryUrlLabel?: string;
  actions?: TvModalAction[];
}

/**
 * Decides whether a TV user-action modal should be mirrored as a slide-up sheet on the phone remote,
 * preventing re-popups after the user locally dismissed the same modal instance or while pairing is open.
 */
export function resolveMirroredModalVisibility(
  modal: TvActiveModal | null | undefined,
  dismissedModalId: string,
  pairingOverlayVisible: boolean
): { visible: boolean; modalId: string } {
  if (!modal || !modal.active || pairingOverlayVisible) {
    return { visible: false, modalId: '' };
  }
  const modalId = (modal.id || modal.title || '').trim();
  if (!modalId || modalId === dismissedModalId) {
    return { visible: false, modalId };
  }
  return { visible: true, modalId };
}

export interface TvForegroundContext {
  foregroundPackage: string;
  foregroundClass: string;
  appLabel: string;
  category: 'launcher' | 'video' | 'music' | 'settings' | 'other' | string;
  isDrmApp: boolean;
  isStremio: boolean;
  hostAttached: boolean;
  sideShelfOpen: boolean;
  gamingShelfOpen?: boolean;
  subTab: number;
  settingsSearchActive: boolean;
  settingsSearchTitle: string;
  homeCatalogRevision?: string;
  screensaverActive: boolean;
}

export interface TvStremioStreamOption {
  index: number;
  badge: string;
  details: string;
  signature: string;
  focused?: boolean;
  selected?: boolean;
}

export interface TvStremioAddonChip {
  label: string;
  selected?: boolean;
}

export interface TvStremioUiState {
  mode: 'idle' | 'streams' | 'player' | 'subtitles' | 'browse' | string;
  title?: string;
  episodeLabel?: string;
  canScrollLeft?: boolean;
  canScrollRight?: boolean;
  playerTitle?: string;
  playerPositionMs?: number;
  playerDurationMs?: number;
  updatedAtMs?: number;
  addons?: TvStremioAddonChip[];
  streams?: TvStremioStreamOption[];
}

export interface TvPlaybackState {
  active: boolean;
  state: 'playing' | 'paused' | 'buffering' | 'stopped' | string;
  packageName: string;
  appLabel: string;
  title: string;
  subtitle: string;
  positionMs: number;
  durationMs: number;
  playbackSpeed?: number;
  canSeek: boolean;
  canRewind: boolean;
  canFastForward: boolean;
  canSkipNext: boolean;
  canSkipPrev: boolean;
  isMusic: boolean;
  isStremio: boolean;
  isDrm: boolean;
}

export interface TvAudioState {
  volume: number;
  maxVolume: number;
  volumePercent: number;
  muted: boolean;
}

export interface TvSleepTimerState {
  minutesLeft: number;
  sleepAtLabel: string;
}

export interface TvActiveGameStreamState {
  active: boolean;
  gameId: string;
  title: string;
  host: string;
}

export interface TvMirrorActiveState {
  active: boolean;
  mode: string;
  deviceName?: string;
  platform?: string;
  mediaTitle?: string;
}

export interface TvLiveState {
  ok?: boolean;
  activeScreen?: number;
  screenOn?: boolean;
  activeModal?: TvActiveModal;
  focusedInput?: TvFocusedInput;
  tvContext?: TvForegroundContext;
  playback?: TvPlaybackState;
  audio?: TvAudioState;
  sleepTimer?: TvSleepTimerState;
  activeGameStream?: TvActiveGameStreamState;
  mirrorActive?: TvMirrorActiveState;
  stremioUi?: TvStremioUiState;
}

export interface DynamicSearchSuggestion {
  type: 'app' | 'media' | 'setting' | 'game' | 'smarthome_device' | 'smarthome_routine' | 'youtube' | string;
  id: string;
  title: string;
  subtitle: string;
  pkg?: string;
  poster?: string;
  imageUrl?: string;
  imdbId?: string;
  tmdbId?: number;
  kind?: string;
  stremioLink?: string;
  encodedPath?: string;
  rowType?: string;
  checked?: boolean;
  isOn?: boolean;
  query?: string;
}

export interface DynamicSearchResponse {
  ok: boolean;
  query: string;
  apps: DynamicSearchSuggestion[];
  media: DynamicSearchSuggestion[];
  settings: DynamicSearchSuggestion[];
  games: DynamicSearchSuggestion[];
  smarthome: DynamicSearchSuggestion[];
  youtube: DynamicSearchSuggestion[];
  geminiAvailable?: boolean;
}

export interface DynamicHomeContinueItem {
  index: number;
  rowType: 'continue';
  id: string;
  title: string;
  subtitle: string;
  episodeLine: string;
  pkg: string;
  app: string;
  poster: string;
  progress: number;
  season: number;
  episode: number;
  uri: string;
  kind: 'tv' | 'movie' | string;
}

export interface DynamicHomePickItem {
  index: number;
  rowType: string;
  key: string;
  tmdbId: number;
  imdbId: string;
  kind: 'tv' | 'movie' | string;
  title: string;
  poster: string;
  watched: boolean;
  onWatchlist: boolean;
  rating: string;
  year: string;
  stremioLink: string;
}

export interface DynamicHomeGenreMeta {
  key: string;
  label: string;
}

export interface DynamicHomeCatalogResponse {
  ok: boolean;
  subTab: 'tv' | 'movie';
  continueWatching: DynamicHomeContinueItem[];
  watchList: DynamicHomePickItem[];
  recommended: DynamicHomePickItem[];
  trending: DynamicHomePickItem[];
  genres: DynamicHomeGenreMeta[];
}

export interface DynamicHomeGenreResponse {
  ok: boolean;
  subTab: 'tv' | 'movie';
  genre: string;
  items: DynamicHomePickItem[];
}

export interface DynamicSettingSearchItem {
  id: string;
  title: string;
  subtitle: string;
  value: string;
  breadcrumb: string;
  sectionId?: string;
  sectionTitle?: string;
  encodedPath: string;
  rowType: 'toggle' | 'nav' | string;
  isExternal?: boolean;
  hasChildren?: boolean;
  checked: boolean;
  icon: string;
}

export interface DynamicSettingSection {
  id: string;
  title: string;
  items: DynamicSettingSearchItem[];
}

export interface DynamicSettingsSearchResponse {
  ok: boolean;
  query: string;
  sections?: DynamicSettingSection[];
  results: DynamicSettingSearchItem[];
}

export interface DynamicSubtitleTrack {
  index: number;
  label: string;
  selected: boolean;
}

export interface DynamicSubtitleSnapshot {
  panelOpen: boolean;
  delayLabel: string;
  lastMethod: string;
  message: string;
  updatedAtMs: number;
  languages?: DynamicSubtitleTrack[];
  tracks: DynamicSubtitleTrack[];
}

export interface DynamicInstalledAppItem {
  pkg: string;
  label: string;
  favorite: boolean;
  hidden: boolean;
  canUninstall: boolean;
}

export interface DynamicControllerScanDevice {
  address: string;
  name: string;
  rssi: number;
  bonded: boolean;
  gamepadHint: boolean;
}

export interface DynamicControllerColorOption {
  name: string;
  hex: string;
}

export interface DynamicControllerScanResponse {
  ok: boolean;
  scanning: boolean;
  statusMessage: string;
  bonding: boolean;
  lastPaired: string;
  lastError: string;
  pairRequested?: boolean;
  discovered: DynamicControllerScanDevice[];
  palette: DynamicControllerColorOption[];
}

export interface DynamicScreenshotResult {
  ok: boolean;
  blob?: Blob;
  dataUrl?: string;
  drmWarning: boolean;
  method: string;
  error?: string;
}

export interface PairingSheetCopy {
  badge: string;
  title: string;
  subtitle: string;
  waitingStatus: string;
  expandManualByDefault: boolean;
}

/**
 * Resolves the friendliest human-readable nickname for this phone, prioritizing the OS/Bluetooth
 * device name from the native Android bridge (e.g. "Alex's S25 Ultra") before User-Agent fallbacks.
 */
export function pickBestDeviceNickname(
  nativeDeviceName: string | null | undefined,
  userAgent: string,
  isNativeApk: boolean
): string {
  const nativeClean = (nativeDeviceName || '').trim();
  const lowerNative = nativeClean.toLowerCase();
  if (
    nativeClean.length >= 2 &&
    lowerNative !== 'android' &&
    lowerNative !== 'android phone' &&
    lowerNative !== 'localhost' &&
    lowerNative !== 'unknown' &&
    lowerNative !== 'generic' &&
    lowerNative !== 'phone'
  ) {
    return nativeClean.slice(0, 42);
  }
  const ua = userAgent || '';
  if (/iPhone/i.test(ua)) return 'iPhone Remote';
  if (/iPad/i.test(ua)) return 'iPad Remote';
  const androidMatch = ua.match(/Android\s+[0-9.]+;\s*([^;)]+)/i);
  if (androidMatch && androidMatch[1]) {
    const model = androidMatch[1].replace(/\bBuild\/.*$/i, '').trim();
    if (model && model.toLowerCase() !== 'k') return model.slice(0, 36);
  }
  return isNativeApk ? 'Android Companion App' : 'Mobile Companion';
}

/**
 * Computes the foreground-only `/api/live` polling interval (ms) for near-instant TV modal & text-field
 * mirroring while keeping zero background network/battery drain when the phone screen is hidden.
 */
export function resolveLivePollIntervalMs(
  isPaired: boolean,
  isHidden: boolean,
  hasActivePromptOrInput: boolean
): number {
  if (!isPaired || isHidden) return 0;
  return hasActivePromptOrInput ? 500 : 650;
}

export type OfflineReconnectAction = 'poll_status' | 'retry_bootstrap' | 'idle';

/**
 * Decides what the foreground health loop should do on each tick so a phone that opened while the TV
 * was asleep (holding a saved pairing token) automatically reconnects the moment the TV wakes up
 * without requiring the user to force-close and reopen the app.
 */
export function resolveOfflineReconnectAction(opts: {
  isPaired: boolean;
  hasSavedToken: boolean;
  hasBaseUrl: boolean;
  isHidden: boolean;
}): OfflineReconnectAction {
  if (opts.isHidden) return 'idle';
  if (opts.isPaired) return 'poll_status';
  if (opts.hasSavedToken && opts.hasBaseUrl) return 'retry_bootstrap';
  return 'idle';
}

/**
 * Returns true only when an unreachable TV should surface the pairing overlay. Already-paired phones
 * with a saved token should stay on the remote UI (so the user can tap Power / Wake-on-LAN) instead
 * of flashing a pairing prompt while the TV is simply asleep.
 */
export function shouldShowPairingOnOffline(hasSavedToken: boolean, silentOffline: boolean): boolean {
  if (silentOffline || hasSavedToken) return false;
  return true;
}

/**
 * Produces clear, distraction-free pairing guidance copy tailored to First-Time Owner (Admin) setup,
 * expired Guest access, or standard subsequent phone pairing.
 */
export function formatPairingSheetCopy(
  bootstrapAdmin: boolean,
  guestExpired: boolean,
  tvName?: string
): PairingSheetCopy {
  const cleanTv = (tvName || '').trim() || 'SoarTV';
  if (guestExpired) {
    return {
      badge: 'Guest Access Expired',
      title: 'Guest Access Expired (30 Days)',
      subtitle: 'Scan the QR code on TV, enter the 6-digit code, or ask the TV owner to approve again.',
      waitingStatus: 'Prompt shown on TV — ask the TV owner to approve or scan QR above',
      expandManualByDefault: true,
    };
  }
  if (bootstrapAdmin) {
    return {
      badge: 'First-Time Owner Setup · Admin Access',
      title: 'Set Up Owner Remote',
      subtitle: `Your first phone automatically becomes Owner (Admin) of ${cleanTv}. Scan the QR on TV or press OK on Make Admin.`,
      waitingStatus: 'Ready on TV — press OK on "Make Admin" on TV, or scan QR above',
      expandManualByDefault: false,
    };
  }
  return {
    badge: '',
    title: `Connect to ${cleanTv}`,
    subtitle: 'Scan the QR code on your TV screen or ask the TV owner to approve.',
    waitingStatus: 'QR shown on TV — scan above or approve on TV',
    expandManualByDefault: false,
  };
}

export type InstallPlatform = 'ios_browser' | 'android_browser' | 'desktop_browser' | 'installed_app';

/**
 * Captures the full incoming QR pairing URL before `history.replaceState` strips `?pair=...` from
 * the browser address bar so iPhone Safari & Android Chrome never lose the invite secret on boot.
 */
export function extractInitialQrPairUrl(href: string): string {
  if (!href) return '';
  const secret = TvRemoteService.extractPairSecretFromUrl(href);
  return secret ? href : '';
}

/**
 * Classifies the current phone/browser environment so the Companion Remote always offers the right
 * app installation experience (Android native APK vs iPhone Safari "Add to Home Screen").
 */
export function detectInstallPlatform(
  userAgent: string,
  isNativeApk: boolean,
  isStandalonePwa: boolean
): InstallPlatform {
  if (isNativeApk || isStandalonePwa) return 'installed_app';
  const ua = userAgent || '';
  if (/iPhone|iPad|iPod/i.test(ua)) return 'ios_browser';
  if (/Android/i.test(ua)) return 'android_browser';
  return 'desktop_browser';
}

/**
 * Returns true when running inside an iOS / iPadOS Home Screen standalone web app so the UI adds
 * extra top safe-area clearance below iOS's translucent status-bar progressive blur zone.
 */
export function isIosStandaloneWebApp(userAgent: string, isStandalonePwa: boolean): boolean {
  if (!isStandalonePwa) return false;
  return /iPhone|iPad|iPod/i.test(userAgent || '');
}

/**
 * Formats a clear, copy/share-ready invitation message containing the role, formatted 6-digit code,
 * direct LAN pairing link, and both Android (APK) + iPhone (Safari Home Screen) install guidance.
 */
export function buildInviteShareText(
  role: RemoteRole,
  code: string,
  pairUrl: string,
  tvName?: string
): string {
  const cleanTv = (tvName || '').trim() || 'SoarTV';
  const roleLabel = role === 'ADMIN' ? 'Admin' : role === 'HOUSEHOLD' ? 'Household' : 'Guest (30d)';
  const digits = (code || '').replace(/\D/g, '');
  const formattedCode = digits.length === 6 ? `${digits.slice(0, 3)} ${digits.slice(3)}` : code;
  return [
    `Join ${cleanTv} as ${roleLabel} Remote`,
    `Open on the same Wi-Fi: ${pairUrl}`,
    `6-digit code: ${formattedCode}`,
    'Android: pairs automatically and prompts to install the SoarTV Remote APK.',
    'iPhone: open in Safari (allow Local Network for Safari if prompted), then tap Share -> Add to Home Screen.',
  ].join('\n');
}

export interface TvStatus {
  tvModel: string;
  tvName?: string;
  tvRoom?: string;
  tvDeviceId?: string;
  tvMac?: string;
  tvBrand: string;
  remoteUrl: string;
  screenOn?: boolean;
  geminiConfigured?: boolean;
  activeModal?: TvActiveModal;
  authRole?: RemoteRole;
  guestExpiresAtMs?: number;
  deviceId?: string;
  activeScreen?: number;
  subTab?: number;
  sideShelfOpen?: boolean;
  darkMode?: boolean;
  searchQuery?: string;
  focusedInput?: TvFocusedInput;
  traktConnected?: boolean;
  traktUser?: string;
  controllerSummary?: string;
  enabledTabs?: {
    gaming?: boolean;
    mirror?: boolean;
    smarthome?: boolean;
  };
  shelfApps?: ShelfAppItem[];
  activeUser: UserProfile;
  users: UserProfile[];
  smartHome: SmartHomeDevice[];
  mirrorStatus?: PhoneMirrorStatusResponse;
}

export interface AuthConfigResponse {
  paired: boolean;
  role: RemoteRole | '';
  guestExpired: boolean;
  expiresAtMs: number;
  googleAuthEnabled: boolean;
  supabaseUrl: string;
  tvName: string;
  bootstrapAdmin: boolean;
  handoffToken?: string;
  handoffRole?: RemoteRole | '';
  tvDeviceId?: string;
  mdnsHost?: string;
  tvRoom?: string;
  tvBrand?: string;
  tvPlatform?: string;
  tvMac?: string;
  screenOn?: boolean;
  supabaseAnonKey?: string;
  householdKey?: string;
}

export interface HouseholdTvDevice {
  deviceId: string;
  deviceName: string;
  roomName: string;
  platform: 'android-tv' | 'lg-webos' | 'samsung-tizen' | string;
  brand: string;
  model: string;
  lanIp: string;
  remotePort: number;
  mdnsHost: string;
  realtimeChannel: string;
  lastSeenAt: string;
  macAddress?: string;
}

export interface HouseholdDirectoryCreds {
  supabaseUrl: string;
  supabaseAnonKey: string;
  householdKey: string;
}

export interface ResolvedTvConnection {
  mode: 'lan' | 'realtime';
  baseUrl: string;
  tv: HouseholdTvDevice | null;
  source: 'cached' | 'supabase_lan' | 'mdns' | 'udp_lan' | 'realtime';
}

export interface RealtimeWebSocketLike {
  readyState: number;
  onopen: (() => void) | null;
  onmessage: ((ev: { data: string }) => void) | null;
  onerror: (() => void) | null;
  onclose: (() => void) | null;
  send(data: string): void;
  close(): void;
}

export type WebSocketFactory = (url: string) => RealtimeWebSocketLike;

/**
 * Bidirectional Supabase Realtime Phoenix v1 WebSocket bridge for controlling LG webOS and Samsung Tizen TVs
 * directly from the Companion Phone Remote (matching `SoarTV-launcher/web/services.js` `SupabaseService`).
 */
export class RealtimeTvRemoteBridge {
  private readonly creds: HouseholdDirectoryCreds;
  private readonly channelCode: string;
  private readonly wsFactory: WebSocketFactory;
  private socket: RealtimeWebSocketLike | null = null;
  private heartbeatTimer: ReturnType<typeof setInterval> | null = null;
  private refCounter = 1;
  private joined = false;
  private onStatusChange: ((connected: boolean) => void) | null;

  constructor(
    creds: HouseholdDirectoryCreds,
    channelCode: string,
    options?: {
      wsFactory?: WebSocketFactory;
      onStatusChange?: (connected: boolean) => void;
    }
  ) {
    this.creds = creds;
    this.channelCode = channelCode.trim();
    this.onStatusChange = options?.onStatusChange ?? null;
    this.wsFactory =
      options?.wsFactory ?? ((url: string) => new WebSocket(url) as unknown as RealtimeWebSocketLike);
  }

  public static buildRealtimeWsUrl(supabaseUrl: string, anonKey: string): string {
    const clean = TvRemoteService.normalizeBaseUrl(supabaseUrl);
    if (!clean || !anonKey.trim()) return '';
    const wsBase = clean.replace(/^https:\/\//i, 'wss://').replace(/^http:\/\//i, 'ws://');
    return `${wsBase}/realtime/v1/websocket?apikey=${encodeURIComponent(anonKey.trim())}&vsn=1.0.0`;
  }

  public getTopic(): string {
    return `realtime:soartv-remote:${this.channelCode}`;
  }

  public isConnected(): boolean {
    return this.joined && this.socket !== null && this.socket.readyState === 1;
  }

  public connect(): void {
    this.disconnect();
    const url = RealtimeTvRemoteBridge.buildRealtimeWsUrl(
      this.creds.supabaseUrl,
      this.creds.supabaseAnonKey
    );
    if (!url || !this.channelCode) return;
    try {
      const ws = this.wsFactory(url);
      this.socket = ws;
      ws.onopen = () => {
        ws.send(
          JSON.stringify({
            topic: this.getTopic(),
            event: 'phx_join',
            payload: { config: { broadcast: { ack: false, self: false } } },
            ref: String(this.refCounter++),
          })
        );
        this.heartbeatTimer = setInterval(() => {
          if (this.socket && this.socket.readyState === 1) {
            this.socket.send(
              JSON.stringify({
                topic: 'phoenix',
                event: 'heartbeat',
                payload: {},
                ref: String(this.refCounter++),
              })
            );
          }
        }, 25_000);
      };
      ws.onmessage = (ev) => {
        try {
          const parsed = JSON.parse(String(ev.data || '{}')) as {
            event?: string;
            payload?: { status?: string };
          };
          if (parsed.event === 'phx_reply' && parsed.payload?.status === 'ok') {
            this.joined = true;
            this.onStatusChange?.(true);
          }
        } catch {
          // Ignore malformed frame
        }
      };
      ws.onerror = () => {
        this.joined = false;
        this.onStatusChange?.(false);
      };
      ws.onclose = () => {
        this.joined = false;
        if (this.heartbeatTimer) {
          clearInterval(this.heartbeatTimer);
          this.heartbeatTimer = null;
        }
        this.onStatusChange?.(false);
      };
    } catch {
      this.joined = false;
      this.onStatusChange?.(false);
    }
  }

  public disconnect(): void {
    this.joined = false;
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
    if (this.socket) {
      try {
        this.socket.onopen = null;
        this.socket.onmessage = null;
        this.socket.onerror = null;
        this.socket.onclose = null;
        this.socket.close();
      } catch {
        // Ignore close errors
      }
      this.socket = null;
    }
  }

  public sendRemoteCommand(command: Record<string, unknown>): boolean {
    if (!this.socket || this.socket.readyState !== 1) return false;
    try {
      this.socket.send(
        JSON.stringify({
          topic: this.getTopic(),
          event: 'broadcast',
          payload: {
            type: 'broadcast',
            event: 'remote_command',
            payload: command,
          },
          ref: String(this.refCounter++),
        })
      );
      return true;
    } catch {
      return false;
    }
  }

  public sendKey(key: RemoteKeyName): boolean {
    return this.sendRemoteCommand({ type: 'key', key });
  }

  public sendText(text: string, ai: boolean = false): boolean {
    return this.sendRemoteCommand({ type: 'text', text: text.trim(), ai });
  }

  public switchProfile(slug: string): boolean {
    return this.sendRemoteCommand({ type: 'profile', slug: slug.trim() });
  }
}

export interface ParsedQrPairingPayload {
  baseUrl: string;
  qrSecret: string;
  code: string;
  token: string;
  role: RemoteRole | '';
}

export interface PairRequestResponse {
  ok: boolean;
  requestId: string;
  expiresAtMs: number;
  bootstrapAdmin: boolean;
}

export interface PairPollResponse {
  status: 'pending' | 'approved' | 'dismissed' | 'expired';
  ok?: boolean;
  token?: string;
  deviceId?: string;
  role?: RemoteRole;
  expiresAtMs?: number;
}

export interface PairVerifyResponse {
  ok: boolean;
  token: string;
  deviceId: string;
  role: RemoteRole;
  expiresAtMs: number;
}

export interface PairedDeviceInfo {
  deviceId: string;
  deviceName: string;
  role: RemoteRole;
  googleEmail: string;
  createdAtMs: number;
  expiresAtMs: number;
  lastSeenMs: number;
  expired: boolean;
  daysRemaining: number;
  isCurrentDevice: boolean;
}

export interface GoogleAuthResponse {
  ok: boolean;
  role: 'ADMIN';
  token: string;
  deviceId: string;
  email: string;
  devices: PairedDeviceInfo[];
}

export interface AdminInviteResponse {
  ok: boolean;
  requestId: string;
  code: string;
  qrSecret: string;
  pairUrl: string;
  qrSvg?: string;
  role: RemoteRole;
  expiresAtMs: number;
}

export interface AiQueryResult {
  summary?: string;
  titles?: string[];
  topItem?: {
    name: string;
    deepLink?: string;
  };
  error?: string;
}

/**
 * Thrown when a protected Companion Remote endpoint returns HTTP 401 (unpaired, revoked, or 30-day Guest expired).
 */
export class RemoteUnauthorizedError extends Error {
  public readonly status = 401;
  public readonly errorCode: string;
  public readonly guestExpired: boolean;
  public readonly canRepair: boolean;

  constructor(errorCode: string = 'unauthorized', canRepair: boolean = true) {
    super(
      errorCode === 'guest_expired'
        ? 'Guest remote access expired after 30 days'
        : 'Companion Remote pairing required'
    );
    this.name = 'RemoteUnauthorizedError';
    this.errorCode = errorCode;
    this.guestExpired = errorCode === 'guest_expired';
    this.canRepair = canRepair;
  }
}

/**
 * Thrown when an authenticated Companion Remote device lacks role permission for an endpoint (HTTP 403).
 */
export class RemoteForbiddenError extends Error {
  public readonly status = 403;
  public readonly errorCode: string;
  public readonly requiredRole: string;

  constructor(errorCode: string = 'insufficient_role', requiredRole: string = '') {
    super(`Insufficient remote role (${errorCode})`);
    this.name = 'RemoteForbiddenError';
    this.errorCode = errorCode;
    this.requiredRole = requiredRole;
  }
}

export type SmartHomeRoutineId =
  | 'movie_time'
  | 'good_night'
  | 'all_lights_bright'
  | 'discover_wiz'
  | 'google_home_voice';

export type RemoteKeyName =
  | 'up'
  | 'down'
  | 'left'
  | 'right'
  | 'ok'
  | 'hold_ok'
  | 'menu'
  | 'back'
  | 'home'
  | 'apps'
  | 'mute'
  | 'vol_up'
  | 'vol_down'
  | 'power'
  | 'power_on'
  | 'power_off'
  | 'sleep'
  | 'gaming'
  | 'mirror'
  | 'smarthome'
  | 'settings'
  | 'sideshelf'
  | 'subtab_tv'
  | 'subtab_movie'
  | 'theme'
  | 'search'
  | 'users'
  | 'trakt';

export interface FetchInitLike {
  method?: string;
  headers?: Record<string, string>;
  body?: string;
  signal?: AbortSignal;
}

export interface FetchResponseLike {
  ok: boolean;
  status: number;
  json: () => Promise<unknown>;
}

export type FetchLike = (input: string, init?: FetchInitLike) => Promise<FetchResponseLike>;

export interface TvRemoteServiceOptions {
  authToken?: string;
  timeoutMs?: number;
  enforceTimeoutOnCustomFetch?: boolean;
  onAuthError?: ((err: RemoteUnauthorizedError | RemoteForbiddenError) => void) | null;
}

/**
 * Service encapsulating all remote control, Smart Home, Multi-User, Pairing, Google Admin OAuth,
 * Device Management, Wireless PC Unlock, and media broadcast operations against the embedded SoarTV server.
 */
export class TvRemoteService {
  public static readonly DEFAULT_TIMEOUT_MS = 3500;
  public static readonly NATIVE_REMOTE_HOST = 'remote.soartv.local';
  public static readonly NATIVE_AUTH_REDIRECT_URI = 'soartvremote://auth';

  private baseUrl: string;
  private authToken: string;
  private readonly fetchFn: FetchLike;
  private onAuthError: ((err: RemoteUnauthorizedError | RemoteForbiddenError) => void) | null;

  /**
   * Creates a new TvRemoteService instance.
   *
   * @param baseUrl Base URL of the TV's embedded server (e.g. "http://192.168.1.50:8484").
   * @param fetchFn Injectable fetch implementation for testability (Dependency Inversion).
   * @param options Optional initial auth token, timeout configuration, and auth error listener.
   */
  constructor(baseUrl: string = '', fetchFn?: FetchLike, options?: TvRemoteServiceOptions) {
    this.baseUrl = TvRemoteService.normalizeBaseUrl(baseUrl);
    this.authToken = (options?.authToken || '').trim();
    this.onAuthError = options?.onAuthError ?? null;
    const timeoutMs = options?.timeoutMs ?? TvRemoteService.DEFAULT_TIMEOUT_MS;
    if (fetchFn) {
      this.fetchFn = options?.enforceTimeoutOnCustomFetch
        ? TvRemoteService.createTimeoutFetch(fetchFn, timeoutMs)
        : fetchFn;
    } else {
      this.fetchFn = TvRemoteService.createTimeoutFetch(
        (url, init) => fetch(url, init as RequestInit),
        timeoutMs
      );
    }
  }

  /**
   * Wraps a fetch implementation with an AbortController hard timeout (defaults to 3500ms, BP-09).
   */
  public static createTimeoutFetch(
    rawFetch: FetchLike,
    timeoutMs: number = TvRemoteService.DEFAULT_TIMEOUT_MS
  ): FetchLike {
    return async (input: string, init?: FetchInitLike): Promise<FetchResponseLike> => {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), timeoutMs);
      try {
        const nextInit: FetchInitLike = init
          ? { ...init, signal: controller.signal }
          : { signal: controller.signal };
        return await rawFetch(input, nextInit);
      } finally {
        clearTimeout(timer);
      }
    };
  }

  /**
   * Normalizes a TV server base URL by stripping trailing slashes.
   */
  public static normalizeBaseUrl(url: string): string {
    return url.trim().replace(/\/+$/, '');
  }

  /**
   * Normalizes a user-supplied IP or URL into `http://<host>:<port>` (or empty string if blank).
   */
  public static normalizeHostInput(raw: string, defaultPort: number = 8484): string {
    const cleaned = (raw || '').trim().replace(/\/+$/, '');
    if (!cleaned) return '';
    if (/^https?:\/\//i.test(cleaned)) {
      return cleaned;
    }
    const hasPort = /:\d+$/.test(cleaned);
    return `http://${cleaned}${hasPort ? '' : `:${defaultPort}`}`;
  }

  /**
   * Resolves the active TV base URL dynamically without any hardcoded LAN IP (INC-02).
   * When served directly by the TV on port 8484, always prefers the live `loc.origin` so router/Wi-Fi
   * IP changes work automatically; inside `SoarTV-Remote.apk` (`remote.soartv.local`), uses `savedBaseUrl`.
   */
  public static resolveDynamicBaseUrl(
    loc: { protocol: string; hostname: string; port: string; origin: string },
    savedBaseUrl: string
  ): string {
    const host = (loc.hostname || '').trim().toLowerCase();
    const saved = TvRemoteService.normalizeHostInput(savedBaseUrl);
    const isSyntheticNative =
      loc.protocol === 'file:' || host === TvRemoteService.NATIVE_REMOTE_HOST || !host;

    if (isSyntheticNative) {
      return saved;
    }
    if (loc.port === '8484' && (loc.protocol === 'http:' || loc.protocol === 'https:')) {
      return TvRemoteService.normalizeBaseUrl(loc.origin);
    }
    if (saved) {
      return saved;
    }
    if (loc.protocol === 'http:' || loc.protocol === 'https:') {
      return TvRemoteService.normalizeBaseUrl(loc.origin);
    }
    return '';
  }

  /**
   * Probes candidate LAN TV addresses in parallel via `/api/auth/config` and returns the first responding base URL.
   */
  public static async probeLanTv(
    candidates: string[],
    fetchImpl?: FetchLike,
    probeTimeoutMs: number = 1200
  ): Promise<string | null> {
    const normalized = Array.from(
      new Set(candidates.map((c) => TvRemoteService.normalizeHostInput(c)).filter(Boolean))
    );
    if (normalized.length === 0) return null;

    const baseFetch: FetchLike = fetchImpl ?? ((url, init) => fetch(url, init as RequestInit));
    const timedFetch = TvRemoteService.createTimeoutFetch(baseFetch, probeTimeoutMs);

    const checks = normalized.map(async (base): Promise<string> => {
      const res = await timedFetch(`${base}/api/auth/config`, { method: 'GET' });
      if (!res.ok) {
        throw new Error(`HTTP ${res.status}`);
      }
      const data = (await res.json()) as Partial<AuthConfigResponse>;
      if (typeof data.paired !== 'boolean') {
        throw new Error('Not a SoarTV server');
      }
      return base;
    });

    try {
      return await Promise.any(checks);
    } catch {
      return null;
    }
  }

  /**
   * Builds prioritized candidate URLs (`http://<ip>:8484`) across mDNS and the `/24` IPv4 subnet
   * of `hintUrlOrIp` (or common home LAN subnets when no hint exists) so router DHCP IP changes
   * (such as `.27` -> `.8` after a power outage) recover automatically without manual entry.
   */
  public static buildSubnetCandidates(hintUrlOrIp: string = '', port: number = 8484): string[] {
    const normalizedHint = TvRemoteService.normalizeHostInput(hintUrlOrIp, port);
    const out: string[] = [
      `http://Android.local:${port}`,
      `http://soartv.local:${port}`,
    ];
    const seen = new Set<string>(out);

    const ipv4Match = normalizedHint.match(/^https?:\/\/(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?::\d+)?$/i);
    const prefixes: string[] = [];
    let skipExact = '';
    if (ipv4Match) {
      prefixes.push(`${ipv4Match[1]}.${ipv4Match[2]}.${ipv4Match[3]}`);
      skipExact = normalizedHint;
    }
    for (const fallbackPrefix of ['192.168.10', '192.168.1', '192.168.0', '10.0.0']) {
      if (!prefixes.includes(fallbackPrefix) && prefixes.length < 2) {
        prefixes.push(fallbackPrefix);
      }
    }

    for (const prefix of prefixes) {
      // Check common low router DHCP leases (.2 .. .64) first, then remaining (.65 .. .254)
      for (let host = 2; host <= 254; host++) {
        const candidate = `http://${prefix}.${host}:${port}`;
        if (candidate === skipExact) continue;
        if (!seen.has(candidate)) {
          seen.add(candidate);
          out.push(candidate);
        }
      }
    }
    return out;
  }

  /**
   * Automatically discovers a SoarTV Launcher server on the local Wi-Fi network in fast parallel
   * batches when the previously cached IP is unreachable (e.g. after router or TV power-cycle).
   */
  public static async discoverLanTv(
    lastKnownBaseUrl: string = '',
    fetchImpl?: FetchLike,
    batchSize: number = 6,
    probeTimeoutMs: number = 650
  ): Promise<string | null> {
    if (!fetchImpl && typeof window !== 'undefined') {
      const w = window as unknown as {
        SoarTvNative?: { discoverTv?: (hint: string) => string };
      };
      if (w.SoarTvNative && typeof w.SoarTvNative.discoverTv === 'function') {
        try {
          const nativeFound = TvRemoteService.normalizeHostInput(
            w.SoarTvNative.discoverTv(lastKnownBaseUrl || '')
          );
          if (nativeFound) {
            return nativeFound;
          }
        } catch {
          // Fall through to JS subnet scan
        }
      }
    }
    const candidates = TvRemoteService.buildSubnetCandidates(lastKnownBaseUrl);
    const step = Math.max(4, batchSize);
    for (let i = 0; i < candidates.length; i += step) {
      const slice = candidates.slice(i, i + step);
      const found = await TvRemoteService.probeLanTv(slice, fetchImpl, probeTimeoutMs);
      if (found) {
        return found;
      }
    }
    return null;
  }

  /**
   * Discovers ALL reachable SoarTV devices on the local Wi-Fi network (for multi-TV households).
   * Uses the native Android UDP/TCP bridge when available, falling back to parallel HTTP `/api/auth/config`
   * probes across prioritized subnet candidates in mobile browsers.
   */
  public static async discoverAllLanTvs(
    lastKnownBaseUrl: string = '',
    fetchImpl?: FetchLike,
    options?: { batchSize?: number; probeTimeoutMs?: number; maxCandidates?: number }
  ): Promise<HouseholdTvDevice[]> {
    const discovered: HouseholdTvDevice[] = [];

    if (!fetchImpl && typeof window !== 'undefined') {
      const w = window as unknown as {
        SoarTvNative?: { discoverAllTvsOnLan?: () => string };
      };
      if (w.SoarTvNative && typeof w.SoarTvNative.discoverAllTvsOnLan === 'function') {
        try {
          const raw = w.SoarTvNative.discoverAllTvsOnLan();
          const parsed = JSON.parse(raw || '[]') as Array<Record<string, unknown>>;
          if (Array.isArray(parsed)) {
            for (const row of parsed) {
              const lanIp = String(row.lanIp || '').trim();
              if (!lanIp) continue;
              const portNum = Number(row.port);
              const remotePort = Number.isFinite(portNum) && portNum > 0 ? portNum : 8484;
              const mac = normalizeMacAddress(String(row.macAddress || row.tvMac || ''));
              discovered.push({
                deviceId: String(row.deviceId || `lan:${lanIp}`).trim(),
                deviceName: String(row.deviceName || row.name || row.tvName || 'SoarTV').trim(),
                roomName: String(row.roomName || row.room || row.tvRoom || '').trim(),
                platform: String(row.platform || 'android-tv').trim(),
                brand: String(row.brand || row.tvBrand || '').trim(),
                model: String(row.model || '').trim(),
                lanIp,
                remotePort,
                mdnsHost: String(row.mdnsHost || '').trim(),
                realtimeChannel: '',
                lastSeenAt: new Date().toISOString(),
                macAddress: mac || undefined,
              });
            }
          }
        } catch {
          // Fall through to HTTP probe
        }
      }
      if (discovered.length > 0) {
        return mergeHouseholdTvLists([], discovered);
      }
    }

    const baseFetch: FetchLike = fetchImpl ?? ((url, init) => fetch(url, init as RequestInit));
    const probeTimeoutMs = options?.probeTimeoutMs ?? 550;
    const batchSize = Math.max(4, options?.batchSize ?? 12);
    const maxCandidates = Math.max(12, options?.maxCandidates ?? 80);
    const timedFetch = TvRemoteService.createTimeoutFetch(baseFetch, probeTimeoutMs);

    const allCandidates: string[] = [];
    const normalizedLast = TvRemoteService.normalizeHostInput(lastKnownBaseUrl);
    if (normalizedLast) allCandidates.push(normalizedLast);
    for (const c of TvRemoteService.buildSubnetCandidates(lastKnownBaseUrl)) {
      if (!allCandidates.includes(c)) allCandidates.push(c);
      if (allCandidates.length >= maxCandidates) break;
    }

    for (let i = 0; i < allCandidates.length; i += batchSize) {
      const slice = allCandidates.slice(i, i + batchSize);
      const settled = await Promise.allSettled(
        slice.map(async (base): Promise<HouseholdTvDevice | null> => {
          const res = await timedFetch(`${base}/api/auth/config`, { method: 'GET' });
          if (!res.ok) return null;
          const data = (await res.json()) as Partial<AuthConfigResponse>;
          if (typeof data.paired !== 'boolean') return null;
          const hostMatch = base.match(/^https?:\/\/([^:/]+)(?::(\d+))?/i);
          const host = hostMatch ? hostMatch[1] : '';
          const port = hostMatch && hostMatch[2] ? Number(hostMatch[2]) : 8484;
          const isIp = /^\d{1,3}(\.\d{1,3}){3}$/.test(host);
          const mac = normalizeMacAddress(data.tvMac);
          return {
            deviceId: (data.tvDeviceId || `lan:${host}`).trim(),
            deviceName: (data.tvName || 'SoarTV').trim(),
            roomName: (data.tvRoom || '').trim(),
            platform: (data.tvPlatform || 'android-tv').trim(),
            brand: (data.tvBrand || '').trim(),
            model: '',
            lanIp: isIp ? host : '',
            remotePort: Number.isFinite(port) && port > 0 ? port : 8484,
            mdnsHost: (data.mdnsHost || (!isIp ? host : '')).trim(),
            realtimeChannel: '',
            lastSeenAt: new Date().toISOString(),
            macAddress: mac || undefined,
          };
        })
      );
      for (const item of settled) {
        if (item.status === 'fulfilled' && item.value) {
          discovered.push(item.value);
        }
      }
    }

    return mergeHouseholdTvLists([], discovered);
  }

  /**
   * Returns `true` when the target TV is an LG webOS or Samsung Tizen web launcher controlled via
   * Supabase Realtime instead of an Android TV embedded HTTP server on port 8484.
   */
  public static isWebRealtimeTv(tv: HouseholdTvDevice | null | undefined): boolean {
    if (!tv) return false;
    const plat = (tv.platform || '').toLowerCase();
    return plat === 'lg-webos' || plat === 'samsung-tizen' || (!tv.lanIp && Boolean(tv.realtimeChannel));
  }

  /**
   * Builds `http://<lanIp>:<port>` for an Android TV directory entry, or `""` when no LAN IP is stored.
   */
  public static buildTvBaseUrl(tv: HouseholdTvDevice | null | undefined): string {
    if (!tv || !tv.lanIp.trim()) return '';
    const port = tv.remotePort > 0 && tv.remotePort <= 65535 ? tv.remotePort : 8484;
    return TvRemoteService.normalizeHostInput(`${tv.lanIp.trim()}:${port}`, port);
  }

  /**
   * Fetches all active household TVs from Supabase `public.tv_devices` using explicit column projection
   * (authorized ONLY for ADMIN and HOUSEHOLD remotes that possess `householdKey`).
   */
  public static async fetchHouseholdTvDevices(
    creds: HouseholdDirectoryCreds,
    fetchImpl?: FetchLike,
    timeoutMs: number = 3500
  ): Promise<HouseholdTvDevice[]> {
    const cleanUrl = TvRemoteService.normalizeBaseUrl(creds.supabaseUrl || '');
    const anonKey = (creds.supabaseAnonKey || '').trim();
    const householdKey = (creds.householdKey || '').trim();
    if (!cleanUrl || !anonKey || !householdKey) return [];

    const selectCols =
      'device_id,device_name,room_name,platform,brand,model,lan_ip,remote_port,mdns_host,realtime_channel,last_seen_at';
    const endpoint = `${cleanUrl}/rest/v1/tv_devices?select=${selectCols}&is_active=eq.true&order=last_seen_at.desc`;
    const baseFetch: FetchLike = fetchImpl ?? ((url, init) => fetch(url, init as RequestInit));
    const timedFetch = TvRemoteService.createTimeoutFetch(baseFetch, timeoutMs);

    try {
      const res = await timedFetch(endpoint, {
        method: 'GET',
        headers: {
          apikey: anonKey,
          Authorization: `Bearer ${anonKey}`,
          'x-soartv-household-key': householdKey,
          Accept: 'application/json',
        },
      });
      if (!res.ok) return [];
      const rows = (await res.json()) as Array<Record<string, unknown>>;
      if (!Array.isArray(rows)) return [];
      const out: HouseholdTvDevice[] = [];
      for (const r of rows) {
        const deviceId = String(r.device_id || r.device_slug || '').trim();
        if (!deviceId) continue;
        const portNum = Number(r.remote_port);
        out.push({
          deviceId,
          deviceName: String(r.device_name || deviceId).trim(),
          roomName: String(r.room_name || '').trim(),
          platform: String(r.platform || 'android-tv').trim(),
          brand: String(r.brand || '').trim(),
          model: String(r.model || '').trim(),
          lanIp: String(r.lan_ip || '').trim(),
          remotePort: Number.isFinite(portNum) && portNum > 0 ? portNum : 8484,
          mdnsHost: String(r.mdns_host || '').trim(),
          realtimeChannel: String(r.realtime_channel || '').trim(),
          lastSeenAt: String(r.last_seen_at || '').trim(),
        });
      }
      return out;
    } catch {
      return [];
    }
  }

  /**
   * Updates a TV's friendly `device_name` directly in Supabase `public.tv_devices` for HOUSEHOLD / ADMIN
   * remotes so renaming a TV syncs cleanly across all phones even when the TV is asleep.
   */
  public static async updateCloudTvName(
    creds: HouseholdDirectoryCreds,
    deviceId: string,
    newName: string,
    fetchImpl?: FetchLike,
    timeoutMs: number = 3500
  ): Promise<boolean> {
    const cleanUrl = TvRemoteService.normalizeBaseUrl(creds.supabaseUrl || '');
    const anonKey = (creds.supabaseAnonKey || '').trim();
    const householdKey = (creds.householdKey || '').trim();
    const cleanId = (deviceId || '').trim();
    const cleanName = sanitizeTvDisplayName(newName);
    if (!cleanUrl || !anonKey || !householdKey || !cleanId || !cleanName || cleanId.startsWith('lan:')) {
      return false;
    }
    const endpoint = `${cleanUrl}/rest/v1/tv_devices?device_id=eq.${encodeURIComponent(cleanId)}`;
    const baseFetch: FetchLike = fetchImpl ?? ((url, init) => fetch(url, init as RequestInit));
    const timedFetch = TvRemoteService.createTimeoutFetch(baseFetch, timeoutMs);
    try {
      const res = await timedFetch(endpoint, {
        method: 'PATCH',
        headers: {
          apikey: anonKey,
          Authorization: `Bearer ${anonKey}`,
          'x-soartv-household-key': householdKey,
          'Content-Type': 'application/json',
          Prefer: 'return=minimal',
        },
        body: JSON.stringify({ device_name: cleanName }),
      });
      return res.ok;
    } catch {
      return false;
    }
  }

  /**
   * Self-healing multi-TV reconnect cascade:
   * 1. LG webOS / Samsung Tizen TVs -> Supabase Realtime channel
   * 2. Cached LAN IP probe
   * 3. Fresh LAN IP pulled from Supabase `tv_devices` directory (survives any router/DHCP IP change!)
   * 4. Local mDNS hostname (`soartv-<name>.local`)
   * 5. Offline LAN UDP broadcast + `/24` scan (`discoverLanTv`)
   */
  public static async resolveReachableTv(
    activeTv: HouseholdTvDevice | null,
    currentBaseUrl: string,
    creds: HouseholdDirectoryCreds | null,
    fetchImpl?: FetchLike,
    options?: { skipSlowSubnetScan?: boolean }
  ): Promise<ResolvedTvConnection | null> {
    if (activeTv && TvRemoteService.isWebRealtimeTv(activeTv) && creds?.supabaseUrl && creds?.supabaseAnonKey) {
      return {
        mode: 'realtime',
        baseUrl: '',
        tv: activeTv,
        source: 'realtime',
      };
    }

    // Step 1: Cached LAN URL
    const cleanCurrent = TvRemoteService.normalizeHostInput(currentBaseUrl || '');
    if (cleanCurrent) {
      const hit = await TvRemoteService.probeLanTv([cleanCurrent], fetchImpl, 900);
      if (hit) {
        return { mode: 'lan', baseUrl: hit, tv: activeTv, source: 'cached' };
      }
    }

    // Step 2: Fresh LAN IP from Supabase `tv_devices`
    let matchedTv = activeTv;
    if (creds && creds.supabaseUrl && creds.supabaseAnonKey && creds.householdKey) {
      const freshTvs = await TvRemoteService.fetchHouseholdTvDevices(creds, fetchImpl, 3000);
      if (freshTvs.length > 0) {
        if (activeTv) {
          matchedTv = freshTvs.find((t) => t.deviceId === activeTv.deviceId) ?? activeTv;
        } else {
          matchedTv = freshTvs.find((t) => !TvRemoteService.isWebRealtimeTv(t)) ?? freshTvs[0];
        }
        if (matchedTv && TvRemoteService.isWebRealtimeTv(matchedTv)) {
          return { mode: 'realtime', baseUrl: '', tv: matchedTv, source: 'realtime' };
        }
        const freshUrl = TvRemoteService.buildTvBaseUrl(matchedTv);
        if (freshUrl && freshUrl !== cleanCurrent) {
          const hit = await TvRemoteService.probeLanTv([freshUrl], fetchImpl, 1200);
          if (hit) {
            return { mode: 'lan', baseUrl: hit, tv: matchedTv, source: 'supabase_lan' };
          }
        }
      }
    }

    // Step 3: Local mDNS hostname
    if (matchedTv && matchedTv.mdnsHost) {
      const mdnsUrl = TvRemoteService.normalizeHostInput(
        `${matchedTv.mdnsHost}:${matchedTv.remotePort || 8484}`,
        matchedTv.remotePort || 8484
      );
      if (mdnsUrl) {
        const hit = await TvRemoteService.probeLanTv([mdnsUrl], fetchImpl, 900);
        if (hit) {
          return { mode: 'lan', baseUrl: hit, tv: matchedTv, source: 'mdns' };
        }
      }
    }

    // Step 4: Offline LAN UDP / subnet discovery (skipped when native Android UDP/TCP discovery already ran or during fast wake polling)
    if (!options?.skipSlowSubnetScan) {
      const lanFound = await TvRemoteService.discoverLanTv(cleanCurrent, fetchImpl, 6, 650);
      if (lanFound) {
        return { mode: 'lan', baseUrl: lanFound, tv: matchedTv, source: 'udp_lan' };
      }
    }
    return null;
  }

  /**
   * Extracts a 128-bit QR pairing secret from `?pair=...` on a URL or query string.
   */
  public static extractPairSecretFromUrl(searchOrUrl: string): string {
    const raw = (searchOrUrl || '').trim();
    if (!raw) return '';
    const qIdx = raw.indexOf('?');
    const query = qIdx >= 0 ? raw.slice(qIdx + 1).split('#')[0] : raw.replace(/^\?/, '').split('#')[0];
    const params = new URLSearchParams(query);
    return (params.get('pair') || '').trim();
  }

  /**
   * Parses any scanned QR code payload (`http://<tv-ip>:8484/?pair=<secret>`,
   * `soartvremote://pair?url=<encoded>&pair=<secret>`, a 6-digit code, or a raw secret)
   * so scanning a QR code automatically discovers the TV endpoint and pairs in one step.
   */
  public static parsePairingQrPayload(rawInput: string): ParsedQrPairingPayload {
    const empty: ParsedQrPairingPayload = {
      baseUrl: '',
      qrSecret: '',
      code: '',
      token: '',
      role: '',
    };
    const raw = (rawInput || '').trim();
    if (!raw) return empty;

    if (/^\d{6}$/.test(raw)) {
      return { ...empty, code: raw };
    }

    const qIdx = raw.indexOf('?');
    const queryPart = qIdx >= 0 ? raw.slice(qIdx + 1).split('#')[0] : '';
    const params = new URLSearchParams(queryPart);
    const pairParam = (params.get('pair') || '').trim();
    const codeParam = (params.get('code') || '').trim();
    const tokenParam = (params.get('token') || '').trim();
    const roleRaw = (params.get('role') || '').trim().toUpperCase();
    const roleParam: RemoteRole | '' =
      roleRaw === 'ADMIN' || roleRaw === 'HOUSEHOLD' || roleRaw === 'GUEST'
        ? (roleRaw as RemoteRole)
        : '';
    const urlParam = (params.get('url') || '').trim();

    if (/^soartvremote:\/\//i.test(raw)) {
      return {
        baseUrl: urlParam ? TvRemoteService.normalizeHostInput(urlParam) : '',
        qrSecret: pairParam,
        code: /^\d{6}$/.test(codeParam) ? codeParam : '',
        token: tokenParam,
        role: roleParam,
      };
    }

    if (/^https?:\/\//i.test(raw)) {
      const originMatch = raw.match(/^(https?:\/\/[^/?#]+)/i);
      const extractedBase = originMatch ? TvRemoteService.normalizeHostInput(originMatch[1]) : '';
      return {
        baseUrl: urlParam ? TvRemoteService.normalizeHostInput(urlParam) : extractedBase,
        qrSecret: pairParam,
        code: /^\d{6}$/.test(codeParam) ? codeParam : '',
        token: tokenParam,
        role: roleParam,
      };
    }

    if (pairParam || tokenParam || codeParam) {
      return {
        baseUrl: urlParam ? TvRemoteService.normalizeHostInput(urlParam) : '',
        qrSecret: pairParam,
        code: /^\d{6}$/.test(codeParam) ? codeParam : '',
        token: tokenParam,
        role: roleParam,
      };
    }

    if (/^[A-Za-z0-9_-]{16,64}$/.test(raw)) {
      return { ...empty, qrSecret: raw };
    }

    return empty;
  }

  /**
   * Detects ISO/IEC 18004 `1:1:3:1:1` QR Finder Patterns in an 8-bit grayscale luminance frame
   * (`width x height`) with horizontal + vertical cross-verification so in-app camera QR pairing
   * succeeds even on Android WebViews where `window.BarcodeDetector` is unavailable.
   */
  public static hasQrFinderPatternInLuma(
    luma: Uint8Array,
    width: number,
    height: number
  ): boolean {
    if (!luma || width < 32 || height < 32 || luma.length < width * height) {
      return false;
    }
    let sum = 0;
    const stepSample = Math.max(1, Math.floor((width * height) / 1024));
    let countSample = 0;
    for (let i = 0; i < width * height; i += stepSample) {
      sum += luma[i];
      countSample++;
    }
    const threshold = countSample > 0 ? Math.floor(sum / countSample) : 128;

    const matches11311 = (counts: number[]): boolean => {
      const total = counts[0] + counts[1] + counts[2] + counts[3] + counts[4];
      if (total < 7) return false;
      const moduleSize = total / 7.0;
      const maxVariance = moduleSize * 0.65;
      return (
        Math.abs(moduleSize - counts[0]) <= maxVariance &&
        Math.abs(moduleSize - counts[1]) <= maxVariance &&
        Math.abs(3.0 * moduleSize - counts[2]) <= 3.0 * maxVariance &&
        Math.abs(moduleSize - counts[3]) <= maxVariance &&
        Math.abs(moduleSize - counts[4]) <= maxVariance
      );
    };

    const verifyVertical = (centerX: number, startY: number, maxModule: number): boolean => {
      const counts = [0, 0, 0, 0, 0];
      let y = startY;
      while (y >= 0 && luma[y * width + centerX] < threshold) {
        counts[2]++;
        y--;
      }
      if (y < 0) return false;
      while (y >= 0 && luma[y * width + centerX] >= threshold && counts[1] <= maxModule) {
        counts[1]++;
        y--;
      }
      if (y < 0 || counts[1] > maxModule) return false;
      while (y >= 0 && luma[y * width + centerX] < threshold && counts[0] <= maxModule) {
        counts[0]++;
        y--;
      }
      y = startY + 1;
      while (y < height && luma[y * width + centerX] < threshold) {
        counts[2]++;
        y++;
      }
      if (y >= height) return false;
      while (y < height && luma[y * width + centerX] >= threshold && counts[3] <= maxModule) {
        counts[3]++;
        y++;
      }
      if (y >= height || counts[3] > maxModule) return false;
      while (y < height && luma[y * width + centerX] < threshold && counts[4] <= maxModule) {
        counts[4]++;
        y++;
      }
      return matches11311(counts);
    };

    const centers: Array<{ x: number; y: number }> = [];
    const rowStep = Math.max(1, Math.floor(height / 64));
    for (let y = 2; y < height - 2; y += rowStep) {
      const counts = [0, 0, 0, 0, 0];
      let state = 0;
      for (let x = 0; x < width; x++) {
        const isDark = luma[y * width + x] < threshold;
        if (isDark) {
          if (state === 1 || state === 3) {
            state++;
          }
          counts[state]++;
        } else {
          if (state === 0) {
            if (counts[0] > 0) {
              state = 1;
              counts[1] = 1;
            }
          } else if (state === 2) {
            state = 3;
            counts[3] = 1;
          } else if (state === 4) {
            if (matches11311(counts)) {
              const total = counts[0] + counts[1] + counts[2] + counts[3] + counts[4];
              const centerX = Math.max(0, Math.min(width - 1, Math.floor(x - counts[4] - counts[3] - counts[2] / 2)));
              if (verifyVertical(centerX, y, Math.ceil(total / 2))) {
                const duplicate = centers.some(
                  (c) => Math.hypot(c.x - centerX, c.y - y) < Math.max(10, total * 0.6)
                );
                if (!duplicate) {
                  centers.push({ x: centerX, y });
                  if (centers.length >= 2) {
                    return true;
                  }
                }
              }
            }
            counts[0] = counts[2];
            counts[1] = counts[3];
            counts[2] = counts[4];
            counts[3] = 1;
            counts[4] = 0;
            state = 3;
          } else {
            counts[state]++;
          }
        }
      }
    }
    return false;
  }

  public setBaseUrl(newBaseUrl: string): void {
    this.baseUrl = TvRemoteService.normalizeBaseUrl(newBaseUrl);
  }

  public getBaseUrl(): string {
    return this.baseUrl;
  }

  public setAuthToken(token: string): void {
    this.authToken = (token || '').trim();
  }

  public getAuthToken(): string {
    return this.authToken;
  }

  public setOnAuthError(
    listener: ((err: RemoteUnauthorizedError | RemoteForbiddenError) => void) | null
  ): void {
    this.onAuthError = listener;
  }

  /**
   * Queries `/api/auth/config` to check current token validity, role, 30-day Guest expiry, and Google OAuth configuration.
   */
  public async getAuthConfig(timeoutMs?: number): Promise<AuthConfigResponse> {
    const fn =
      typeof timeoutMs === 'number' && timeoutMs > 0
        ? TvRemoteService.createTimeoutFetch(this.fetchFn, Math.max(800, timeoutMs))
        : this.fetchFn;
    const response = await fn(`${this.baseUrl}/api/auth/config`, this.buildGetInit());
    if (!response.ok) {
      throw new Error(`Failed to fetch auth config (HTTP ${response.status})`);
    }
    return (await response.json()) as AuthConfigResponse;
  }

  /**
   * Triggers the `"New Remote Detected"` modal on the TV (`POST /api/pair/request`) and returns a 5-minute `requestId`.
   */
  public async requestPairing(
    deviceName: string,
    clientId: string = ''
  ): Promise<PairRequestResponse> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/pair/request`,
      this.buildPostInit({
        deviceName: deviceName.trim() || 'Companion Remote',
        clientId: clientId.trim(),
      })
    );
    const body = (await this.safeJson(response)) as Record<string, unknown>;
    if (!response.ok) {
      throw new Error(String(body.message || body.error || `Pairing request failed (${response.status})`));
    }
    return body as unknown as PairRequestResponse;
  }

  /**
   * Polls `/api/pair/poll?requestId=...` so 1-click TV remote approval automatically pairs the waiting phone.
   */
  public async pollPairing(requestId: string): Promise<PairPollResponse> {
    const cleanId = encodeURIComponent(requestId.trim());
    const response = await this.fetchFn(
      `${this.baseUrl}/api/pair/poll?requestId=${cleanId}`,
      { method: 'GET' }
    );
    if (!response.ok) {
      throw new Error(`Pairing poll failed (HTTP ${response.status})`);
    }
    const data = (await response.json()) as PairPollResponse;
    if (data.status === 'approved' && data.token) {
      this.setAuthToken(data.token);
    }
    return data;
  }

  /**
   * Verifies either a 6-digit pairing code OR a scanned QR secret (`POST /api/pair/verify`) and stores the issued token.
   */
  public async verifyPairing(params: {
    code?: string;
    qrSecret?: string;
    requestId?: string;
    clientId?: string;
    qrCameraDetected?: boolean;
    deviceName?: string;
  }): Promise<PairVerifyResponse> {
    const payload: Record<string, unknown> = {
      code: (params.code || '').trim(),
      qrSecret: (params.qrSecret || '').trim(),
      deviceName: (params.deviceName || '').trim(),
    };
    if (params.requestId) payload.requestId = params.requestId.trim();
    if (params.clientId) payload.clientId = params.clientId.trim();
    if (params.qrCameraDetected) payload.qrCameraDetected = true;
    const response = await this.fetchFn(
      `${this.baseUrl}/api/pair/verify`,
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      }
    );
    const body = (await this.safeJson(response)) as Record<string, unknown>;
    if (!response.ok) {
      throw new Error(String(body.message || body.error || `Invalid pairing code (${response.status})`));
    }
    const verified = body as unknown as PairVerifyResponse;
    if (verified.token) {
      this.setAuthToken(verified.token);
    }
    return verified;
  }

  /**
   * Builds the Supabase Google OAuth URL (`soartvremote://auth` for native APK or `/auth/callback` for mobile browsers).
   */
  public buildGoogleSignInUrl(
    supabaseUrl: string,
    isNativeApp: boolean,
    webOrigin: string = ''
  ): string {
    const cleanSupabase = TvRemoteService.normalizeBaseUrl(supabaseUrl);
    if (!cleanSupabase) {
      throw new Error('Supabase URL is not configured on TV');
    }
    const baseRedirect = isNativeApp
      ? TvRemoteService.NATIVE_AUTH_REDIRECT_URI
      : `${TvRemoteService.normalizeBaseUrl(webOrigin || this.baseUrl)}/auth/callback`;
    return `${cleanSupabase}/auth/v1/authorize?provider=google&redirect_to=${encodeURIComponent(baseRedirect)}`;
  }

  /**
   * Launches the Google Admin Sign-In flow in the external browser / top-level window.
   */
  public startGoogleSignIn(
    supabaseUrl: string,
    isNativeApp: boolean,
    navigateFn?: (url: string) => void,
    webOrigin: string = ''
  ): string {
    const url = this.buildGoogleSignInUrl(supabaseUrl, isNativeApp, webOrigin);
    if (navigateFn) {
      navigateFn(url);
    } else if (typeof window !== 'undefined') {
      window.location.assign(url);
    }
    return url;
  }

  /**
   * Exchanges a Supabase Google OAuth `access_token` with the TV (`POST /api/auth/google`) for a permanent local ADMIN token.
   */
  public async exchangeGoogleToken(
    accessToken: string,
    deviceName: string = 'Admin Phone'
  ): Promise<GoogleAuthResponse> {
    const response = await this.fetchFn(`${this.baseUrl}/api/auth/google`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        accessToken: accessToken.trim(),
        deviceName: deviceName.trim() || 'Admin Phone',
      }),
    });
    const body = (await this.safeJson(response)) as Record<string, unknown>;
    if (response.status === 403) {
      throw new RemoteForbiddenError(String(body.error || 'email_not_whitelisted'), 'ADMIN');
    }
    if (!response.ok) {
      throw new Error(String(body.message || body.error || `Google sign-in failed (${response.status})`));
    }
    const authResp = body as unknown as GoogleAuthResponse;
    if (authResp.token) {
      this.setAuthToken(authResp.token);
    }
    return authResp;
  }

  /**
   * Lists all paired Companion Remote devices & guests (`GET /api/admin/devices`, ADMIN role required).
   */
  public async listPairedDevices(): Promise<PairedDeviceInfo[]> {
    const response = await this.fetchFn(`${this.baseUrl}/api/admin/devices`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to list paired devices (HTTP ${response.status})`);
    }
    const data = (await response.json()) as { devices?: PairedDeviceInfo[] };
    return Array.isArray(data.devices) ? data.devices : [];
  }

  /**
   * Immediately kicks/revokes a paired device or lost phone (`POST /api/admin/devices`, ADMIN role required).
   */
  public async revokeDevice(deviceId: string): Promise<PairedDeviceInfo[]> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/admin/devices`,
      this.buildPostInit({ action: 'revoke', deviceId: deviceId.trim() })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to revoke device (HTTP ${response.status})`);
    }
    const data = (await response.json()) as { devices?: PairedDeviceInfo[] };
    return Array.isArray(data.devices) ? data.devices : [];
  }

  /**
   * Changes a paired device's role (`GUEST` <-> `HOUSEHOLD` <-> `ADMIN`, ADMIN role required).
   */
  public async setDeviceRole(deviceId: string, role: RemoteRole): Promise<PairedDeviceInfo[]> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/admin/devices`,
      this.buildPostInit({ action: 'set_role', deviceId: deviceId.trim(), role })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to update device role (HTTP ${response.status})`);
    }
    const data = (await response.json()) as { devices?: PairedDeviceInfo[] };
    return Array.isArray(data.devices) ? data.devices : [];
  }

  /**
   * Renames a paired phone remote (`POST /api/admin/devices` with `action: "rename"`, ADMIN role required).
   */
  public async renamePairedDevice(deviceId: string, deviceName: string): Promise<PairedDeviceInfo[]> {
    const cleanName = deviceName.trim();
    if (!cleanName) {
      throw new Error('Device nickname cannot be empty');
    }
    const response = await this.fetchFn(
      `${this.baseUrl}/api/admin/devices`,
      this.buildPostInit({ action: 'rename', deviceId: deviceId.trim(), deviceName: cleanName })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to rename device (HTTP ${response.status})`);
    }
    const data = (await response.json()) as { devices?: PairedDeviceInfo[] };
    return Array.isArray(data.devices) ? data.devices : [];
  }

  /**
   * Fetches ultra-lightweight RAM-only live TV modal & focused text input state (`GET /api/live`).
   */
  public async getLiveState(): Promise<TvLiveState> {
    const response = await this.fetchFn(`${this.baseUrl}/api/live`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to fetch live TV state (HTTP ${response.status})`);
    }
    return (await response.json()) as TvLiveState;
  }

  /**
   * Creates a 5-minute 6-digit + QR invite for a specific role (`GUEST`, `HOUSEHOLD`, or `ADMIN`).
   */
  public async createInvite(role: RemoteRole = 'GUEST'): Promise<AdminInviteResponse> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/admin/devices`,
      this.buildPostInit({ action: 'create_invite', role })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to create invite (HTTP ${response.status})`);
    }
    return (await response.json()) as AdminInviteResponse;
  }

  /**
   * Fetches the current TV status, active user profile, Smart Home device states, and Phone Mirroring state.
   */
  public async getStatus(): Promise<TvStatus> {
    const response = await this.fetchFn(`${this.baseUrl}/api/status`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to fetch TV status (HTTP ${response.status})`);
    }
    return (await response.json()) as TvStatus;
  }

  /**
   * Sends a D-Pad, volume, or navigation key press to the TV Launcher.
   */
  public async sendKey(key: RemoteKeyName): Promise<boolean> {
    return this.postOk('/api/key', { key });
  }

  /**
   * Renames the currently connected TV via `POST /api/tv/rename` (ADMIN / HOUSEHOLD roles).
   * Falls back cleanly when targeting an older TV APK that predates `/api/tv/rename`.
   */
  public async renameTv(
    newName: string
  ): Promise<{ ok: boolean; tvName: string; syncedToTv: boolean; message?: string }> {
    const cleanName = sanitizeTvDisplayName(newName);
    if (!cleanName) {
      return { ok: false, tvName: '', syncedToTv: false, message: 'TV name cannot be empty' };
    }
    try {
      const response = await this.fetchFn(
        `${this.baseUrl}/api/tv/rename`,
        this.buildPostInit({ name: cleanName })
      );
      if (response.status === 401 || response.status === 403) {
        await this.throwIfUnauthorizedOrForbidden(response).catch(() => {});
        return {
          ok: false,
          tvName: cleanName,
          syncedToTv: false,
          message: 'Saved locally on phone (Household/Admin role needed to rename on TV)',
        };
      }
      if (response.status === 404 || response.status === 405) {
        return { ok: true, tvName: cleanName, syncedToTv: false };
      }
      const data = (await this.safeJson(response)) as Record<string, unknown>;
      return {
        ok: response.ok && data.ok !== false,
        tvName: typeof data.tvName === 'string' && data.tvName.trim() ? data.tvName.trim() : cleanName,
        syncedToTv: response.ok && data.ok !== false,
      };
    } catch {
      return { ok: true, tvName: cleanName, syncedToTv: false };
    }
  }

  /**
   * Explicitly wakes the TV display and exits any active screensaver (`POST /api/wake`).
   */
  public async wakeTv(): Promise<boolean> {
    return this.postOk('/api/wake', {});
  }

  /**
   * Turns the TV screen ON (wake), OFF (standby/sleep), or toggles power via `POST /api/power`.
   * Gracefully falls back to `POST /api/wake` on older TV APK builds that predate `/api/power`.
   */
  public async setTvPower(
    action: 'on' | 'off' | 'toggle',
    timeoutMs?: number
  ): Promise<TvPowerResult> {
    const cleanAction: 'on' | 'off' | 'toggle' =
      action === 'on' || action === 'off' ? action : 'toggle';
    const limitMs =
      typeof timeoutMs === 'number' && timeoutMs > 0
        ? timeoutMs
        : cleanAction === 'on'
          ? 1800
          : 3500;
    const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
    const timer = controller ? setTimeout(() => controller.abort(), limitMs) : null;
    try {
      const init = this.buildPostInit({ action: cleanAction });
      if (controller) {
        init.signal = controller.signal;
      }
      const response = await this.fetchFn(`${this.baseUrl}/api/power`, init);
      if (response.status === 401 || response.status === 403) {
        await this.throwIfUnauthorizedOrForbidden(response).catch(() => {});
        return { ok: false, action: cleanAction, message: 'Remote authorization required' };
      }
      if (response.status === 404 || response.status === 405) {
        if (cleanAction === 'on') {
          const woke = await this.wakeTv();
          return { ok: woke, action: 'on', screenOn: woke ? true : undefined, method: 'legacy_wake' };
        }
        return {
          ok: false,
          action: cleanAction,
          method: 'unsupported',
          message: 'Update SoarTV on your TV to enable sleep/power-off',
        };
      }
      const data = (await this.safeJson(response)) as Record<string, unknown>;
      return {
        ok: response.ok && data.ok !== false,
        action: (data.action === 'on' || data.action === 'off' ? data.action : cleanAction),
        screenOn: typeof data.screenOn === 'boolean' ? data.screenOn : undefined,
        method: typeof data.method === 'string' ? data.method : undefined,
        message: typeof data.message === 'string' ? data.message : undefined,
      };
    } catch {
      return { ok: false, action: cleanAction, message: 'TV unreachable' };
    } finally {
      if (timer) clearTimeout(timer);
    }
  }

  /**
   * Fetches Smart Home devices directly via `GET /api/smarthome`, falling back seamlessly to
   * `GET /api/status` on older TV APK builds that do not yet expose `GET /api/smarthome`.
   */
  public async getSmartHomeDevices(): Promise<SmartHomeStatusResponse> {
    const response = await this.fetchFn(`${this.baseUrl}/api/smarthome`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (response.status === 404 || response.status === 405) {
      const status = await this.getStatus();
      return {
        ok: true,
        enabled: status.enabledTabs ? status.enabledTabs.smarthome !== false : true,
        tvRoom: status.tvRoom || '',
        devices: Array.isArray(status.smartHome) ? status.smartHome : [],
      };
    }
    if (!response.ok) {
      throw new Error(`Failed to fetch Smart Home devices (HTTP ${response.status})`);
    }
    const data = (await response.json()) as Partial<SmartHomeStatusResponse>;
    return {
      ok: data.ok !== false,
      enabled: typeof data.enabled === 'boolean' ? data.enabled : true,
      tvRoom: typeof data.tvRoom === 'string' ? data.tvRoom : '',
      devices: Array.isArray(data.devices) ? data.devices : [],
      lightRooms: Array.isArray(data.lightRooms) ? data.lightRooms : undefined,
    };
  }

  /**
   * Executes a one-tap action on the currently mirrored TV modal (`POST /api/modal`).
   */
  public async executeModalAction(actionId: string): Promise<boolean> {
    const clean = (actionId || '').trim();
    if (!clean) return false;
    return this.postOk('/api/modal', { actionId: clean });
  }

  /**
   * Sends touchpad scroll deltas to the TV Launcher.
   */
  public async sendScroll(dx: number, dy: number): Promise<boolean> {
    return this.postOk('/api/scroll', {
      dx: Math.round(dx),
      dy: Math.round(dy),
    });
  }

  /**
   * Copies text from the mobile device to the TV clipboard and optionally triggers AI Search.
   */
  public async sendText(text: string, submit: boolean = false): Promise<boolean> {
    const trimmed = text.trim();
    if (!trimmed) {
      return false;
    }
    return this.postOk('/api/text', { text: trimmed, submit });
  }

  /**
   * Replaces the contents of the currently focused editable field on the TV (including third-party
   * apps such as Netflix, YouTube, or Stremio via SoarTV's Accessibility service), supporting full
   * typo corrections and empty-string clearing.
   */
  public async updateTvInputField(text: string, submit: boolean = false): Promise<boolean> {
    return this.postOk('/api/text', {
      text: text ?? '',
      submit,
      replaceInput: true,
    });
  }

  /**
   * Sends a voice command transcript from the phone's microphone to the TV.
   */
  public async sendVoiceCommand(transcript: string): Promise<boolean> {
    const trimmed = transcript.trim();
    if (!trimmed) {
      return false;
    }
    return this.postOk('/api/voice', { transcript: trimmed });
  }

  /**
   * Queries Gemini AI recommendations via the TV's encrypted API key (`POST /api/ai`).
   */
  public async askGeminiAi(query: string, openOnTv: boolean = false): Promise<AiQueryResult> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/ai`,
      this.buildPostInit({ query: query.trim(), openOnTv })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Gemini AI query failed (HTTP ${response.status})`);
    }
    return (await response.json()) as AiQueryResult;
  }

  /**
   * Fetches live Phone Mirroring & Cast capabilities and active session state from the TV.
   */
  public async getMirrorStatus(): Promise<PhoneMirrorStatusResponse | null> {
    try {
      const response = await this.fetchFn(
        `${this.baseUrl}/api/mirror/status`,
        this.buildGetInit()
      );
      await this.throwIfUnauthorizedOrForbidden(response);
      if (!response.ok) return null;
      return (await response.json()) as PhoneMirrorStatusResponse;
    } catch {
      return null;
    }
  }

  /**
   * Arms the TV's native LAN mirroring receiver (`POST /api/mirror/start`) and returns the
   * ephemeral session token and TCP port (`8486`) for direct H.264 + PCM screen mirroring.
   */
  public async startMirrorSession(opts: {
    deviceName?: string;
    platform?: string;
    quality?: string;
    audioEnabled?: boolean;
  } = {}): Promise<PhoneMirrorStartResponse | null> {
    try {
      const response = await this.fetchFn(
        `${this.baseUrl}/api/mirror/start`,
        this.buildPostInit({
          deviceName: opts.deviceName || 'Android Phone',
          platform: opts.platform || 'android',
          quality: opts.quality || '1080p',
          audioEnabled: opts.audioEnabled !== false,
        })
      );
      await this.throwIfUnauthorizedOrForbidden(response);
      if (!response.ok) return null;
      return (await response.json()) as PhoneMirrorStartResponse;
    } catch {
      return null;
    }
  }

  /**
   * Sends a Phone Mirroring / AirPlay / Cast action command to the TV (`POST /api/mirror/action`).
   */
  public async mirrorAction(
    action: PhoneMirrorRemoteAction,
    extra: Record<string, unknown> = {}
  ): Promise<boolean> {
    return this.postOk('/api/mirror/action', { action, ...extra });
  }

  /**
   * Uploads a photo or video directly from the phone's gallery/Camera Roll to display in 4K on the TV.
   * Supports multi-photo/video album batches (`batchId`, `show`, `append`).
   */
  public async uploadMirrorMedia(
    file: File,
    opts: { batchId?: string; show?: boolean; append?: boolean } = {}
  ): Promise<{
    ok: boolean;
    kind?: string;
    title?: string;
    error?: string;
    albumId?: string;
    albumIndex?: number;
    itemIndex?: number;
    albumTotal?: number;
  }> {
    try {
      const headers: Record<string, string> = {
        'Content-Type': file.type || 'application/octet-stream',
      };
      if (this.authToken) {
        headers.Authorization = `Bearer ${this.authToken}`;
      }
      const params: string[] = [`name=${encodeURIComponent(file.name || 'media')}`];
      if (opts.batchId) params.push(`batchId=${encodeURIComponent(opts.batchId)}`);
      if (opts.show === false) params.push('show=0');
      if (opts.append) params.push('append=1');
      const url = `${this.baseUrl}/api/mirror/upload?${params.join('&')}`;
      const res = await fetch(url, {
        method: 'POST',
        headers,
        body: file,
      });
      await this.throwIfUnauthorizedOrForbidden(res as unknown as FetchResponseLike);
      const data = (await res.json()) as {
        ok?: boolean;
        kind?: string;
        title?: string;
        error?: string;
        albumId?: string;
        albumIndex?: number;
        itemIndex?: number;
        albumTotal?: number;
      };
      return {
        ok: Boolean(res.ok && data?.ok),
        kind: data?.kind,
        title: data?.title,
        error: data?.error,
        albumId: data?.albumId,
        albumIndex: data?.albumIndex,
        itemIndex: data?.itemIndex,
        albumTotal: data?.albumTotal,
      };
    } catch (err) {
      return { ok: false, error: err instanceof Error ? err.message : 'upload_failed' };
    }
  }

  /**
   * Broadcasts/casts a media or video URL (`http://`, `https://`, `stremio://`) to the TV.
   */
  public async castMedia(
    url: string,
    title: string = 'Shared Media',
    sender: string = 'Remote'
  ): Promise<boolean> {
    const trimmedUrl = url.trim();
    if (!trimmedUrl) {
      return false;
    }
    return this.postOk('/api/cast', {
      url: trimmedUrl,
      title: title.trim() || 'Shared Media',
      sender: sender.trim() || 'Remote',
    });
  }

  /**
   * Toggles a Smart Home device (Sensibo AC, WiZ V2 Lights, Switcher Boiler, Tuya AC).
   */
  public async toggleSmartHomeDevice(deviceId: string): Promise<TvStatus> {
    return this.postForStatus('/api/smarthome', { deviceId, tempDelta: 0 });
  }

  /**
   * Adjusts the target temperature of an AC device (Sensibo or Tuya).
   */
  public async adjustAcTemperature(deviceId: string, tempDelta: number): Promise<TvStatus> {
    return this.postForStatus('/api/smarthome', { deviceId, tempDelta });
  }

  /**
   * Sets full AC parameters (power, mode, target temperature, and fan speed) on Sensibo or Tuya AC.
   */
  public async setAcParameters(
    deviceId: string,
    on: boolean,
    acMode: string,
    targetTemp: number,
    fanLevel: string
  ): Promise<TvStatus> {
    return this.postForStatus('/api/smarthome', {
      action: 'ac_params',
      deviceId,
      on,
      acMode,
      targetTemp,
      fanLevel,
    });
  }

  /**
   * Sets full WiZ V2 light parameters (power, dimming brightness percentage, and color temperature in Kelvin).
   */
  public async setLightParameters(
    deviceId: string,
    on: boolean,
    brightness: number,
    colorTempK: number
  ): Promise<TvStatus> {
    return this.postForStatus('/api/smarthome', {
      action: 'light_params',
      deviceId,
      on,
      brightness,
      colorTempK,
    });
  }

  /**
   * Turns on the Switcher Water Boiler with a specified auto-off timer duration in minutes.
   */
  public async setBoilerTimer(deviceId: string, timerMinutes: number): Promise<TvStatus> {
    return this.postForStatus('/api/smarthome', {
      action: 'boiler_timer',
      deviceId,
      timerMinutes,
    });
  }

  /**
   * Executes a multi-device Smart Home routine or triggers dynamic WiZ UDP bulb discovery on the TV's Wi-Fi.
   */
  public async executeSmartHomeRoutine(routineId: SmartHomeRoutineId): Promise<TvStatus> {
    return this.postForStatus('/api/smarthome', {
      action: 'routine',
      routineId,
    });
  }

  /**
   * Switches the active TV user profile.
   */
  public async switchUserProfile(username: string): Promise<TvStatus> {
    return this.postForStatus('/api/user', {
      action: 'switch',
      username: username.trim().toLowerCase(),
    });
  }

  /**
   * Adds or updates a user profile on the TV and syncs it to Supabase.
   */
  public async addUserProfile(displayName: string, traktUsername: string = ''): Promise<TvStatus> {
    return this.postForStatus('/api/user', {
      action: 'add',
      displayName: displayName.trim(),
      traktUsername: traktUsername.trim(),
    });
  }

  /**
   * Launches an installed Android TV application by package name.
   */
  public async launchApp(packageName: string): Promise<boolean> {
    const trimmed = packageName.trim();
    if (!trimmed) {
      return false;
    }
    return this.postOk('/api/app', { pkg: trimmed });
  }

  /**
   * Switches between the custom SoarTV Launcher ("soartv"), the TV's factory Native Launcher ("original"),
   * or opens the on-TV Settings screen ("settings").
   */
  public async setLauncherMode(mode: 'soartv' | 'original' | 'settings'): Promise<boolean> {
    return this.postOk('/api/launcher_mode', { mode });
  }

  /**
   * Saves an optional GitHub Personal Access Token (Contents: Read-only) into encrypted TV Secrets
   * and triggers an immediate OTA self-update check against the TV's configured GitHub repository.
   */
  public async triggerSelfUpdate(
    githubToken: string = '',
    githubRepo: string = ''
  ): Promise<boolean> {
    return this.postOk('/api/update', {
      githubToken: githubToken.trim(),
      githubRepo: githubRepo.trim(),
    });
  }

  /**
   * Fetches the current Gaming Zone laptop status (awake, locked, HDMI vs. Wi-Fi, Sunshine state, and games).
   */
  public async getGamingStatus(): Promise<GamingStatus> {
    const response = await this.fetchFn(`${this.baseUrl}/api/gaming`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to fetch Gaming Zone status (HTTP ${response.status})`);
    }
    return (await response.json()) as GamingStatus;
  }

  /**
   * Unlocks the Windows Gaming PC wirelessly (`POST /api/gaming` `action: "unlock"`, ADMIN role required).
   */
  public async unlockLaptop(pin: string): Promise<GamingStatus> {
    const cleanPin = pin.trim();
    if (!cleanPin) {
      throw new Error('Windows unlock PIN is required');
    }
    const response = await this.fetchFn(
      `${this.baseUrl}/api/gaming`,
      this.buildPostInit({ action: 'unlock', pin: cleanPin })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to unlock gaming PC (HTTP ${response.status})`);
    }
    return (await response.json()) as GamingStatus;
  }

  /**
   * Wakes the gaming laptop, unlocks Windows if an alphanumeric PIN is provided, and launches a game.
   */
  public async launchGame(gameId: string, pin: string = ''): Promise<GamingStatus> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/gaming`,
      this.buildPostInit({
        action: 'launch',
        gameId: gameId.trim() || 'steam_bigpicture',
        pin: pin.trim(),
      })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to launch game (HTTP ${response.status})`);
    }
    return (await response.json()) as GamingStatus;
  }

  /**
   * Hides or re-shows a game in the Gaming Zone picker.
   */
  public async setGameHidden(gameId: string, hidden: boolean): Promise<GamingStatus> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/gaming`,
      this.buildPostInit({
        action: 'hide',
        gameId: gameId.trim(),
        hidden,
      })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to update game visibility (HTTP ${response.status})`);
    }
    return (await response.json()) as GamingStatus;
  }

  /**
   * Sends a Wake-on-LAN magic packet + S0 Modern Standby wake signal to the gaming laptop.
   */
  public async wakeGamingPc(): Promise<GamingStatus> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/gaming`,
      this.buildPostInit({ action: 'wake' })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to wake gaming PC (HTTP ${response.status})`);
    }
    return (await response.json()) as GamingStatus;
  }

  /**
   * Forces a live sync of the game catalog with the Laptop Gaming Agent (:8485).
   */
  public async syncGamingLibrary(): Promise<GamingStatus> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/gaming`,
      this.buildPostInit({ action: 'refresh' })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Failed to sync gaming library (HTTP ${response.status})`);
    }
    return (await response.json()) as GamingStatus;
  }

  /**
   * Returns the direct LAN download URL for the standalone Android Companion Remote APK (`SoarTV-Remote.apk`).
   */
  public getAndroidApkDownloadUrl(): string {
    return `${this.baseUrl}/SoarTV-Remote.apk`;
  }

  /** Fetches direct-execute unified autocomplete suggestions for the Dynamic Search view. */
  public async getSearchSuggestions(
    query: string,
    includeRemote: boolean = true
  ): Promise<DynamicSearchResponse> {
    const q = encodeURIComponent((query || '').trim());
    const rem = includeRemote ? '1' : '0';
    const response = await this.fetchFn(
      `${this.baseUrl}/api/search/suggest?q=${q}&remote=${rem}`,
      this.buildGetInit()
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Search suggest failed (HTTP ${response.status})`);
    }
    return (await response.json()) as DynamicSearchResponse;
  }

  /** Fetches the Home screen catalog rows (Continue Watching, Watch List, Recommended, Trending, Genre list). */
  public async getHomeCatalog(subTab?: 'tv' | 'movie'): Promise<DynamicHomeCatalogResponse> {
    const qs = subTab ? `?subTab=${encodeURIComponent(subTab)}` : '';
    const response = await this.fetchFn(`${this.baseUrl}/api/home/catalog${qs}`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Home catalog failed (HTTP ${response.status})`);
    }
    return (await response.json()) as DynamicHomeCatalogResponse;
  }

  /** Lazily fetches items for a single genre row inside the Dynamic Home "All" accordion. */
  public async getHomeGenreRow(
    subTab: 'tv' | 'movie',
    genre: string,
    limit: number = 24
  ): Promise<DynamicHomeGenreResponse> {
    const qs = `?subTab=${encodeURIComponent(subTab)}&genre=${encodeURIComponent(genre)}&limit=${limit}`;
    const response = await this.fetchFn(`${this.baseUrl}/api/home/genre${qs}`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Home genre fetch failed (HTTP ${response.status})`);
    }
    return (await response.json()) as DynamicHomeGenreResponse;
  }

  /** Opens a Home item (Continue Watching or Pick) directly in Stremio on the TV. */
  public async openHomeItem(payload: {
    rowType: string;
    key?: string;
    uri?: string;
    title?: string;
    kind?: string;
    imdbId?: string;
  }): Promise<boolean> {
    return this.postOk('/api/home/open', payload);
  }

  /** Executes a long-press item action on Home (reorder, hide, vote_up, vote_down, toggle_watched, watchlist_add/remove, sort_similarity). */
  public async performHomeItemAction(payload: {
    rowType: string;
    subTab: 'tv' | 'movie';
    key: string;
    action: string;
    delta?: number;
  }): Promise<boolean> {
    return this.postOk('/api/home/item-action', payload);
  }

  /** Dispatches a playback, seek, volume, captions, subtitle delay, or screensaver-dim action. */
  public async sendMediaAction(
    action: string,
    extra: Record<string, unknown> = {}
  ): Promise<{ ok: boolean; audio?: TvAudioState }> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/media`,
      this.buildPostInit({ action, ...extra })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      return { ok: false };
    }
    return (await response.json()) as { ok: boolean; audio?: TvAudioState };
  }

  /** Reads the latest scraped Stremio subtitle track list and delay readout from the TV. */
  public async getSubtitleState(): Promise<DynamicSubtitleSnapshot> {
    const response = await this.fetchFn(`${this.baseUrl}/api/media/subtitles`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      return { panelOpen: false, delayLabel: '', lastMethod: 'idle', message: '', updatedAtMs: 0, languages: [], tracks: [] };
    }
    return (await response.json()) as DynamicSubtitleSnapshot;
  }

  /** Fetches the version metadata of the `SoarTV-Remote.apk` hosted by the connected TV. */
  public async getRemoteApkVersion(timeoutMs: number = 3000): Promise<RemoteApkVersionInfo | null> {
    if (!this.baseUrl) return null;
    try {
      const fn =
        typeof timeoutMs === 'number' && timeoutMs > 0
          ? TvRemoteService.createTimeoutFetch(this.fetchFn, Math.max(800, timeoutMs))
          : this.fetchFn;
      const response = await fn(
        `${this.baseUrl}/remote_version.json?t=${Date.now()}`,
        { method: 'GET' }
      );
      if (!response.ok) return null;
      const raw = (await response.json()) as Partial<RemoteApkVersionInfo>;
      return {
        versionCode: typeof raw.versionCode === 'number' ? raw.versionCode : Number(raw.versionCode) || 0,
        versionName: typeof raw.versionName === 'string' ? raw.versionName.trim() : '',
        buildHash: typeof raw.buildHash === 'string' ? raw.buildHash.trim() : '',
      };
    } catch {
      return null;
    }
  }

  /** Sets, extends, or turns off the TV Sleep Timer (including "End of Show"). */
  public async setSleepTimer(
    action: 'set' | 'add' | 'end_of_show' | 'off',
    extra: { minutes?: number; deltaMinutes?: number; remainingMs?: number } = {}
  ): Promise<TvSleepTimerState & { ok: boolean }> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/sleep-timer`,
      this.buildPostInit({ action, ...extra })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      return { ok: false, minutesLeft: 0, sleepAtLabel: '' };
    }
    return (await response.json()) as TvSleepTimerState & { ok: boolean };
  }

  /** Captures a PNG screenshot directly from the TV (returns Blob + DRM warning metadata). */
  public async captureTvScreenshot(): Promise<DynamicScreenshotResult> {
    const response = await this.fetchFn(`${this.baseUrl}/api/screenshot`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    const headers = (response as unknown as { headers?: { get?(k: string): string | null } }).headers;
    const drmWarning = headers?.get?.('x-soartv-drm-warning') === '1';
    const method = headers?.get?.('x-soartv-capture-method') || '';
    if (!response.ok) {
      const errData = (await this.safeJson(response)) as Record<string, unknown>;
      return {
        ok: false,
        drmWarning: Boolean(errData.drmWarning) || drmWarning,
        method,
        error: String(errData.error || `HTTP ${response.status}`),
      };
    }
    const blobFn = (response as unknown as { blob?: () => Promise<Blob> }).blob;
    const blob = typeof blobFn === 'function' ? await blobFn.call(response) : undefined;
    return { ok: Boolean(blob), blob, drmWarning, method };
  }

  /** Searches strictly inside SoarTV Settings on the TV. */
  public async searchSettings(query: string): Promise<DynamicSettingsSearchResponse> {
    const q = encodeURIComponent((query || '').trim());
    const response = await this.fetchFn(`${this.baseUrl}/api/settings/search?q=${q}`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Settings search failed (HTTP ${response.status})`);
    }
    return (await response.json()) as DynamicSettingsSearchResponse;
  }

  /** Jumps to a setting path on TV or toggles a boolean setting inline. */
  public async performSettingsAction(action: 'jump' | 'toggle', encodedPath: string): Promise<boolean> {
    return this.postOk('/api/settings/action', { action, encodedPath });
  }

  /** Fetches the full installed TV apps catalog (with favorite/hidden/uninstall flags). */
  public async getAllApps(): Promise<DynamicInstalledAppItem[]> {
    const response = await this.fetchFn(`${this.baseUrl}/api/apps`, this.buildGetInit());
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) return [];
    const data = (await response.json()) as { apps?: DynamicInstalledAppItem[] };
    return Array.isArray(data.apps) ? data.apps : [];
  }

  /** Returns an authenticated LAN image URL for an installed TV app's high-resolution launcher icon PNG. */
  public getAppIconUrl(pkg: string): string {
    const cleanPkg = (pkg || '').trim();
    if (!cleanPkg || !this.baseUrl) return '';
    const tokenPart = this.authToken ? `&token=${encodeURIComponent(this.authToken)}` : '';
    return `${this.baseUrl}/api/apps/icon?pkg=${encodeURIComponent(cleanPkg)}&v=3${tokenPart}`;
  }

  /** Manages an installed TV app (launch, favorite, unfavorite, hide, unhide, uninstall). */
  public async manageApp(pkg: string, action: string, delta: number = 0): Promise<boolean> {
    return this.postOk('/api/apps/manage', { pkg, action, delta });
  }

  /** Starts, stops, or polls headless Bluetooth controller scanning on the TV. */
  public async controllerScanAction(
    action: 'controllers_scan_start' | 'controllers_scan_stop' | 'controllers_scan_status' | 'controller_pair',
    extra: { showAll?: boolean; address?: string } = {}
  ): Promise<DynamicControllerScanResponse> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/gaming`,
      this.buildPostInit({ action, ...extra })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Controller scan action failed (HTTP ${response.status})`);
    }
    return (await response.json()) as DynamicControllerScanResponse;
  }

  /** Edits, resets, or unpairs a Bluetooth/USB controller directly from the phone. */
  public async manageController(
    action: 'controller_edit' | 'controller_reset' | 'controller_unpair',
    payload: { descriptor: string; customName?: string; color?: string; address?: string }
  ): Promise<GamingStatus> {
    const response = await this.fetchFn(
      `${this.baseUrl}/api/gaming`,
      this.buildPostInit({ action, ...payload })
    );
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`Controller manage action failed (HTTP ${response.status})`);
    }
    return (await response.json()) as GamingStatus;
  }

  /** Toggles in-game pause (Esc) on the active game stream or HDMI PC game. */
  public async toggleGamePause(): Promise<boolean> {
    return this.postOk('/api/gaming', { action: 'pause_toggle' });
  }

  /** Sends an active GameStream command (pause_toggle, mouse_move, mouse_click, mouse_scroll, text, toggle_stats, quit_game). */
  public async sendStreamCommand(
    action: 'pause_toggle' | 'mouse_move' | 'mouse_click' | 'mouse_scroll' | 'text' | 'toggle_stats' | 'quit_game',
    extra: Record<string, unknown> = {}
  ): Promise<boolean> {
    return this.postOk('/api/stream', { action, ...extra });
  }

  private buildGetInit(): FetchInitLike {
    if (!this.authToken) {
      return { method: 'GET' };
    }
    return {
      method: 'GET',
      headers: { Authorization: `Bearer ${this.authToken}` },
    };
  }

  private buildPostInit(payload: Record<string, unknown>): FetchInitLike {
    const headers: Record<string, string> = { 'Content-Type': 'application/json' };
    if (this.authToken) {
      headers.Authorization = `Bearer ${this.authToken}`;
    }
    return {
      method: 'POST',
      headers,
      body: JSON.stringify(payload),
    };
  }

  private async safeJson(response: FetchResponseLike): Promise<unknown> {
    try {
      return await response.json();
    } catch {
      return {};
    }
  }

  private async throwIfUnauthorizedOrForbidden(response: FetchResponseLike): Promise<void> {
    if (response.status === 401) {
      const data = (await this.safeJson(response)) as Record<string, unknown>;
      const err = new RemoteUnauthorizedError(
        String(data.error || 'unauthorized'),
        data.canRepair !== false
      );
      if (this.onAuthError) this.onAuthError(err);
      throw err;
    }
    if (response.status === 403) {
      const data = (await this.safeJson(response)) as Record<string, unknown>;
      const err = new RemoteForbiddenError(
        String(data.error || 'insufficient_role'),
        String(data.requiredRole || '')
      );
      if (this.onAuthError) this.onAuthError(err);
      throw err;
    }
  }

  private async postOk(path: string, payload: Record<string, unknown>): Promise<boolean> {
    try {
      const response = await this.fetchFn(`${this.baseUrl}${path}`, this.buildPostInit(payload));
      if (response.status === 401 || response.status === 403) {
        await this.throwIfUnauthorizedOrForbidden(response).catch(() => {});
        return false;
      }
      return response.ok;
    } catch {
      return false;
    }
  }

  private async postForStatus(path: string, payload: Record<string, unknown>): Promise<TvStatus> {
    const response = await this.fetchFn(`${this.baseUrl}${path}`, this.buildPostInit(payload));
    await this.throwIfUnauthorizedOrForbidden(response);
    if (!response.ok) {
      throw new Error(`TV request failed on ${path} (HTTP ${response.status})`);
    }
    return (await response.json()) as TvStatus;
  }
}

import { describe, expect, it } from 'vitest';
import {
  DynamicContextDebouncer,
  classifyGamingPcActionMode,
  computeProgressPercent,
  formatEndsAtClock,
  formatMediaClock,
  groupSettingsIntoSections,
  isStremioPlayback,
  mergeSearchHistory,
  resolveDynamicContext,
} from './DynamicContextResolver';
import {
  DynamicSettingSearchItem,
  TvLiveState,
  resolveInitialDockTab,
  resolveTabVisibility,
} from './TvRemoteService';

describe('DynamicContextResolver & Startup Tab Rules', () => {
  it('places dynamic as leftmost dock tab while keeping remote default unless opted in', () => {
    const vis = resolveTabVisibility({ gaming: true, smarthome: true, reels: false });
    expect(vis.visibleDockTabs[0]).toBe('dynamic');
    expect(vis.visibleDockTabs[1]).toBe('remote');
    expect(resolveInitialDockTab('', vis)).toBe('remote');
    expect(resolveInitialDockTab('remote', vis)).toBe('remote');
    expect(resolveInitialDockTab('dynamic', vis)).toBe('dynamic');
    expect(resolveInitialDockTab('unknown', vis)).toBe('remote');
  });

  it('enforces Smart Priority: Modal > Focused Input > Active Game Stream > Foreground Video > SoarTV Screen', () => {
    const baseLive: TvLiveState = {
      screenOn: true,
      activeScreen: 1,
      tvContext: {
        foregroundPackage: 'io.soartv',
        foregroundClass: 'HomeActivity',
        appLabel: 'SoarTV',
        category: 'launcher',
        isDrmApp: false,
        isStremio: false,
        hostAttached: true,
        sideShelfOpen: false,
        subTab: 0,
        settingsSearchActive: false,
        settingsSearchTitle: '',
        screensaverActive: false,
      },
      playback: {
        active: true,
        state: 'playing',
        packageName: 'com.spotify.tv.android',
        appLabel: 'Spotify',
        title: 'Midnight City',
        subtitle: 'M83',
        positionMs: 45_000,
        durationMs: 240_000,
        canSeek: true,
        canRewind: true,
        canFastForward: true,
        canSkipNext: true,
        canSkipPrev: true,
        isMusic: true,
        isStremio: false,
        isDrm: false,
      },
    };

    // Priority 5: SoarTV Home with background Spotify shows Home + mini-bar
    const homeWithBgMusic = resolveDynamicContext(baseLive);
    expect(homeWithBgMusic.kind).toBe('soartv_home');
    expect(homeWithBgMusic.showBackgroundMiniPlayer).toBe(true);

    // Priority 3: Active PC Game Stream overrides Home
    const gameStream = resolveDynamicContext({
      ...baseLive,
      activeGameStream: { active: true, gameId: 'steam_1', title: 'Hades', host: '192.168.1.50' },
    });
    expect(gameStream.kind).toBe('game_stream');
    expect(gameStream.urgent).toBe(true);

    // Priority 2: Focused input in external app overrides Game Stream
    const extInput = resolveDynamicContext({
      ...baseLive,
      activeGameStream: { active: true, gameId: 'steam_1', title: 'Hades', host: '192.168.1.50' },
      focusedInput: { active: true, text: 'hello', packageName: 'com.netflix.ninja', appLabel: 'Netflix' },
    });
    expect(extInput.kind).toBe('focused_input');

    // Priority 1: Active TV Modal overrides everything
    const modal = resolveDynamicContext({
      ...baseLive,
      focusedInput: { active: true, text: 'hello', packageName: 'com.netflix.ninja', appLabel: 'Netflix' },
      activeModal: { active: true, id: 'trakt', kind: 'qr_link', title: 'Connect Trakt', actions: [] },
    });
    expect(modal.kind).toBe('modal');
    expect(modal.urgent).toBe(true);
  });

  it('keeps SoarTV Search and Settings searchable columns inside their specialized Dynamic views', () => {
    const searchLive: TvLiveState = {
      screenOn: true,
      activeScreen: 0,
      focusedInput: { active: true, text: 'str', packageName: 'io.soartv', appLabel: 'SoarTV Search', inputKind: 'search' },
      tvContext: {
        foregroundPackage: 'io.soartv',
        foregroundClass: 'HomeActivity',
        appLabel: 'SoarTV',
        category: 'launcher',
        isDrmApp: false,
        isStremio: false,
        hostAttached: true,
        sideShelfOpen: false,
        subTab: 0,
        settingsSearchActive: false,
        settingsSearchTitle: '',
        screensaverActive: false,
      },
    };
    expect(resolveDynamicContext(searchLive).kind).toBe('soartv_search');

    const settingsLeafLive: TvLiveState = {
      ...searchLive,
      activeScreen: 6,
      tvContext: { ...searchLive.tvContext!, settingsSearchActive: true, settingsSearchTitle: 'Timezones' },
    };
    expect(resolveDynamicContext(settingsLeafLive).kind).toBe('soartv_settings');
  });

  it('resolves foreground Stremio playback to media_video and Spotify foreground to media_music', () => {
    const stremioPlaying: TvLiveState = {
      screenOn: true,
      tvContext: {
        foregroundPackage: 'com.stremio.one',
        foregroundClass: 'PlayerActivity',
        appLabel: 'Stremio',
        category: 'video',
        isDrmApp: false,
        isStremio: true,
        hostAttached: false,
        sideShelfOpen: false,
        subTab: 0,
        settingsSearchActive: false,
        settingsSearchTitle: '',
        screensaverActive: false,
      },
      playback: {
        active: true,
        state: 'playing',
        packageName: 'com.stremio.one',
        appLabel: 'Stremio',
        title: 'Severance S2E1',
        subtitle: '',
        positionMs: 600_000,
        durationMs: 3_000_000,
        canSeek: true,
        canRewind: true,
        canFastForward: true,
        canSkipNext: false,
        canSkipPrev: false,
        isMusic: false,
        isStremio: true,
        isDrm: false,
      },
    };
    const v = resolveDynamicContext(stremioPlaying);
    expect(v.kind).toBe('media_video');
    expect(isStremioPlayback(stremioPlaying.playback, stremioPlaying.tvContext?.foregroundPackage)).toBe(true);

    const spotifyFg: TvLiveState = {
      ...stremioPlaying,
      tvContext: { ...stremioPlaying.tvContext!, foregroundPackage: 'com.spotify.tv.android', appLabel: 'Spotify', category: 'music', isStremio: false },
      playback: { ...stremioPlaying.playback!, packageName: 'com.spotify.tv.android', appLabel: 'Spotify', isMusic: true, isStremio: false },
    };
    expect(resolveDynamicContext(spotifyFg).kind).toBe('media_music');
  });

  it('debounces rapid non-urgent Top-Bar switches by 350ms, allows urgent immediately, and honors Pin lock', () => {
    const debouncer = new DynamicContextDebouncer(350);
    const home = { kind: 'soartv_home' as const, label: 'Home', subLabel: '', urgent: false, showBackgroundMiniPlayer: false };
    const apps = { kind: 'soartv_apps' as const, label: 'Apps', subLabel: '', urgent: false, showBackgroundMiniPlayer: false };
    const settings = { kind: 'soartv_settings' as const, label: 'Settings', subLabel: '', urgent: false, showBackgroundMiniPlayer: false };
    const modal = { kind: 'modal' as const, label: 'Prompt', subLabel: '', urgent: true, showBackgroundMiniPlayer: false };

    expect(debouncer.update(home, 1000).kind).toBe('soartv_home');
    // Quick swipe past Apps -> Settings stays on Home until Settings settles >= 350ms
    expect(debouncer.update(apps, 1100).kind).toBe('soartv_home');
    expect(debouncer.update(settings, 1200).kind).toBe('soartv_home');
    expect(debouncer.update(settings, 1500).kind).toBe('soartv_home');
    expect(debouncer.update(settings, 1560).kind).toBe('soartv_settings');

    // Pinning freezes current view even on urgent contexts
    debouncer.setPinned(true);
    expect(debouncer.update(modal, 1600).kind).toBe('soartv_settings');

    // Unpinning allows urgent transition immediately
    debouncer.setPinned(false);
    expect(debouncer.update(modal, 1650).kind).toBe('modal');
  });

  it('computes conditional Gaming PC wake/unlock visibility and media formatters accurately', () => {
    expect(classifyGamingPcActionMode(true, false)).toBe('hidden');
    expect(classifyGamingPcActionMode(true, true)).toBe('unlock_only');
    expect(classifyGamingPcActionMode(false, false)).toBe('wake_only');
    expect(classifyGamingPcActionMode(false, true)).toBe('wake_and_unlock');

    expect(formatMediaClock(65_000)).toBe('1:05');
    expect(formatMediaClock(3_661_000)).toBe('1:01:01');
    expect(computeProgressPercent(30_000, 120_000)).toBe(25);

    const fixedNow = new Date(2026, 11, 2, 21, 0, 0).getTime();
    expect(formatEndsAtClock(0, 45 * 60_000, fixedNow)).toBe('Ends at 21:45');
    expect(formatEndsAtClock(0, 0, fixedNow)).toBe('');

    expect(mergeSearchHistory(['Severance', 'Stremio'], 'stremio', 5)).toEqual(['stremio', 'Severance']);
    expect(mergeSearchHistory(['Alpha', 'Beta', 'Gamma'], 'Delta', 3)).toEqual(['Delta', 'Alpha', 'Beta']);
    expect(mergeSearchHistory(['Alpha'], 'x', 3)).toEqual(['Alpha']);
  });

  it('tracks SoarTV screens authoritatively when hostAttached=true even if tvContext has stale prior package', () => {
    const staleAfterSettings: TvLiveState = {
      screenOn: true,
      activeScreen: 3, // Gaming screen in SoarTV
      tvContext: {
        foregroundPackage: 'com.android.tv.settings',
        foregroundClass: 'MainSettings',
        appLabel: 'Settings',
        category: 'settings',
        isDrmApp: false,
        isStremio: false,
        hostAttached: true,
        sideShelfOpen: false,
        subTab: 0,
        settingsSearchActive: false,
        settingsSearchTitle: '',
        screensaverActive: false,
      },
    };
    const resolved = resolveDynamicContext(staleAfterSettings, { gaming: true, smarthome: true, reels: false });
    expect(resolved.kind).toBe('soartv_gaming');

    const homeResolved = resolveDynamicContext(
      { ...staleAfterSettings, activeScreen: 1 },
      { gaming: true, smarthome: true, reels: false }
    );
    expect(homeResolved.kind).toBe('soartv_home');
  });

  it('separates Settings items into the exact 3 TV Settings sections with server or fallback grouping', () => {
    const mk = (id: string, title: string): DynamicSettingSearchItem => ({
      id,
      title,
      subtitle: '',
      value: '',
      breadcrumb: 'Settings',
      encodedPath: id,
      rowType: 'nav',
      checked: false,
      icon: 'settings',
    });
    const flatItems = [
      mk('network_internet', 'Network & Internet'),
      mk('display_sound', 'Display & Sound'),
      mk('home_appearance', 'Home & Appearance'),
      mk('gaming_settings', 'Gaming'),
      mk('users', 'Accounts & Profiles'),
      mk('system_settings', 'System'),
    ];
    const sections = groupSettingsIntoSections(flatItems);
    expect(sections.map((s) => s.title)).toEqual(['TV & CONNECTIVITY', 'SOARTV', 'ACCOUNTS & SYSTEM']);
    expect(sections[0].items.map((i) => i.id)).toEqual(['network_internet', 'display_sound']);
    expect(sections[1].items.map((i) => i.id)).toEqual(['home_appearance', 'gaming_settings']);
    expect(sections[2].items.map((i) => i.id)).toEqual(['users', 'system_settings']);
  });
});

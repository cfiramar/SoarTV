import { describe, expect, it } from 'vitest';
import {
  DynamicContextDebouncer,
  classifyGamingPcActionMode,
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
  resolveUnifiedDockTabs,
  resolveUnifiedTabTapDecision,
  shouldDismissSheetSwipe,
  shouldShowOnScreenVolumeSteppers,
  sortGamesByLastPlayed,
} from './DynamicContextResolver';
import {
  DynamicSettingSearchItem,
  TvLiveState,
  resolveBackButtonSide,
  resolveInitialDockTab,
  resolveTabVisibility,
} from './TvRemoteService';

describe('DynamicContextResolver & Startup Tab Rules', () => {
  it('places dynamic as leftmost dock tab while keeping remote default unless opted in', () => {
    const vis = resolveTabVisibility({ gaming: true, smarthome: true, mirror: false });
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
    const resolved = resolveDynamicContext(staleAfterSettings, { gaming: true, smarthome: true, mirror: false });
    expect(resolved.kind).toBe('soartv_gaming');

    const homeResolved = resolveDynamicContext(
      { ...staleAfterSettings, activeScreen: 1 },
      { gaming: true, smarthome: true, mirror: false }
    );
    expect(homeResolved.kind).toBe('soartv_home');
  });

  it('keeps Remote on Gaming screen when Gaming Settings Side-Shelf opens, while Home Side-Shelf opens Favorite Apps Shelf', () => {
    const gamingShelfOpen: TvLiveState = {
      screenOn: true,
      activeScreen: 3, // Gaming screen
      tvContext: {
        foregroundPackage: 'io.soartv',
        foregroundClass: 'HomeActivity',
        appLabel: 'SoarTV',
        category: 'launcher',
        isDrmApp: false,
        isStremio: false,
        hostAttached: true,
        sideShelfOpen: true, // Even if a server/client reports sideShelfOpen=true on Gaming
        gamingShelfOpen: true,
        subTab: 0,
        settingsSearchActive: false,
        settingsSearchTitle: '',
        screensaverActive: false,
      },
    };
    const gamingResolved = resolveDynamicContext(gamingShelfOpen, { gaming: true, smarthome: true, mirror: true });
    expect(gamingResolved.kind).toBe('soartv_gaming');

    const homeShelfOpen: TvLiveState = {
      ...gamingShelfOpen,
      activeScreen: 1, // Home screen
      tvContext: {
        ...gamingShelfOpen.tvContext!,
        sideShelfOpen: true,
        gamingShelfOpen: false,
      },
    };
    const homeResolved = resolveDynamicContext(homeShelfOpen, { gaming: true, smarthome: true, mirror: true });
    expect(homeResolved.kind).toBe('soartv_apps');
    expect(homeResolved.label).toBe('Favorite Apps Shelf');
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

  it('orders unified dock tabs like TV Top-Bar, syncs contexts to tabs, and resolves re-tap root behavior', () => {
    expect(resolveUnifiedDockTabs({ gaming: true, mirror: true, smarthome: true }, 'ADMIN')).toEqual([
      'home',
      'apps',
      'gaming',
      'mirror',
      'smarthome',
      'settings',
    ]);
    expect(resolveUnifiedDockTabs({ gaming: true, mirror: false, smarthome: true }, 'HOUSEHOLD')).toEqual([
      'home',
      'apps',
      'gaming',
      'smarthome',
      'settings',
    ]);
    expect(resolveUnifiedDockTabs({ gaming: false, mirror: false, smarthome: true }, 'GUEST')).toEqual([
      'home',
      'apps',
      'smarthome',
    ]);

    expect(resolveDockTabForDynamicContext('media_video')).toBe('home');
    expect(resolveDockTabForDynamicContext('media_music')).toBe('home');
    expect(resolveDockTabForDynamicContext('soartv_home')).toBe('home');
    expect(resolveDockTabForDynamicContext('soartv_apps')).toBe('apps');
    expect(resolveDockTabForDynamicContext('game_stream')).toBe('gaming');
    expect(resolveDockTabForDynamicContext('mirror_active')).toBe('mirror');
    expect(resolveDockTabForDynamicContext('soartv_mirror')).toBe('mirror');
    expect(resolveDockTabForDynamicContext('soartv_smarthome')).toBe('smarthome');
    expect(resolveDockTabForDynamicContext('soartv_settings')).toBe('settings');
    expect(resolveDockTabForDynamicContext('modal', 'gaming')).toBe('gaming');

    // Live Phone Mirroring context takes urgent priority on mirror_active
    const liveMirror = resolveDynamicContext(
      {
        screenOn: true,
        activeScreen: 4,
        mirrorActive: { active: true, mode: 'screen', deviceName: 'Galaxy S23', platform: 'android' },
      },
      { gaming: true, mirror: true, smarthome: true }
    );
    expect(liveMirror.kind).toBe('mirror_active');
    expect(liveMirror.urgent).toBe(true);
    expect(liveMirror.label).toContain('Galaxy S23');

    // Re-tapping Home while playing a movie sends TV Home + switches to Home root view
    const homeRetap = resolveUnifiedTabTapDecision({
      tappedTab: 'home',
      currentActiveTab: 'home',
      currentContextKind: 'media_video',
      remoteSearchOpen: false,
      gamingStreamHudDismissed: false,
    });
    expect(homeRetap.sendTvKey).toBe('home');
    expect(homeRetap.forceRootView).toBe(true);

    // Re-tapping Gaming during an active PC game stream switches phone to library WITHOUT quitting TV game
    const gamingRetap = resolveUnifiedTabTapDecision({
      tappedTab: 'gaming',
      currentActiveTab: 'gaming',
      currentContextKind: 'game_stream',
      remoteSearchOpen: false,
      gamingStreamHudDismissed: false,
    });
    expect(gamingRetap.sendTvKey).toBeUndefined();
    expect(gamingRetap.dismissGameStreamHudOnly).toBe(true);
    expect(gamingRetap.forceRootView).toBe(true);

    // Tapping same tab while remote Search overlay is open closes Search without interrupting TV
    const closeSearch = resolveUnifiedTabTapDecision({
      tappedTab: 'home',
      currentActiveTab: 'home',
      currentContextKind: 'media_video',
      remoteSearchOpen: true,
      gamingStreamHudDismissed: false,
    });
    expect(closeSearch.closeSearchOverlay).toBe(true);
    expect(closeSearch.sendTvKey).toBeUndefined();

    // Back button side & volume stepper visibility
    expect(resolveBackButtonSide('')).toBe('left');
    expect(resolveBackButtonSide('left')).toBe('left');
    expect(resolveBackButtonSide('right')).toBe('right');
    expect(shouldShowOnScreenVolumeSteppers(true)).toBe(false);
    expect(shouldShowOnScreenVolumeSteppers(false)).toBe(true);
  });

  it('shows media_video immediately when opening any third-party streaming app even before playback starts or while music is paused', () => {
    const live: TvLiveState = {
      screenOn: true,
      activeScreen: 1,
      tvContext: {
        foregroundPackage: 'com.netflix.ninja',
        foregroundClass: 'MainActivity',
        appLabel: 'Netflix',
        category: 'video',
        isDrmApp: true,
        isStremio: false,
        hostAttached: false,
        sideShelfOpen: false,
        subTab: 0,
        settingsSearchActive: false,
        settingsSearchTitle: '',
        screensaverActive: false,
      },
      playback: {
        active: true,
        state: 'paused',
        packageName: 'com.spotify.tv.android',
        appLabel: 'Spotify',
        title: 'Old Song',
        subtitle: '',
        positionMs: 12_000,
        durationMs: 180_000,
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
    const resolved = resolveDynamicContext(live, { gaming: true, smarthome: true, mirror: false });
    expect(resolved.kind).toBe('media_video');
    expect(resolved.urgent).toBe(true);
    expect(resolved.label).toBe('Netflix');
  });

  it('sorts games by lastPlayedAt descending while preserving original order for unplayed games', () => {
    const input = [
      { id: 'never_1', lastPlayedAt: 0 },
      { id: 'old', lastPlayedAt: 1000 },
      { id: 'never_2' },
      { id: 'recent', lastPlayedAt: 9000 },
      { id: 'mid', lastPlayedAt: 4000 },
    ];
    const sorted = sortGamesByLastPlayed(input);
    expect(sorted.map((g) => g.id)).toEqual(['recent', 'mid', 'old', 'never_1', 'never_2']);
    // Does not mutate source array
    expect(input[0].id).toBe('never_1');
  });

  it('resolves contextual thumb action opposite Back across Home, Apps, Gaming, Mirror, Smart Home, and Settings', () => {
    const homeTv = resolveContextualThumbAction({ displayKind: 'soartv_home', homeSubTab: 'tv', showHiddenApps: false });
    expect(homeTv?.id).toBe('toggle_home_subtab');
    expect(homeTv?.label).toBe('Shows');
    expect(homeTv?.icon).toBe('tv');

    const homeMovie = resolveContextualThumbAction({ displayKind: 'soartv_home', homeSubTab: 'movie', showHiddenApps: false });
    expect(homeMovie?.label).toBe('Movies');
    expect(homeMovie?.icon).toBe('film');

    const appsOff = resolveContextualThumbAction({ displayKind: 'soartv_apps', homeSubTab: 'tv', showHiddenApps: false });
    expect(appsOff?.id).toBe('toggle_hidden_apps');
    expect(appsOff?.active).toBe(false);
    expect(appsOff?.icon).toBe('eye');

    const appsOn = resolveContextualThumbAction({ displayKind: 'soartv_apps', homeSubTab: 'tv', showHiddenApps: true });
    expect(appsOn?.active).toBe(true);
    expect(appsOn?.icon).toBe('eye_off');

    expect(resolveContextualThumbAction({ displayKind: 'soartv_gaming', homeSubTab: 'tv', showHiddenApps: false })?.id).toBe('open_gaming_settings');
    expect(resolveContextualThumbAction({ displayKind: 'soartv_mirror', homeSubTab: 'tv', showHiddenApps: false })?.id).toBe('open_mirror_options');
    expect(resolveContextualThumbAction({ displayKind: 'mirror_active', homeSubTab: 'tv', showHiddenApps: false })?.id).toBe('open_mirror_options');
    const smartRoutines = resolveContextualThumbAction({ displayKind: 'soartv_smarthome', homeSubTab: 'tv', showHiddenApps: false });
    expect(smartRoutines?.id).toBe('open_smart_routines');
    expect(smartRoutines?.icon).toBe('clock');
    expect(resolveContextualThumbAction({ displayKind: 'soartv_settings', homeSubTab: 'tv', showHiddenApps: false })).toBeNull();

    const mediaMute = resolveContextualThumbAction({
      displayKind: 'media_video',
      homeSubTab: 'tv',
      showHiddenApps: false,
      muted: false,
    });
    expect(mediaMute?.id).toBe('toggle_mute');
    expect(mediaMute?.icon).toBe('mute');
    expect(mediaMute?.active).toBe(false);

    const mediaUnmute = resolveContextualThumbAction({
      displayKind: 'media_video',
      homeSubTab: 'tv',
      showHiddenApps: false,
      muted: true,
    });
    expect(mediaUnmute?.id).toBe('toggle_mute');
    expect(mediaUnmute?.icon).toBe('unmute');
    expect(mediaUnmute?.active).toBe(true);

    expect(
      resolveContextualThumbAction({ displayKind: 'stremio_streams', homeSubTab: 'tv', showHiddenApps: false })?.id
    ).toBe('toggle_mute');
    expect(
      resolveContextualThumbAction({ displayKind: 'media_music', homeSubTab: 'tv', showHiddenApps: false })?.id
    ).toBe('toggle_mute');
  });

  it('shows Stremio torrent/stream picker before playback starts and switches to media_video once playing', () => {
    const streamsLive: TvLiveState = {
      screenOn: true,
      activeScreen: 1,
      tvContext: {
        foregroundPackage: 'com.stremio.one',
        foregroundClass: 'com.stremio.tv.MainActivity',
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
      stremioUi: {
        mode: 'streams',
        title: 'Only Murders in the Building (2021-)',
        episodeLabel: 'S01E02 - Who Is Tim Kono?',
        streams: [{ index: 0, badge: 'UHD 4K', details: 'HEVC · 1.63 GB', signature: 'sig0', focused: true }],
      },
    };
    const streamsCtx = resolveDynamicContext(streamsLive, { gaming: true, smarthome: true, mirror: false });
    expect(streamsCtx.kind).toBe('stremio_streams');
    expect(streamsCtx.urgent).toBe(true);
    expect(resolveDockTabForDynamicContext('stremio_streams')).toBe('home');

    const playingLive: TvLiveState = {
      ...streamsLive,
      playback: {
        active: true,
        state: 'playing',
        packageName: 'com.stremio.one',
        appLabel: 'Stremio',
        title: 'Only Murders in the Building',
        subtitle: 'Who Is Tim Kono?',
        positionMs: 77_000,
        durationMs: 1_749_000,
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
    const playingCtx = resolveDynamicContext(playingLive, { gaming: true, smarthome: true, mirror: false });
    expect(playingCtx.kind).toBe('media_video');
    expect(playingCtx.label).toBe('Playing · Stremio');

    // While Stremio is opening/loading a show (browse/none mode, no playback yet), route directly to
    // stremio_streams so the remote never flashes a stuck "Browsing Stremio" media-playing screen.
    const stremioLoadingLive: TvLiveState = {
      ...streamsLive,
      stremioUi: { mode: 'browse', title: '', episodeLabel: '', streams: [] },
    };
    const loadingCtx = resolveDynamicContext(stremioLoadingLive, { gaming: true, smarthome: true, mirror: false });
    expect(loadingCtx.kind).toBe('stremio_streams');
    expect(loadingCtx.urgent).toBe(true);

    // Once Stremio enters player UI (even before MediaSession reports playing), switch to media_video.
    const stremioPlayerPreSession: TvLiveState = {
      ...streamsLive,
      stremioUi: { mode: 'player', title: 'Only Murders', episodeLabel: '', streams: [] },
    };
    const playerPreCtx = resolveDynamicContext(stremioPlayerPreSession, { gaming: true, smarthome: true, mirror: false });
    expect(playerPreCtx.kind).toBe('media_video');
  });

  it('stays locked on media_video when vendor overlays (TV Agent Service / droidlogic) fire while Stremio is playing', () => {
    const liveWithVendorOverlay: TvLiveState = {
      screenOn: true,
      activeScreen: 1,
      tvContext: {
        foregroundPackage: 'com.mediatek.tv.agent',
        foregroundClass: '',
        appLabel: 'TV Agent Service',
        category: 'other',
        isDrmApp: false,
        isStremio: false,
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
        title: 'Only Murders in the Building',
        subtitle: 'Who Is Tim Kono?',
        positionMs: 77_000,
        durationMs: 1_749_000,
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
    const resolved = resolveDynamicContext(liveWithVendorOverlay, { gaming: true, smarthome: true, mirror: false });
    expect(resolved.kind).toBe('media_video');
    expect(resolved.label).toBe('Playing · Stremio');
    expect(resolved.subLabel).toBe('Only Murders in the Building');
  });

  it('opens Smart Home strictly on the phone without interrupting TV playback, and closes cleanly on re-tap or return', () => {
    // Tapping Smart Home during video playback opens phone-local Smart Home with NO TV key sent
    const openSmart = resolveUnifiedTabTapDecision({
      tappedTab: 'smarthome',
      currentActiveTab: 'home',
      currentContextKind: 'media_video',
      remoteSearchOpen: false,
      gamingStreamHudDismissed: false,
      phoneLocalSmartHomeOpen: false,
    });
    expect(openSmart.targetTab).toBe('smarthome');
    expect(openSmart.openPhoneLocalSmartHome).toBe(true);
    expect(openSmart.closePhoneLocalSmartHome).toBe(false);
    expect(openSmart.sendTvKey).toBeUndefined();

    // Re-tapping Smart Home while phone-local overlay is open returns to live TV tab without disturbing TV
    const retapSmart = resolveUnifiedTabTapDecision({
      tappedTab: 'smarthome',
      currentActiveTab: 'smarthome',
      currentContextKind: 'media_video',
      remoteSearchOpen: false,
      gamingStreamHudDismissed: false,
      phoneLocalSmartHomeOpen: true,
    });
    expect(retapSmart.targetTab).toBe('home');
    expect(retapSmart.closePhoneLocalSmartHome).toBe(true);
    expect(retapSmart.openPhoneLocalSmartHome).toBe(false);
    expect(retapSmart.sendTvKey).toBeUndefined();

    // Tapping Home while phone-local Smart Home is open during a movie closes overlay WITHOUT kicking TV to Home
    const backToMovie = resolveUnifiedTabTapDecision({
      tappedTab: 'home',
      currentActiveTab: 'smarthome',
      currentContextKind: 'media_video',
      remoteSearchOpen: false,
      gamingStreamHudDismissed: false,
      phoneLocalSmartHomeOpen: true,
    });
    expect(backToMovie.targetTab).toBe('home');
    expect(backToMovie.closePhoneLocalSmartHome).toBe(true);
    expect(backToMovie.sendTvKey).toBeUndefined();

    // Tapping Apps while phone-local Smart Home is open closes overlay AND navigates TV to Apps
    const switchApps = resolveUnifiedTabTapDecision({
      tappedTab: 'apps',
      currentActiveTab: 'smarthome',
      currentContextKind: 'media_video',
      remoteSearchOpen: false,
      gamingStreamHudDismissed: false,
      phoneLocalSmartHomeOpen: true,
    });
    expect(switchApps.targetTab).toBe('apps');
    expect(switchApps.closePhoneLocalSmartHome).toBe(true);
    expect(switchApps.sendTvKey).toBe('apps');
  });

  it('parses and formats subtitle delay tenths without float drift across rapid taps', () => {
    expect(parseSubtitleDelayTenths('')).toBe(0);
    expect(parseSubtitleDelayTenths(null)).toBe(0);
    expect(parseSubtitleDelayTenths('0.0s')).toBe(0);
    expect(parseSubtitleDelayTenths('0.6s')).toBe(6);
    expect(parseSubtitleDelayTenths('+0.3s')).toBe(3);
    expect(parseSubtitleDelayTenths('-1.2s')).toBe(-12);
    expect(parseSubtitleDelayTenths('\u22120.5s')).toBe(-5);
    expect(parseSubtitleDelayTenths('-250ms')).toBe(-3);
    expect(parseSubtitleDelayTenths('100ms')).toBe(1);

    expect(formatSubtitleDelayTenths(0)).toBe('0.0s');
    expect(formatSubtitleDelayTenths(1)).toBe('+0.1s');
    expect(formatSubtitleDelayTenths(3)).toBe('+0.3s');
    expect(formatSubtitleDelayTenths(12)).toBe('+1.2s');
    expect(formatSubtitleDelayTenths(-1)).toBe('-0.1s');
    expect(formatSubtitleDelayTenths(-10)).toBe('-1.0s');

    // Simulate 7 rapid +0.1s taps followed by 2 rapid -0.1s taps starting from 0.0s
    let tenths = parseSubtitleDelayTenths('0.0s');
    for (let i = 0; i < 7; i++) tenths += 1;
    expect(formatSubtitleDelayTenths(tenths)).toBe('+0.7s');
    tenths -= 2;
    expect(formatSubtitleDelayTenths(tenths)).toBe('+0.5s');
  });

  it('evaluates bottom-sheet swipe-down dismiss thresholds for both distance and quick flicks', () => {
    expect(shouldDismissSheetSwipe(-20, 1.0)).toBe(false);
    expect(shouldDismissSheetSwipe(0, 0)).toBe(false);
    expect(shouldDismissSheetSwipe(20, 0.9)).toBe(false);
    expect(shouldDismissSheetSwipe(45, 0.15)).toBe(false);
    expect(shouldDismissSheetSwipe(68, 0.0)).toBe(true);
    expect(shouldDismissSheetSwipe(110, 0.05)).toBe(true);
    expect(shouldDismissSheetSwipe(30, 0.5)).toBe(true);
    expect(shouldDismissSheetSwipe(28, 0.42)).toBe(true);
  });
});

import { defaultSystemConfig } from "@shared/defaults/settings";

/** 原生层返回的曲目信息 */
export interface NativeExternalLyric {
  format: string;
  path: string;
  content: string;
}

export interface MobileQueueItem {
  id: string;
  source: "local" | "ncm" | "qm" | "kg" | "url";
  title: string;
  artist: string;
  album: string;
  duration: number;
  path: string;
  coverUrl: string;
  coverFileName?: string;
  codec?: string;
  sampleRate?: number;
  bitsPerSample?: number;
  folder?: string;
  songId?: string;
  songMid?: string;
  songHash?: string;
}

export interface NativeTrackMeta {
  ok: boolean;
  title?: string;
  artist?: string;
  album?: string;
  duration?: number;
  sampleRate?: number;
  bitsPerSample?: number;
  channels?: number;
  bitrate?: number;
  codec?: string;
  coverUrl?: string;
  source?: string;
  outputSampleRate?: number;
  outputChannels?: number;
  embeddedLyric?: string | null;
  externalLyrics?: NativeExternalLyric[];
  queueItem?: MobileQueueItem;
  qualityInfo?: NativeQualityInfo;
  error?: string;
}

/** 在线平台真实返回音质与降级信息 */
export interface NativeQualityInfo {
  requestedLevel?: string;
  actualLevel?: string;
  bitrate?: number;
  size?: number;
  isTrial?: boolean;
  degraded?: boolean;
  source?: string;
}

/** 原生层推送的实时播放状态 */
export interface NativePlaybackState {
  state: "idle" | "playing" | "paused" | "stopped";
  position: number;
  duration: number;
  volume: number;
  isFinished: boolean;
  speed: number;
  pitch: number;
  equalizerEnabled: boolean;
  normalizationEnabled: boolean;
  fadeDuration?: number;
  fft?: number[];
}

/** 原生缓存目录统计 */
export interface NativeCacheStats {
  coverBytes: number;
  coverFiles: number;
  trackBytes: number;
  trackFiles: number;
  songBytes: number;
  songFiles: number;
  webBytes: number;
  webFiles: number;
  totalBytes: number;
}

/** 在线歌曲缓存配置与播放统计 */
export interface NativeSongCacheConfig {
  enabled: boolean;
  sizeLimitMb: number;
  strategy: "lru" | "playCount" | "fifo";
  songBytes: number;
  songFiles: number;
  lyricBytes?: number;
  lyricCount?: number;
  totalPlays: number;
  uniquePlayedTracks: number;
}

/** 离线下载任务项 */
export interface NativeDownloadItem {
  taskId: string;
  source: string;
  trackId: string;
  title: string;
  artist: string;
  album: string;
  coverUrl: string;
  actualLevel: string;
  bitrate: number;
  filePath: string;
  totalBytes: number;
  downloadedBytes: number;
  status: "queued" | "downloading" | "done" | "failed" | "canceled";
  error: string;
  track?: MobileQueueItem;
  createdAt: number;
}

/** 本地自建歌单摘要 */
export interface NativeLocalPlaylist {
  id: string;
  name: string;
  createdAt: number;
  trackCount: number;
  coverUrl: string;
}

/** 听歌统计页数据 */
export interface NativePlayStatsPage {
  summary: {
    todayListenedMs: number;
    weekListenedMs: number;
    totalListenedMs: number;
    weekPlayCount: number;
    totalPlayCount: number;
    uniqueTracks: number;
    streakDays: number;
  };
  recent: Array<{ track: MobileQueueItem; lastPlayedAt: number; playCount: number }>;
  topTracks: Array<{ track: MobileQueueItem; playCount: number; lastPlayedAt: number }>;
}

/** 原生应用与 Rust 引擎状态信息 */
export interface NativeAppInfo {
  versionName: string;
  versionCode: number;
  rustEngineLoaded: boolean;
  androidVersion: string;
  sdkInt: number;
  deviceModel: string;
  outputSampleRate: number;
  outputChannels: number;
}

export interface NativeQueueState {
  items: MobileQueueItem[];
  currentIndex: number;
  repeatMode: "list" | "one" | "off";
  shuffleMode: "off" | "on";
}

export interface NativeScannedTrack {
  path: string;
  folder: string;
  title: string;
  artist: string;
  album: string;
  track: number;
  duration: number;
  codec: string;
  sampleRate: number;
  bitRate: number;
  channels: number;
  bitsPerSample: number;
  coverFileName?: string;
  fileSize: number;
  mtime: number;
}

export interface NativeHttpResult {
  ok: boolean;
  status: number;
  body?: string;
  finalUrl?: string;
  error?: string;
}

export interface SPlayerAndroidBridge {
  getInitialState(): string;
  hasAudioPermission(): boolean;
  requestAudioPermission(): void;
  scanLocalMusic(): void;
  setQueue(itemsJson: string, startIndex: number, autoPlay: boolean): void;
  appendQueueItem(itemJson: string): void;
  playQueueIndex(index: number): void;
  removeQueueIndex(index: number): void;
  clearQueue(): void;
  setRepeatMode(mode: string): void;
  setShuffleMode(mode: string): void;
  next(): void;
  prev(): void;
  play(): void;
  pause(): void;
  stop(): void;
  seek(positionMs: number): void;
  loadUrl(url: string): void;
  pickAudio(): void;
  pickLyric(): void;
  setVolume(volume: number): void;
  setEqualizerEnabled(enabled: boolean): void;
  setEqualizerBands(bandsJson: string): void;
  setSpeed(speed: number): void;
  setPitch(semitones: number): void;
  setNormalizationEnabled(enabled: boolean): void;
  setFftEnabled(enabled: boolean): void;
  httpRequestAsync(
    reqId: string,
    url: string,
    method: string,
    headersJson: string,
    body: string,
  ): void;
  decryptQrc(hexStr: string): string;
  decryptKrc(base64Str: string): string;
  openNcmLogin(): void;
  setNcmCookie(cookie: string): void;
  getNcmCookie(): string;
  logoutNcm(): void;
  setNcmQuality(level: string, reloadCurrent: boolean): void;
  getNcmQuality(): string;
  setNcmAllowFallback(enabled: boolean): void;
  getNcmAllowFallback(): boolean;
  setNcmAllowTrial(enabled: boolean): void;
  getNcmAllowTrial(): boolean;
  setFadeConfig(enabled: boolean, durationMs: number): void;
  setPauseOnDeviceSwitch(enabled: boolean): void;
  setRememberLastTrack(enabled: boolean): void;
  setDuckOnFocusLoss(enabled: boolean): void;
  getSongCacheConfig(): string;
  setSongCacheConfig(enabled: boolean, sizeLimitMb: number, strategy: string): string;
  getPlayStats(limit: number): string;
  getLyricCache(trackKey: string): string;
  saveLyricCache(
    trackKey: string,
    format: string,
    label: string,
    content: string,
    trans: string,
    roma: string,
  ): void;
  isLocalFavorite(trackKey: string): boolean;
  toggleLocalFavorite(itemJson: string): boolean;
  getLocalFavorites(): string;
  createLocalPlaylist(name: string): string;
  deleteLocalPlaylist(playlistId: string): void;
  getLocalPlaylists(): string;
  addTrackToLocalPlaylist(playlistId: string, itemJson: string): void;
  removeTrackFromLocalPlaylist(playlistId: string, trackKey: string): void;
  getLocalPlaylistTracks(playlistId: string): string;
  enqueueDownload(itemJson: string): void;
  cancelDownload(taskId: string): void;
  deleteDownload(taskId: string): void;
  getDownloads(): string;
  getCacheStats(): string;
  clearCache(target: string): string;
  getAppInfo(): string;
  hapticFeedback(kind: string): void;
}

declare global {
  interface Window {
    SPlayerAndroid?: SPlayerAndroidBridge;
    __SPLAYER_SAFE_AREA__?: (topPx: number, bottomPx: number) => void;
    __SPLAYER_TRACK__?: (payload: NativeTrackMeta) => void;
    __SPLAYER_QUEUE__?: (payload: NativeQueueState) => void;
    __SPLAYER_LIBRARY__?: (payload: { ok: boolean; tracks?: NativeScannedTrack[] }) => void;
    __SPLAYER_PERMISSION__?: (granted: boolean) => void;
    __SPLAYER_LYRIC__?: (content: string, fileName: string) => void;
    __SPLAYER_ERROR__?: (message: string) => void;
    __SPLAYER_STATE__?: (payload: NativePlaybackState) => void;
    __SPLAYER_HTTP_RESULT__?: (reqId: string, payload: NativeHttpResult) => void;
    __SPLAYER_NCM_AUTH__?: (cookie: string) => void;
    __SPLAYER_LIKE_TOGGLED__?: (item: MobileQueueItem, liked: boolean) => void;
    __SPLAYER_DOWNLOADS__?: (list: NativeDownloadItem[]) => void;
    __SPLAYER_NATIVE_SETTINGS__?: (payload: {
      fadeEnabled?: boolean;
      fadeDuration?: number;
      pauseOnDeviceSwitch?: boolean;
      rememberLastTrack?: boolean;
      duckOnFocusLoss?: boolean;
      songCache?: NativeSongCacheConfig;
      appInfo?: NativeAppInfo;
    }) => void;
    __SPLAYER_BACK__?: () => boolean;
  }
}

const noopUnsub = () => () => {};

/** 获取 Android 原生桥接对象 */
export const getAndroidBridge = (): SPlayerAndroidBridge | null => window.SPlayerAndroid ?? null;

let httpReqCounter = 0;
const pendingHttp = new Map<string, (res: NativeHttpResult) => void>();

/** 确保全局 HTTP 回调只注册一次 */
const ensureHttpDispatcher = (): void => {
  window.__SPLAYER_HTTP_RESULT__ = (reqId: string, payload: NativeHttpResult) => {
    const resolve = pendingHttp.get(reqId);
    if (resolve) {
      pendingHttp.delete(reqId);
      resolve(payload);
    }
  };
};

/**
 * 通过 Android 原生 HTTP 发起请求，绕过 WebView CORS
 */
export const nativeHttp = (
  url: string,
  options: { method?: "GET" | "POST"; headers?: Record<string, string>; body?: string } = {},
): Promise<NativeHttpResult> => {
  const bridge = getAndroidBridge();
  if (!bridge) {
    return fetch(url, {
      method: options.method ?? "GET",
      headers: options.headers,
      body: options.body,
    })
      .then(async (res) => ({
        ok: res.ok,
        status: res.status,
        body: await res.text(),
      }))
      .catch((err) => ({ ok: false, status: 0, error: String(err) }));
  }

  ensureHttpDispatcher();
  const reqId = `req_${Date.now()}_${++httpReqCounter}`;
  return new Promise<NativeHttpResult>((resolve) => {
    const timer = setTimeout(() => {
      if (pendingHttp.delete(reqId)) {
        resolve({ ok: false, status: 0, error: "请求超时" });
      }
    }, 12000);
    pendingHttp.set(reqId, (res) => {
      clearTimeout(timer);
      resolve(res);
    });
    bridge.httpRequestAsync(
      reqId,
      url,
      options.method ?? "GET",
      options.headers ? JSON.stringify(options.headers) : "",
      options.body ?? "",
    );
  });
};

/**
 * 安装最小 window.api 兼容层，使原版 Pinia stores 与 AMLL 组件无需修改即可在 Android WebView 中运行
 */
export const installAndroidApiShim = (): void => {
  if ("api" in window && window.api) return;

  const fallbackConfig = structuredClone(defaultSystemConfig);

  const shim = {
    config: {
      getAll: async () => fallbackConfig,
      set: async () => fallbackConfig,
      reset: async () => fallbackConfig,
      replaceAll: async () => fallbackConfig,
    },
    desktopLyric: {
      onConfigChange: noopUnsub,
    },
    dynamicIsland: {
      onConfigChange: noopUnsub,
    },
    window: {
      onDesktopLyricVisibilityChange: noopUnsub,
      onDynamicIslandVisibilityChange: noopUnsub,
      onTaskbarLyricVisibilityChange: noopUnsub,
      isDesktopLyricOpen: async () => false,
      isDynamicIslandOpen: async () => false,
      isTaskbarLyricOpen: async () => false,
    },
    nowPlaying: {
      update: () => {},
    },
    player: {
      setFftEnabled: (enabled: boolean) => {
        getAndroidBridge()?.setFftEnabled(enabled);
      },
    },
    system: {
      setLocale: () => {},
    },
  };

  Object.defineProperty(window, "api", {
    value: shim,
    writable: true,
    configurable: true,
  });
};

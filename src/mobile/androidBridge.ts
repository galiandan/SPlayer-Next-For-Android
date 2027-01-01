import { defaultSystemConfig } from "@shared/defaults/settings";

/** 原生层返回的曲目信息 */
export interface NativeExternalLyric {
  format: string;
  path: string;
  content: string;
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
  outputSampleRate?: number;
  outputChannels?: number;
  embeddedLyric?: string | null;
  externalLyrics?: NativeExternalLyric[];
  error?: string;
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
  fft?: number[];
}

export interface SPlayerAndroidBridge {
  getInitialState(): string;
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
}

declare global {
  interface Window {
    SPlayerAndroid?: SPlayerAndroidBridge;
    __SPLAYER_SAFE_AREA__?: (topPx: number, bottomPx: number) => void;
    __SPLAYER_TRACK__?: (payload: NativeTrackMeta) => void;
    __SPLAYER_LYRIC__?: (content: string, fileName: string) => void;
    __SPLAYER_ERROR__?: (message: string) => void;
    __SPLAYER_STATE__?: (payload: NativePlaybackState) => void;
  }
}

const noopUnsub = () => () => {};

/** 获取 Android 原生桥接对象 */
export const getAndroidBridge = (): SPlayerAndroidBridge | null => window.SPlayerAndroid ?? null;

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

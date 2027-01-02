import type { PlayerBgRenderer } from "@/types/settings";
import type { OnlinePlatform } from "./platformApi";

export type PowerMode = "eco" | "balanced" | "vivid";
export type SongListStyle = "comfortable" | "compact";
export type PlayBehavior = "current" | "all";
export type TimeDisplayFormat = "remaining" | "duration";
export type LyricSourcePref = "auto" | OnlinePlatform | "self";
export type SettingsSection =
  "home" | "appearance" | "player" | "lyric" | "platform" | "storage" | "about";

/**
 * 移动端持久化偏好（对齐 SPlayer-Next 原版设置字段，本地存储于 localStorage）
 */
export interface MobilePrefs {
  powerMode: PowerMode;
  bgEngine: PlayerBgRenderer;
  showSpectrum: boolean;
  reduceMotion: boolean;
  hapticEnabled: boolean;
  dynamicTheme: boolean;
  amoledBlack: boolean;
  songListStyle: SongListStyle;
  timeFormat: TimeDisplayFormat;
  searchPlayBehavior: PlayBehavior;
  songListPlayBehavior: PlayBehavior;
  showTranslation: boolean;
  showRomanization: boolean;
  showRuby: boolean;
  enableLyricBlur: boolean;
  lyricBlurMaxPx: number;
  lyricBlurCurve: number;
  cjkTransform: "none" | "s2t" | "t2s";
  hidePassedLines: boolean;
  bgAlwaysBelow: boolean;
  useAMSpring: boolean;
  alignPosition: number;
  wordFadeWidth: number;
  lyricReturnDelayMs: number;
  autoMatchLyric: boolean;
  lyricSourcePreference: LyricSourcePref;
  amllCleanUnintentionalOverlaps: boolean;
  amllTryAdvanceStartTime: boolean;
  amllSyncMainAndBackgroundLines: boolean;
  amllNormalizeSpaces: boolean;
  amllResetLineTimestamps: boolean;
  minDurationMs: number;
}

export const MOBILE_PREFS_KEY = "splayer_mobile_prefs_v1";
const LEGACY_POWER_KEY = "splayer_mobile_power_mode";

export const createDefaultMobilePrefs = (): MobilePrefs => ({
  powerMode: "eco",
  bgEngine: "mesh",
  showSpectrum: false,
  reduceMotion: false,
  hapticEnabled: true,
  dynamicTheme: true,
  amoledBlack: false,
  songListStyle: "comfortable",
  timeFormat: "remaining",
  searchPlayBehavior: "current",
  songListPlayBehavior: "all",
  showTranslation: true,
  showRomanization: true,
  showRuby: true,
  enableLyricBlur: false,
  lyricBlurMaxPx: 2.0,
  lyricBlurCurve: 1.2,
  cjkTransform: "none",
  hidePassedLines: false,
  bgAlwaysBelow: false,
  useAMSpring: true,
  alignPosition: 0.34,
  wordFadeWidth: 0.5,
  lyricReturnDelayMs: 3500,
  autoMatchLyric: true,
  lyricSourcePreference: "auto",
  amllCleanUnintentionalOverlaps: true,
  amllTryAdvanceStartTime: true,
  amllSyncMainAndBackgroundLines: true,
  amllNormalizeSpaces: true,
  amllResetLineTimestamps: true,
  minDurationMs: 0,
});

/** 读取并合并移动端持久化偏好，兼容旧版 powerMode 键名 */
export const loadMobilePrefs = (): MobilePrefs => {
  const defaults = createDefaultMobilePrefs();
  try {
    const raw = localStorage.getItem(MOBILE_PREFS_KEY);
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<MobilePrefs>;
      return { ...defaults, ...parsed };
    }
    const legacyPower = localStorage.getItem(LEGACY_POWER_KEY);
    if (legacyPower === "eco" || legacyPower === "balanced" || legacyPower === "vivid") {
      defaults.powerMode = legacyPower;
      defaults.showSpectrum = legacyPower === "vivid";
      defaults.enableLyricBlur = legacyPower === "vivid";
    }
  } catch {
    // 存储异常时回退默认值
  }
  return defaults;
};

/** 持久化移动端偏好 */
export const saveMobilePrefs = (prefs: MobilePrefs): void => {
  try {
    localStorage.setItem(MOBILE_PREFS_KEY, JSON.stringify(prefs));
  } catch {
    // 忽略存储超限
  }
};

/** 格式化字节数为人类可读字符串 */
export const formatBytes = (bytes: number): string => {
  if (!bytes || bytes <= 0) return "0 B";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
  return `${(bytes / 1024 / 1024 / 1024).toFixed(2)} GB`;
};

export const SHORT_AUDIO_OPTIONS: Array<{ value: number; label: string }> = [
  { value: 0, label: "关闭" },
  { value: 15000, label: "15 秒" },
  { value: 30000, label: "30 秒" },
  { value: 60000, label: "60 秒" },
  { value: 90000, label: "90 秒" },
  { value: 120000, label: "120 秒" },
];

export const LYRIC_RETURN_OPTIONS: Array<{ value: number; label: string }> = [
  { value: 2000, label: "2 秒" },
  { value: 3500, label: "3.5 秒" },
  { value: 5000, label: "5 秒" },
  { value: 0, label: "不自动回弹" },
];

export const LYRIC_SOURCE_OPTIONS: Array<{ value: LyricSourcePref; label: string }> = [
  { value: "auto", label: "自动" },
  { value: "ncm", label: "NCM" },
  { value: "qm", label: "QM" },
  { value: "kg", label: "KG" },
  { value: "self", label: "仅本地" },
];

export const CACHE_SIZE_LIMIT_OPTIONS: Array<{ value: number; label: string }> = [
  { value: 256, label: "256 MB" },
  { value: 512, label: "512 MB" },
  { value: 1024, label: "1 GB" },
  { value: 2048, label: "2 GB" },
  { value: 5120, label: "5 GB" },
  { value: 10240, label: "10 GB" },
  { value: 0, label: "不限" },
];

export const CACHE_STRATEGY_OPTIONS: Array<{
  value: "lru" | "playCount" | "fifo";
  label: string;
  desc: string;
}> = [
  { value: "lru", label: "最近播放", desc: "优先保留最近听过的歌曲，超限时先淘汰最久未播" },
  {
    value: "playCount",
    label: "播放次数",
    desc: "复用上游 play_history 统计，优先保留播放次数最多的歌曲",
  },
  { value: "fifo", label: "缓存时间", desc: "优先保留最新缓存的歌曲，超限时先淘汰最早写入" },
];

<script setup lang="ts">
import type { LyricFormat, LyricLine } from "lyric-kit";
import { detectFormat, hasWordTiming, parseLyric } from "lyric-kit";
import AMLLLyrics from "@/components/player/Lyrics/AMLLLyrics.vue";
import BackgroundRender from "@/components/player/FullPlayer/background/BackgroundRender.vue";
import { useSettingsStore } from "@/stores/settings";
import {
  getCurrentTime,
  setCurrentTime,
  setDuration,
  setFftFrame,
  setPlaying,
  setSeeking,
  setSpeed as syncPlaybackSpeed,
} from "@/services/playback";
import type { PlayerBgRenderer } from "@/types/settings";
import {
  getAndroidBridge,
  type MobileQueueItem,
  type NativeAppInfo,
  type NativeCacheStats,
  type NativeDownloadItem,
  type NativeLocalPlaylist,
  type NativePlaybackState,
  type NativePlayStatsPage,
  type NativeQualityInfo,
  type NativeQueueState,
  type NativeScannedTrack,
  type NativeSongCacheConfig,
  type NativeTrackMeta,
} from "./androidBridge";
import {
  fetchNcmAccount,
  fetchNcmDailySongs,
  fetchNcmLikeIds,
  fetchNcmPlaylists,
  fetchNcmPlaylistTracks,
  fetchNcmUserPlaylists,
  fetchOnlineLyric,
  matchBestOnlineLyric,
  searchLyricCandidates,
  searchOnline,
  setNcmLike,
  updateNcmPlaylistTrack,
  type LyricCandidate,
  type NcmProfile,
  type NcmUserPlaylist,
  type OnlinePlatform,
  type OnlinePlaylist,
} from "./platformApi";
import "./motion.css";
import { convertLyricLinesCjk } from "./cjkConvert";
import MobileDownloadsView from "./MobileDownloadsView.vue";
import MobileIcon from "./MobileIcon.vue";
import MobileSettings from "./MobileSettings.vue";
import MobileStatsView from "./MobileStatsView.vue";
import {
  createDefaultMobilePrefs,
  formatBytes,
  loadMobilePrefs,
  saveMobilePrefs,
  type MobilePrefs,
  type PowerMode,
  type SettingsSection,
} from "./mobileSettings";

type TabKey = "library" | "discover" | "search" | "account";
type LibraryView = "songs" | "albums" | "artists" | "folders";
type DrawerKind =
  | "none"
  | "queue"
  | "dsp"
  | "lyric"
  | "url"
  | "more"
  | "cookie"
  | "quality"
  | "addToPlaylist";

const NCM_QUALITY_OPTIONS: Array<{ key: string; label: string; desc: string }> = [
  { key: "standard", label: "标准", desc: "128 kbps · 省流量" },
  { key: "exhigh", label: "极高", desc: "320 kbps · 均衡" },
  { key: "lossless", label: "无损 FLAC", desc: "CD 级音质" },
  { key: "hires", label: "Hi-Res", desc: "高解析度无损" },
  { key: "jyeffect", label: "高清环绕", desc: "空间环绕声" },
  { key: "jymaster", label: "超清母带", desc: "最高母带级音质" },
];

const LIBRARY_CACHE_KEY = "splayer_mobile_library_v1";

const BROWSE_CATEGORIES: Array<{ label: string; keyword: string; gradient: string }> = [
  { label: "华语流行", keyword: "华语流行", gradient: "linear-gradient(135deg, #fa2d48 0%, #9b1634 100%)" },
  { label: "欧美热歌", keyword: "欧美流行", gradient: "linear-gradient(135deg, #5856d6 0%, #242168 100%)" },
  { label: "日韩精选", keyword: "J-POP", gradient: "linear-gradient(135deg, #ff6b6b 0%, #c43d6b 100%)" },
  { label: "轻音乐", keyword: "纯音乐 轻音乐", gradient: "linear-gradient(135deg, #32ade6 0%, #155389 100%)" },
  { label: "摇滚现场", keyword: "摇滚", gradient: "linear-gradient(135deg, #ff9500 0%, #a43700 100%)" },
  { label: "电子舞曲", keyword: "电子音乐", gradient: "linear-gradient(135deg, #30d158 0%, #0d6931 100%)" },
  { label: "治愈民谣", keyword: "民谣", gradient: "linear-gradient(135deg, #bf5af2 0%, #582089 100%)" },
  { label: "ACG 原声", keyword: "动漫原声", gradient: "linear-gradient(135deg, #ff375f 0%, #5e24b2 100%)" },
];

const settings = useSettingsStore();

// 安全区（由 Android WindowInsets 注入，单位 CSS dp）
const safeTop = ref(0);
const safeBottom = ref(0);

// 顶层导航与全屏播放器状态
const activeTab = ref<TabKey>("library");
const playerExpanded = ref(false);
const playerCenterMode = ref<"lyric" | "cover">("cover");
const activeDrawer = ref<DrawerKind>("none");

// 权限与本地曲库（复用 Rust scanner.rs）
const hasAudioPermission = ref(false);
const scanning = ref(false);
const librarySubOpen = ref(false);
const libraryView = ref<LibraryView>("songs");
const libraryTracks = shallowRef<MobileQueueItem[]>([]);
const selectedGroupKey = ref<string | null>(null);
const selectedGroupTitle = ref("");
const selectedGroupSubtitle = ref("");
const selectedGroupCover = ref("");

// 发现页（NCM 推荐歌单）
const playlists = shallowRef<OnlinePlaylist[]>([]);
const loadingPlaylists = ref(false);
const activePlaylist = ref<OnlinePlaylist | null>(null);
const activePlaylistTracks = shallowRef<MobileQueueItem[]>([]);
const loadingPlaylistTracks = ref(false);

// 搜索页（NCM / QM / KG）
const searchQuery = ref("");
const searchPlatform = ref<"all" | OnlinePlatform>("all");
const searchResults = shallowRef<MobileQueueItem[]>([]);
const searching = ref(false);
const hasSearched = ref(false);

// 播放队列与当前播放状态
const queueItems = shallowRef<MobileQueueItem[]>([]);
const currentIndex = ref(-1);
const repeatMode = ref<"list" | "one" | "off">("list");
const shuffleMode = ref<"off" | "on">("off");

const title = ref("未在播放");
const artist = ref("从资料库或搜索选择一首歌");
const rawArtist = ref("");
const album = ref("");
const coverUrl = ref("");
const currentSource = ref<string>("");
const formatBadge = ref("");
const errorText = ref("");
const toastText = ref("");
const loadingTrack = ref(false);
let toastTimer: ReturnType<typeof setTimeout> | null = null;

const playerState = ref<"idle" | "playing" | "paused" | "stopped">("idle");
const positionMs = ref(0);
const durationMs = ref(0);
const isSeekingUi = ref(false);
const seekPreviewMs = ref(0);

// 移动端持久化偏好（对齐 SPlayer-Next 原版设置）
const mobilePrefs = ref<MobilePrefs>(loadMobilePrefs());
const syncPrefsToSettingsStore = (): void => {
  const p = mobilePrefs.value;
  settings.lyric.useAMSpring = p.useAMSpring;
  settings.lyric.amllCleanUnintentionalOverlaps = p.amllCleanUnintentionalOverlaps;
  settings.lyric.amllTryAdvanceStartTime = p.amllTryAdvanceStartTime;
  settings.lyric.amllSyncMainAndBackgroundLines = p.amllSyncMainAndBackgroundLines;
  settings.lyric.amllNormalizeSpaces = p.amllNormalizeSpaces;
  settings.lyric.amllResetLineTimestamps = p.amllResetLineTimestamps;
};
syncPrefsToSettingsStore();

// 原生轻量触感震动反馈
const triggerHaptic = (kind: "tick" | "tap" | "confirm" = "tick"): void => {
  if (!mobilePrefs.value.hapticEnabled) return;
  getAndroidBridge()?.hapticFeedback(kind);
};

// 红心点亮弹出动画类
const heartAnimClass = ref("");
let heartAnimTimer: ReturnType<typeof setTimeout> | null = null;
const pulseHeartAnim = (liked: boolean): void => {
  heartAnimClass.value = "";
  if (heartAnimTimer) clearTimeout(heartAnimTimer);
  void nextTick(() => {
    heartAnimClass.value = liked ? "am-heart-anim-like" : "am-heart-anim-unlike";
    heartAnimTimer = setTimeout(() => {
      heartAnimClass.value = "";
      heartAnimTimer = null;
    }, 280);
  });
};

// Tab 切换（附带轻量触感震动）
const switchTab = (tab: TabKey): void => {
  if (activeTab.value === tab) return;
  triggerHaptic("tick");
  activeTab.value = tab;
  if (viewportRef.value) viewportRef.value.scrollTop = 0;
};

// 二级页 Push/Pop 动画方向追踪与离开页滚动冻结
const viewportRef = ref<HTMLElement | null>(null);
const libNavDir = ref<"am-push" | "am-pop">("am-push");
const discoverNavDir = ref<"am-push" | "am-pop">("am-push");
const accountNavDir = ref<"am-push" | "am-pop">("am-push");

const onBeforeNavLeave = (el: Element): void => {
  const vp = viewportRef.value;
  if (vp && vp.scrollTop > 0) {
    (el as HTMLElement).style.top = `${-vp.scrollTop}px`;
    vp.scrollTop = 0;
  }
};

const onAfterNavLeave = (el: Element): void => {
  (el as HTMLElement).style.top = "";
};

const libViewKey = computed(() =>
  librarySubOpen.value && selectedGroupKey.value
    ? `group:${selectedGroupKey.value}`
    : librarySubOpen.value
      ? `sub:${libraryView.value}`
      : "root",
);
const libDepth = computed(() =>
  librarySubOpen.value && selectedGroupKey.value ? 2 : librarySubOpen.value ? 1 : 0,
);
watch(libDepth, (next, prev) => {
  libNavDir.value = next >= prev ? "am-push" : "am-pop";
});

watch(activePlaylist, (next, prev) => {
  discoverNavDir.value = next && !prev ? "am-push" : "am-pop";
});

const powerMode = computed<PowerMode>({
  get: () => mobilePrefs.value.powerMode,
  set: (v) => {
    mobilePrefs.value.powerMode = v;
    saveMobilePrefs(mobilePrefs.value);
  },
});
const showSpectrum = computed<boolean>({
  get: () => mobilePrefs.value.showSpectrum,
  set: (v) => {
    mobilePrefs.value.showSpectrum = v;
    saveMobilePrefs(mobilePrefs.value);
  },
});
const bgEngine = computed<PlayerBgRenderer>({
  get: () => mobilePrefs.value.bgEngine,
  set: (v) => {
    mobilePrefs.value.bgEngine = v;
    saveMobilePrefs(mobilePrefs.value);
  },
});

const useWebglBg = computed(() => powerMode.value !== "eco" && playerExpanded.value);
const bgFps = computed(() => (powerMode.value === "vivid" ? 30 : 12));
const bgScale = computed(() => (powerMode.value === "vivid" ? 0.45 : 0.28));

// 歌词状态与回滚快照
interface LyricSnapshot {
  lines: LyricLine[];
  sourceLabel: string;
}
const amllRef = ref<InstanceType<typeof AMLLLyrics> | null>(null);
const lyricLines = shallowRef<LyricLine[]>([]);
const lyricSourceLabel = ref("");
const matchingLyric = ref(false);
const showTranslation = computed<boolean>({
  get: () => mobilePrefs.value.showTranslation,
  set: (v) => {
    mobilePrefs.value.showTranslation = v;
    saveMobilePrefs(mobilePrefs.value);
  },
});
const showRomanization = computed<boolean>({
  get: () => mobilePrefs.value.showRomanization,
  set: (v) => {
    mobilePrefs.value.showRomanization = v;
    saveMobilePrefs(mobilePrefs.value);
  },
});
const enableLyricBlur = computed<boolean>({
  get: () => mobilePrefs.value.enableLyricBlur,
  set: (v) => {
    mobilePrefs.value.enableLyricBlur = v;
    saveMobilePrefs(mobilePrefs.value);
  },
});

// 拦截 AMLL 实例的 resolveBlurLevel，在不修改桌面组件的前提下实时调节模糊强度与过渡曲线
type AmllBlurInternal = {
  resolveBlurLevel?: (
    index: number,
    isFocused: boolean,
    isInViewport: boolean,
    snapshot: unknown,
  ) => number;
  calcLayout?: (reason: string) => void;
  __splayerOrigResolveBlur?: (
    index: number,
    isFocused: boolean,
    isInViewport: boolean,
    snapshot: unknown,
  ) => number;
};

const syncAmllBlurParams = (): void => {
  const player = amllRef.value?.lyricPlayer as unknown as AmllBlurInternal | undefined;
  if (!player || typeof player.resolveBlurLevel !== "function") return;
  if (!player.__splayerOrigResolveBlur) {
    player.__splayerOrigResolveBlur = player.resolveBlurLevel.bind(player);
    player.resolveBlurLevel = (index, isFocused, isInViewport, snapshot) => {
      const base = player.__splayerOrigResolveBlur?.(index, isFocused, isInViewport, snapshot) ?? 0;
      if (base <= 0) return 0;
      const maxBlur = Math.max(0, Math.min(5, mobilePrefs.value.lyricBlurMaxPx));
      if (maxBlur <= 0.01) return 0;
      const curve = Math.max(0.5, Math.min(2.5, mobilePrefs.value.lyricBlurCurve));
      return maxBlur * Math.pow(Math.min(5, base) / 5, curve);
    };
  }
  player.calcLayout?.("config-change");
};

watch(
  () => [
    amllRef.value?.lyricPlayer,
    mobilePrefs.value.enableLyricBlur,
    mobilePrefs.value.lyricBlurMaxPx,
    mobilePrefs.value.lyricBlurCurve,
  ],
  () => {
    void nextTick(() => syncAmllBlurParams());
  },
  { immediate: true },
);
const originalLyricSnapshot = ref<LyricSnapshot | null>(null);
const lyricRollbackStack = ref<LyricSnapshot[]>([]);
const lyricSearchQuery = ref("");
const lyricCandidates = shallowRef<LyricCandidate[]>([]);
const searchingLyricCandidates = ref(false);
const applyingCandidateId = ref("");
const canRollbackLyric = computed(() => lyricRollbackStack.value.length > 0);
const canRestoreOriginalLyric = computed(
  () =>
    originalLyricSnapshot.value !== null &&
    (lyricRollbackStack.value.length > 0 ||
      originalLyricSnapshot.value.sourceLabel !== lyricSourceLabel.value),
);
let lastLyricTrackKey = "";

// 设置子页面、原生播放策略与 NCM 账号状态
const showSettingsPage = ref(false);
const settingsSection = ref<SettingsSection>("home");
const fadeEnabled = ref(true);
const fadeDurationMs = ref(60);
const pauseOnDeviceSwitch = ref(true);
const rememberLastTrack = ref(true);
const duckOnFocusLoss = ref(true);
const ncmLoggedIn = ref(false);
const ncmQuality = ref("lossless");
const ncmAllowFallback = ref(true);
const ncmAllowTrial = ref(true);
const songCacheConfig = ref<NativeSongCacheConfig>({
  enabled: false,
  sizeLimitMb: 1024,
  strategy: "lru",
  songBytes: 0,
  songFiles: 0,
  totalPlays: 0,
  uniquePlayedTracks: 0,
});
const cacheStats = ref<NativeCacheStats>({
  coverBytes: 0,
  coverFiles: 0,
  trackBytes: 0,
  trackFiles: 0,
  songBytes: 0,
  songFiles: 0,
  webBytes: 0,
  webFiles: 0,
  totalBytes: 0,
});
const appInfo = ref<NativeAppInfo | null>(null);
const currentQualityInfo = ref<NativeQualityInfo | null>(null);
const ncmLevelLabel = (key?: string): string => {
  if (!key) return "未知档位";
  const matched = NCM_QUALITY_OPTIONS.find((q) => q.key === key.toLowerCase());
  if (matched) return matched.label;
  if (key === "sky") return "沉浸环绕";
  if (key === "vivid") return "臻音全景";
  return key;
};
const formatBitrateKbps = (br?: number): string =>
  br && br > 0 ? `${Math.round(br / 1000)} kbps` : "";
const formatFileSizeMB = (bytes?: number): string =>
  bytes && bytes > 0 ? `${(bytes / 1024 / 1024).toFixed(1)} MB` : "";
const ncmQualityLabel = computed(() => ncmLevelLabel(ncmQuality.value));
const ncmActualQualityText = computed(() => {
  const qi = currentQualityInfo.value;
  if (currentSource.value !== "ncm" || !qi?.actualLevel) return "";
  const label = ncmLevelLabel(qi.actualLevel);
  if (qi.isTrial) return `${label}（试听）`;
  if (qi.degraded) return `${label}（已降级）`;
  return label;
});
const ncmProfile = ref<NcmProfile | null>(null);
const ncmPlaylists = shallowRef<NcmUserPlaylist[]>([]);
const loadingAccount = ref(false);
const cookieInput = ref("");
const accountPlaylist = ref<{
  id: string;
  name: string;
  subtitle: string;
  coverUrl: string;
  isDaily?: boolean;
} | null>(null);
const accountPlaylistTracks = shallowRef<MobileQueueItem[]>([]);
const loadingAccountTracks = ref(false);

const likedPlaylist = computed(() => {
  const uid = ncmProfile.value?.userId;
  if (!uid) return ncmPlaylists.value[0] ?? null;
  return ncmPlaylists.value.find((p) => !p.subscribed && p.creatorId === uid) ?? ncmPlaylists.value[0] ?? null;
});
const createdPlaylists = computed(() => {
  const uid = ncmProfile.value?.userId;
  const likedId = likedPlaylist.value?.id;
  return ncmPlaylists.value.filter((p) => !p.subscribed && p.creatorId === uid && p.id !== likedId);
});
const subscribedPlaylists = computed(() =>
  ncmPlaylists.value.filter((p) => p.subscribed || p.creatorId !== ncmProfile.value?.userId),
);

// 繁简转换后的歌词行
const displayLyricLines = computed(() =>
  convertLyricLinesCjk(lyricLines.value, mobilePrefs.value.cjkTransform),
);

// 逐曲歌词时间轴偏移微调（持久化于 localStorage）
const LYRIC_OFFSET_KEY = "splayer_lyric_offsets_v1";
const lyricOffsetMs = ref(0);
let currentStableTrackKey = "";
const readAllLyricOffsets = (): Record<string, number> => {
  try {
    const raw = localStorage.getItem(LYRIC_OFFSET_KEY);
    return raw ? (JSON.parse(raw) as Record<string, number>) : {};
  } catch {
    return {};
  }
};
const loadLyricOffset = (key: string): void => {
  if (!key) {
    lyricOffsetMs.value = 0;
    return;
  }
  const map = readAllLyricOffsets();
  const saved = map[key];
  lyricOffsetMs.value = typeof saved === "number" && Number.isFinite(saved) ? saved : 0;
};
const saveLyricOffset = (key: string, offsetMs: number): void => {
  if (!key) return;
  try {
    const map = readAllLyricOffsets();
    if (offsetMs === 0) delete map[key];
    else map[key] = offsetMs;
    const keys = Object.keys(map);
    if (keys.length > 300) {
      delete map[keys[0]];
    }
    localStorage.setItem(LYRIC_OFFSET_KEY, JSON.stringify(map));
  } catch {
    // 忽略存储异常
  }
};
const syncAmllTime = (engineTimeMs: number, force = false): void => {
  const adjusted = Math.max(0, engineTimeMs + lyricOffsetMs.value);
  amllRef.value?.setCurrentTime(adjusted, force);
};
const adjustLyricOffset = (deltaMs: number): void => {
  const next = Math.max(-10000, Math.min(10000, Math.round((lyricOffsetMs.value + deltaMs) / 100) * 100));
  lyricOffsetMs.value = next;
  saveLyricOffset(currentStableTrackKey, next);
  syncAmllTime(getCurrentTime(), true);
};
const resetLyricOffset = (): void => {
  lyricOffsetMs.value = 0;
  saveLyricOffset(currentStableTrackKey, 0);
  syncAmllTime(getCurrentTime(), true);
};

// 红心喜欢、本地歌单、听歌统计与离线下载状态
const ncmLikeIds = ref<Set<string>>(new Set());
const localFavoriteKeys = ref<Set<string>>(new Set());
const localFavoritesList = shallowRef<MobileQueueItem[]>([]);
const localPlaylists = ref<NativeLocalPlaylist[]>([]);
const playlistTargetTrack = ref<MobileQueueItem | null>(null);
const newPlaylistName = ref("");
const accountSubView = ref<"none" | "stats" | "downloads" | "localFavorites" | "localPlaylist">(
  "none",
);
const accountViewKey = computed(() => {
  if (showSettingsPage.value) return "settings";
  if (accountSubView.value === "stats") return "stats";
  if (accountSubView.value === "downloads") return "downloads";
  if (accountPlaylist.value) return `pl:${accountPlaylist.value.id}`;
  return "root";
});
watch(accountViewKey, (next, prev) => {
  accountNavDir.value =
    next !== "root" && prev === "root" ? "am-push" : next === "root" ? "am-pop" : "am-push";
});
const activeLocalPlaylist = ref<NativeLocalPlaylist | null>(null);
const statsInitialTab = ref<"recent" | "top">("recent");
const playStatsData = ref<NativePlayStatsPage>({
  summary: {
    todayListenedMs: 0,
    weekListenedMs: 0,
    totalListenedMs: 0,
    weekPlayCount: 0,
    totalPlayCount: 0,
    uniqueTracks: 0,
    streakDays: 0,
  },
  recent: [],
  topTracks: [],
});
const downloads = ref<NativeDownloadItem[]>([]);

/** 生成与 Kotlin SongCacheManager.stableKeyFor 一致的跨会话稳定键 */
const stableTrackKey = (item: MobileQueueItem | null | undefined): string => {
  if (!item) return "";
  const src = (item.source || "").toLowerCase();
  let tid = item.id;
  if (src === "ncm") tid = item.songId || item.id;
  else if (src === "qm") tid = item.songMid || item.songId || item.id;
  else if (src === "kg") tid = item.songHash || item.songId || item.id;
  else tid = item.path || item.id;
  return `${src}:${tid}`;
};

const isTrackLiked = (item: MobileQueueItem | null | undefined): boolean => {
  if (!item) return false;
  if (item.source === "ncm" && ncmLoggedIn.value && item.songId && ncmLikeIds.value.has(item.songId)) {
    return true;
  }
  return localFavoriteKeys.value.has(stableTrackKey(item));
};

const isTrackDownloaded = (item: MobileQueueItem | null | undefined): boolean => {
  if (!item) return false;
  const key = stableTrackKey(item);
  return downloads.value.some((d) => d.status === "done" && d.taskId === key);
};

const activeDownloadCount = computed(
  () => downloads.value.filter((d) => d.status === "queued" || d.status === "downloading").length,
);

const doneDownloadCount = computed(() => downloads.value.filter((d) => d.status === "done").length);

// 歌词手动滑动 3.5 秒自动回弹
const showReturnToCurrent = ref(false);
let isTouchingLyrics = false;
let lyricReturnTimer: ReturnType<typeof setTimeout> | null = null;

// DSP 与手动输入
const eqEnabled = ref(false);
const normalizationEnabled = ref(false);
const speed = ref(1.0);
const pitch = ref(0);
const eqBands = ref<number[]>([0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
const EQ_LABELS = ["31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"];
const EQ_PRESETS: Array<{ name: string; gains: number[] }> = [
  { name: "平坦", gains: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0] },
  { name: "低音", gains: [6, 5, 3, 1, 0, 0, 0, 0, 1, 2] },
  { name: "人声", gains: [-2, -1, 0, 2, 4, 4, 2, 0, -1, -2] },
  { name: "摇滚", gains: [4, 3, 1, -1, -1, 1, 3, 4, 4, 3] },
  { name: "ACG", gains: [3, 2, 0, -1, 1, 2, 3, 4, 3, 2] },
];
const urlInput = ref("");
const pasteLyricInput = ref("");

// FFT 频谱绘制（按需启停 + 20fps 节流）
const spectrumCanvas = ref<HTMLCanvasElement | null>(null);
const smoothLevels = new Float32Array(28);
let latestFft: number[] = [];
let spectrumRaf = 0;
let lastSpectrumDrawAt = 0;
let cachedGradient: CanvasGradient | null = null;
let cachedGradientHeight = 0;

const isPlaying = computed(() => playerState.value === "playing");
const hasTrack = computed(() => title.value !== "未在播放" || durationMs.value > 0);
const displayPositionMs = computed(() => (isSeekingUi.value ? seekPreviewMs.value : positionMs.value));
const remainingMs = computed(() => Math.max(0, durationMs.value - displayPositionMs.value));
const progressPercent = computed(() =>
  durationMs.value > 0 ? Math.min(100, (displayPositionMs.value / durationMs.value) * 100) : 0,
);
const currentQueueItem = computed(() =>
  currentIndex.value >= 0 ? queueItems.value[currentIndex.value] ?? null : null,
);

const libraryViewTitle = computed(() => {
  if (libraryView.value === "songs") return "歌曲";
  if (libraryView.value === "albums") return "专辑";
  if (libraryView.value === "artists") return "歌手";
  return "文件夹";
});

/** 过滤短音频后的可见本地曲库 */
const visibleLibraryTracks = computed<MobileQueueItem[]>(() => {
  const minSec = mobilePrefs.value.minDurationMs / 1000;
  if (minSec <= 0) return libraryTracks.value;
  return libraryTracks.value.filter((t) => !t.duration || t.duration >= minSec);
});

/** 构造曲库分组 */
const buildGroups = (mode: Exclude<LibraryView, "songs">) => {
  const map = new Map<
    string,
    { key: string; title: string; subtitle: string; coverUrl: string; tracks: MobileQueueItem[] }
  >();
  for (const t of visibleLibraryTracks.value) {
    let key = "";
    let groupTitle = "";
    let subtitle = "";
    if (mode === "albums") {
      key = `album:${t.album || "未知专辑"}`;
      groupTitle = t.album || "未知专辑";
      subtitle = t.artist || "未知歌手";
    } else if (mode === "artists") {
      key = `artist:${t.artist || "未知歌手"}`;
      groupTitle = t.artist || "未知歌手";
      subtitle = "歌手";
    } else {
      const folderPath = t.folder || "根目录";
      key = `folder:${folderPath}`;
      groupTitle = folderPath.split("/").filter(Boolean).pop() || "根目录";
      subtitle = folderPath;
    }
    const existing = map.get(key);
    if (existing) {
      existing.tracks.push(t);
      if (!existing.coverUrl && t.coverUrl) existing.coverUrl = t.coverUrl;
    } else {
      map.set(key, { key, title: groupTitle, subtitle, coverUrl: t.coverUrl, tracks: [t] });
    }
  }
  return Array.from(map.values()).sort((a, b) => b.tracks.length - a.tracks.length);
};

const albumGroups = computed(() => buildGroups("albums"));
const artistGroups = computed(() => buildGroups("artists"));
const folderGroups = computed(() => buildGroups("folders"));

const libraryGroups = computed(() => {
  if (libraryView.value === "albums") return albumGroups.value;
  if (libraryView.value === "artists") return artistGroups.value;
  if (libraryView.value === "folders") return folderGroups.value;
  return [];
});

/** 资料库首页“最近添加”网格（优先显示独立专辑，否则展示单曲） */
const recentAlbums = computed(() => albumGroups.value.slice(0, 12));

const activeGroupTracks = computed(() => {
  if (!selectedGroupKey.value) return [];
  return libraryGroups.value.find((g) => g.key === selectedGroupKey.value)?.tracks ?? [];
});

/** 发现页横向精选轮播与下方推荐网格 */
const heroPlaylists = computed(() => playlists.value.slice(0, 6));
const gridPlaylists = computed(() => (playlists.value.length > 6 ? playlists.value.slice(6) : playlists.value));

/** 播放页时间条中央的真实品质徽章 */
const qualityBadgeText = computed(() => {
  const info = currentQualityInfo.value;
  if (currentSource.value === "ncm" && info?.actualLevel) {
    const label = ncmLevelLabel(info.actualLevel);
    if (info.isTrial) return `${label} · 试听`;
    if (info.degraded) return `${label} ↓`;
    return label;
  }
  if (formatBadge.value) return formatBadge.value;
  if (lyricSourceLabel.value) return lyricSourceLabel.value;
  return "";
});

const isCurrentLiked = computed(() => isTrackLiked(currentQueueItem.value));

const qualityDetailSummary = computed(() => {
  const info = currentQualityInfo.value;
  if (!info) return "";
  const parts: string[] = [];
  const br = formatBitrateKbps(info.bitrate);
  const size = formatFileSizeMB(info.size);
  if (br) parts.push(br);
  if (size) parts.push(size);
  if (info.source === "download") parts.push("已下载");
  if (info.source === "cache") parts.push("已缓存");
  if (info.source === "outer") parts.push("外链");
  return parts.join(" · ");
});

const showToast = (msg: string): void => {
  toastText.value = msg;
  if (toastTimer) clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    toastText.value = "";
    toastTimer = null;
  }, 2200);
};

const formatTime = (ms: number): string => {
  const totalSec = Math.max(0, Math.floor(ms / 1000));
  const m = Math.floor(totalSec / 60);
  const s = totalSec % 60;
  return `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
};

const formatDurationSec = (sec: number): string => formatTime((sec || 0) * 1000);

const formatPlayCount = (count: number): string => {
  if (count >= 100000000) return `${(count / 100000000).toFixed(1)}亿`;
  if (count >= 10000) return `${(count / 10000).toFixed(1)}万`;
  return String(count);
};

const platformLabel = (source: string): string => {
  if (source === "ncm") return "NCM";
  if (source === "qm") return "QM";
  if (source === "kg") return "KG";
  if (source === "local") return "本地";
  return "";
};

const openLibraryCategory = (view: LibraryView): void => {
  libraryView.value = view;
  selectedGroupKey.value = null;
  librarySubOpen.value = true;
};

const openLibraryGroup = (group: {
  key: string;
  title: string;
  subtitle: string;
  coverUrl: string;
}): void => {
  selectedGroupKey.value = group.key;
  selectedGroupTitle.value = group.title;
  selectedGroupSubtitle.value = group.subtitle;
  selectedGroupCover.value = group.coverUrl;
  librarySubOpen.value = true;
};

const openRecentAlbum = (group: {
  key: string;
  title: string;
  subtitle: string;
  coverUrl: string;
}): void => {
  libraryView.value = "albums";
  openLibraryGroup(group);
};

const handleLibraryBack = (): void => {
  if (selectedGroupKey.value) {
    selectedGroupKey.value = null;
    if (libraryView.value === "albums" && !librarySubOpen.value) return;
    return;
  }
  librarySubOpen.value = false;
};

const clearLyricReturnTimer = (): void => {
  if (lyricReturnTimer !== null) {
    clearTimeout(lyricReturnTimer);
    lyricReturnTimer = null;
  }
};

const returnToCurrentLyric = (): void => {
  clearLyricReturnTimer();
  showReturnToCurrent.value = false;
  const player = amllRef.value?.lyricPlayer;
  if (!player) return;
  player.resetScroll();
  syncAmllTime(getCurrentTime(), true);
};

const scheduleLyricReturn = (): void => {
  if (lyricLines.value.length === 0) return;
  clearLyricReturnTimer();
  showReturnToCurrent.value = true;
  const delayMs = mobilePrefs.value.lyricReturnDelayMs;
  if (isTouchingLyrics || delayMs <= 0) return;
  lyricReturnTimer = setTimeout(() => {
    lyricReturnTimer = null;
    if (!isTouchingLyrics) returnToCurrentLyric();
  }, delayMs);
};

const onLyricTouchStart = (): void => {
  isTouchingLyrics = true;
  clearLyricReturnTimer();
};

const onLyricTouchMove = (): void => {
  if (lyricLines.value.length > 0) showReturnToCurrent.value = true;
};

const onLyricTouchEnd = (): void => {
  isTouchingLyrics = false;
  if (showReturnToCurrent.value) scheduleLyricReturn();
};

const onLyricWheel = (): void => {
  scheduleLyricReturn();
};

const syncFftActive = (): void => {
  const active =
    showSpectrum.value && isPlaying.value && playerExpanded.value && !document.hidden;
  getAndroidBridge()?.setFftEnabled(active);
  if (active && spectrumRaf === 0) {
    lastSpectrumDrawAt = 0;
    spectrumRaf = requestAnimationFrame(drawSpectrum);
  } else if (!active && spectrumRaf !== 0) {
    cancelAnimationFrame(spectrumRaf);
    spectrumRaf = 0;
  }
};

const applyPowerMode = (mode: PowerMode): void => {
  mobilePrefs.value.powerMode = mode;
  mobilePrefs.value.showSpectrum = mode === "vivid";
  mobilePrefs.value.enableLyricBlur = mode === "vivid";
  saveMobilePrefs(mobilePrefs.value);
  syncFftActive();
};

const patchMobilePref = (key: keyof MobilePrefs, value: MobilePrefs[keyof MobilePrefs]): void => {
  mobilePrefs.value = {
    ...mobilePrefs.value,
    [key]: value,
  };
  saveMobilePrefs(mobilePrefs.value);
  syncPrefsToSettingsStore();
  if (key === "hapticEnabled" && value === true) {
    triggerHaptic("confirm");
  } else if (key !== "lyricBlurMaxPx" && key !== "lyricBlurCurve" && key !== "alignPosition" && key !== "wordFadeWidth") {
    triggerHaptic("tick");
  }
  if (key === "lyricReturnDelayMs" && Number(value) <= 0) {
    clearLyricReturnTimer();
  }
};

const toggleSpectrum = (): void => {
  showSpectrum.value = !showSpectrum.value;
  syncFftActive();
};

/** 合并译文/音译到逐字歌词行（按时间戳最近邻对齐） */
const mergeAuxLrc = (
  lines: LyricLine[],
  rawAux: string | undefined,
  field: "translatedLyric" | "romanLyric",
): void => {
  if (!rawAux?.trim()) return;
  try {
    const auxParsed = parseLyric({ content: rawAux, format: "lrc" });
    const auxLines = auxParsed?.lines ?? [];
    if (auxLines.length === 0) return;
    for (const line of lines) {
      let bestText = "";
      let bestDiff = 650;
      for (const aux of auxLines) {
        const diff = Math.abs(aux.startTime - line.startTime);
        if (diff < bestDiff) {
          bestDiff = diff;
          bestText = aux.words.map((w) => w.word).join("").trim();
        }
      }
      if (bestText) line[field] = bestText;
    }
  } catch {
    // 忽略辅助轨解析错误
  }
};

/** 保存当前歌词快照用于回滚 */
const pushLyricRollbackSnapshot = (): void => {
  lyricRollbackStack.value.push({
    lines: lyricLines.value,
    sourceLabel: lyricSourceLabel.value,
  });
  if (lyricRollbackStack.value.length > 8) {
    lyricRollbackStack.value.shift();
  }
};

/** 统一解析多种歌词格式 */
const applyRawLyric = (
  raw: string,
  label: string,
  hintedFormat?: string,
  trans?: string,
  roma?: string,
  options?: { saveHistory?: boolean; asOriginal?: boolean },
): boolean => {
  const trimmed = raw?.trim();
  if (!trimmed) return false;
  try {
    const detected = (hintedFormat || detectFormat(trimmed) || "lrc") as LyricFormat;
    const parsed = parseLyric({ content: trimmed, format: detected });
    const lines = Array.isArray(parsed?.lines) ? parsed.lines : [];
    if (lines.length === 0) return false;
    mergeAuxLrc(lines, trans, "translatedLyric");
    mergeAuxLrc(lines, roma, "romanLyric");
    if (options?.saveHistory) pushLyricRollbackSnapshot();
    clearLyricReturnTimer();
    showReturnToCurrent.value = false;
    const sourceLabel = `${label}${hasWordTiming(lines) ? " · 逐字" : ""}`;
    lyricLines.value = lines;
    lyricSourceLabel.value = sourceLabel;
    if (options?.asOriginal) {
      originalLyricSnapshot.value = { lines, sourceLabel };
    }
    syncAmllTime(getCurrentTime(), true);
    return true;
  } catch (err) {
    console.warn("[mobile-lyric] 解析歌词失败:", err);
    return false;
  }
};

/** 尝试读取 SQLite 离线缓存歌词 */
const loadCachedLyric = (
  stableKey: string,
): { format: string; label: string; content: string; trans: string; roma: string } | null => {
  if (!stableKey) return null;
  const raw = getAndroidBridge()?.getLyricCache(stableKey);
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw) as {
      format?: string;
      label?: string;
      content?: string;
      trans?: string;
      roma?: string;
    };
    if (!parsed.content?.trim()) return null;
    return {
      format: parsed.format || "lrc",
      label: parsed.label || "离线缓存",
      content: parsed.content,
      trans: parsed.trans || "",
      roma: parsed.roma || "",
    };
  } catch {
    return null;
  }
};

/** 自动读取本地内嵌/外置歌词，或 SQLite 缓存歌词，未命中时再拉取在线逐字歌词 */
const resolveTrackLyric = async (meta: NativeTrackMeta): Promise<void> => {
  const item = meta.queueItem ?? currentQueueItem.value;
  const stableKey = stableTrackKey(item);
  currentStableTrackKey = stableKey;
  loadLyricOffset(stableKey);
  const trackKey = `${item?.id ?? ""}|${meta.title ?? ""}|${meta.artist ?? ""}`;
  if (trackKey === lastLyricTrackKey && lyricLines.value.length > 0) return;
  lastLyricTrackKey = trackKey;

  lyricLines.value = [];
  lyricSourceLabel.value = "";
  originalLyricSnapshot.value = null;
  lyricRollbackStack.value = [];
  lyricCandidates.value = [];
  clearLyricReturnTimer();
  showReturnToCurrent.value = false;

  // 优先命中用户手动选过或之前缓存的离线歌词
  const cached = loadCachedLyric(stableKey);
  if (cached) {
    if (
      applyRawLyric(cached.content, cached.label, cached.format, cached.trans, cached.roma, {
        asOriginal: true,
      })
    ) {
      return;
    }
  }

  const rank = (fmt: string): number => {
    const lower = fmt.toLowerCase();
    if (lower.includes("ttml")) return 5;
    if (lower.includes("yrc") || lower.includes("qrc") || lower.includes("krc") || lower.includes("esrc")) return 4;
    if (lower.includes("lys")) return 3;
    return 1;
  };
  const candidates: Array<{ label: string; format: string; content: string; score: number }> = [];
  for (const ext of meta.externalLyrics ?? []) {
    if (ext.content?.trim()) {
      candidates.push({
        label: ext.format.toUpperCase(),
        format: ext.format,
        content: ext.content,
        score: rank(ext.format) + 1,
      });
    }
  }
  if (meta.embeddedLyric?.trim()) {
    candidates.push({
      label: "内嵌",
      format: "",
      content: meta.embeddedLyric,
      score: rank(detectFormat(meta.embeddedLyric) || "lrc"),
    });
  }
  candidates.sort((a, b) => b.score - a.score);
  for (const c of candidates) {
    if (applyRawLyric(c.content, c.label, c.format || undefined, undefined, undefined, { asOriginal: true })) {
      return;
    }
  }

  if (!mobilePrefs.value.autoMatchLyric) return;
  const pref = mobilePrefs.value.lyricSourcePreference;

  if (
    item &&
    (item.source === "ncm" || item.source === "qm" || item.source === "kg") &&
    pref !== "self"
  ) {
    matchingLyric.value = true;
    const online =
      pref === "auto" || pref === item.source
        ? await fetchOnlineLyric(item).catch(() => null)
        : await matchBestOnlineLyric(
            meta.title || item.title,
            meta.artist || item.artist,
            meta.duration || item.duration || 0,
            pref,
          ).catch(() => null);
    matchingLyric.value = false;
    if (trackKey === lastLyricTrackKey && online) {
      if (
        applyRawLyric(online.content, online.label, online.format, online.trans, online.roma, {
          asOriginal: true,
        })
      ) {
        if (stableKey) {
          getAndroidBridge()?.saveLyricCache(
            stableKey,
            online.format,
            online.label,
            online.content,
            online.trans || "",
            online.roma || "",
          );
        }
      }
    }
    return;
  }

  if (meta.title && meta.title !== "未知曲目" && pref !== "self") {
    matchingLyric.value = true;
    const matched = await matchBestOnlineLyric(
      meta.title,
      meta.artist || "",
      meta.duration || 0,
      pref,
    ).catch(() => null);
    matchingLyric.value = false;
    if (trackKey === lastLyricTrackKey && matched) {
      if (
        applyRawLyric(matched.content, matched.label, matched.format, matched.trans, matched.roma, {
          asOriginal: true,
        })
      ) {
        if (stableKey) {
          getAndroidBridge()?.saveLyricCache(
            stableKey,
            matched.format,
            matched.label,
            matched.content,
            matched.trans || "",
            matched.roma || "",
          );
        }
      }
    }
  }
};

/** 检索在线歌词候选列表 */
const searchCandidatesForLyric = async (): Promise<void> => {
  const kw = lyricSearchQuery.value.trim();
  if (!kw) return;
  searchingLyricCandidates.value = true;
  try {
    lyricCandidates.value = await searchLyricCandidates(kw);
  } catch {
    showToast("检索歌词候选失败");
  } finally {
    searchingLyricCandidates.value = false;
  }
};

/** 打开歌词匹配与回滚抽屉 */
const openLyricSheet = (): void => {
  activeDrawer.value = "lyric";
  if (hasTrack.value) {
    const suggested = [title.value, rawArtist.value === "未知歌手" ? "" : rawArtist.value]
      .filter(Boolean)
      .join(" ")
      .trim();
    if (suggested && lyricSearchQuery.value !== suggested) {
      lyricSearchQuery.value = suggested;
      lyricCandidates.value = [];
    }
    if (lyricCandidates.value.length === 0 && lyricSearchQuery.value.trim()) {
      void searchCandidatesForLyric();
    }
  }
};

/** 应用选中的在线歌词候选（保留原歌词与历史栈支持随时回滚，并写入离线缓存） */
const applyLyricCandidate = async (cand: LyricCandidate): Promise<void> => {
  applyingCandidateId.value = cand.id;
  try {
    const online = await fetchOnlineLyric(cand.item);
    if (!online) {
      showToast("该候选曲目暂无可用歌词");
      return;
    }
    if (
      applyRawLyric(online.content, online.label, online.format, online.trans, online.roma, {
        saveHistory: true,
      })
    ) {
      if (currentStableTrackKey) {
        getAndroidBridge()?.saveLyricCache(
          currentStableTrackKey,
          online.format,
          online.label,
          online.content,
          online.trans || "",
          online.roma || "",
        );
      }
      playerCenterMode.value = "lyric";
      activeDrawer.value = "none";
      showToast(`已切换为 ${online.label}（可在菜单回滚）`);
    } else {
      showToast("解析候选歌词失败");
    }
  } catch {
    showToast("获取候选歌词失败");
  } finally {
    applyingCandidateId.value = "";
  }
};

/** 回滚到上一版歌词 */
const rollbackPreviousLyric = (): void => {
  const prev = lyricRollbackStack.value.pop();
  if (!prev) return;
  clearLyricReturnTimer();
  showReturnToCurrent.value = false;
  lyricLines.value = prev.lines;
  lyricSourceLabel.value = prev.sourceLabel;
  syncAmllTime(getCurrentTime(), true);
  showToast(prev.sourceLabel ? `已回滚到 ${prev.sourceLabel}` : "已回滚为无歌词");
};

/** 一键恢复当前歌曲最初的原始歌词 */
const restoreOriginalLyric = (): void => {
  const orig = originalLyricSnapshot.value;
  if (!orig) return;
  lyricRollbackStack.value = [];
  clearLyricReturnTimer();
  showReturnToCurrent.value = false;
  lyricLines.value = orig.lines;
  lyricSourceLabel.value = orig.sourceLabel;
  syncAmllTime(getCurrentTime(), true);
  showToast(`已恢复原歌词（${orig.sourceLabel}）`);
};

/** 加载已登录 NCM 账号信息、用户歌单与红心列表 */
const loadNcmAccountData = async (): Promise<void> => {
  loadingAccount.value = true;
  try {
    const profile = await fetchNcmAccount();
    if (!profile) {
      ncmProfile.value = null;
      ncmPlaylists.value = [];
      ncmLikeIds.value = new Set();
      return;
    }
    ncmLoggedIn.value = true;
    ncmProfile.value = profile;
    const [pls, likes] = await Promise.all([
      fetchNcmUserPlaylists(profile.userId),
      fetchNcmLikeIds(profile.userId).catch(() => new Set<string>()),
    ]);
    ncmPlaylists.value = pls;
    ncmLikeIds.value = likes;
  } catch {
    showToast("拉取 NCM 账号信息失败");
  } finally {
    loadingAccount.value = false;
  }
};

const openNcmWebLogin = (): void => {
  getAndroidBridge()?.openNcmLogin();
};

const submitManualNcmCookie = (): void => {
  const raw = cookieInput.value.trim();
  if (!raw) return;
  const normalized = raw.includes("MUSIC_U=") ? raw : `MUSIC_U=${raw}`;
  getAndroidBridge()?.setNcmCookie(normalized);
  cookieInput.value = "";
  activeDrawer.value = "none";
};

const handleLogoutNcm = (): void => {
  getAndroidBridge()?.logoutNcm();
  ncmLoggedIn.value = false;
  ncmProfile.value = null;
  ncmPlaylists.value = [];
  ncmLikeIds.value = new Set();
  if (accountSubView.value === "none") {
    accountPlaylist.value = null;
    accountPlaylistTracks.value = [];
  }
  showToast("已退出 NCM 登录");
};

const openAccountPlaylist = async (pl: NcmUserPlaylist): Promise<void> => {
  accountSubView.value = "none";
  activeLocalPlaylist.value = null;
  accountPlaylist.value = {
    id: pl.id,
    name: pl.name,
    subtitle: pl.subscribed ? "收藏的歌单" : "创建的歌单",
    coverUrl: pl.coverUrl,
  };
  accountPlaylistTracks.value = [];
  loadingAccountTracks.value = true;
  try {
    accountPlaylistTracks.value = await fetchNcmPlaylistTracks(pl.id);
  } catch {
    showToast("加载歌单曲目失败");
  } finally {
    loadingAccountTracks.value = false;
  }
};

const openDailyRecommend = async (): Promise<void> => {
  accountSubView.value = "none";
  activeLocalPlaylist.value = null;
  accountPlaylist.value = {
    id: "daily",
    name: "每日推荐",
    subtitle: "根据你的听歌口味每日更新",
    coverUrl: likedPlaylist.value?.coverUrl || "",
    isDaily: true,
  };
  accountPlaylistTracks.value = [];
  loadingAccountTracks.value = true;
  try {
    accountPlaylistTracks.value = await fetchNcmDailySongs();
  } catch {
    showToast("加载每日推荐失败");
  } finally {
    loadingAccountTracks.value = false;
  }
};

// ==================== 本地收藏、本地歌单、听歌统计与离线下载 ====================
const refreshLocalCollections = (): void => {
  const bridge = getAndroidBridge();
  if (!bridge) return;
  try {
    const rawFavs = bridge.getLocalFavorites();
    const favs = rawFavs ? (JSON.parse(rawFavs) as MobileQueueItem[]) : [];
    localFavoritesList.value = favs;
    localFavoriteKeys.value = new Set(favs.map((it) => stableTrackKey(it)));
  } catch {
    // 忽略解析异常
  }
  try {
    const rawPls = bridge.getLocalPlaylists();
    localPlaylists.value = rawPls ? (JSON.parse(rawPls) as NativeLocalPlaylist[]) : [];
  } catch {
    // 忽略解析异常
  }
};

const refreshPlayStats = (): void => {
  const raw = getAndroidBridge()?.getPlayStats(50);
  if (!raw) return;
  try {
    playStatsData.value = JSON.parse(raw) as NativePlayStatsPage;
  } catch {
    // 忽略解析异常
  }
};

const refreshDownloads = (): void => {
  const raw = getAndroidBridge()?.getDownloads();
  if (!raw) return;
  try {
    downloads.value = JSON.parse(raw) as NativeDownloadItem[];
  } catch {
    // 忽略解析异常
  }
};

const toggleLikeTrack = async (item: MobileQueueItem | null | undefined): Promise<void> => {
  if (!item) return;
  const key = stableTrackKey(item);
  const nextLiked = !isTrackLiked(item);
  pulseHeartAnim(nextLiked);
  triggerHaptic(nextLiked ? "confirm" : "tick");
  const bridge = getAndroidBridge();
  if (bridge) {
    const curLocal = bridge.isLocalFavorite(key);
    if (curLocal !== nextLiked) {
      bridge.toggleLocalFavorite(JSON.stringify(item));
    }
    refreshLocalCollections();
  } else {
    const next = new Set(localFavoriteKeys.value);
    if (nextLiked) next.add(key);
    else next.delete(key);
    localFavoriteKeys.value = next;
  }
  if (accountSubView.value === "localFavorites") {
    accountPlaylistTracks.value = localFavoritesList.value;
  }
  if (item.source === "ncm" && ncmLoggedIn.value && item.songId) {
    const ok = await setNcmLike(item.songId, nextLiked).catch(() => false);
    if (ok) {
      const next = new Set(ncmLikeIds.value);
      if (nextLiked) next.add(item.songId);
      else next.delete(item.songId);
      ncmLikeIds.value = next;
    } else {
      showToast(nextLiked ? "已加入本地收藏（NCM 同步失败）" : "已取消本地收藏（NCM 同步失败）");
      return;
    }
  }
  showToast(nextLiked ? "已加入喜欢" : "已取消喜欢");
};

const openAddToPlaylist = (item: MobileQueueItem | null | undefined): void => {
  if (!item) return;
  playlistTargetTrack.value = item;
  newPlaylistName.value = "";
  refreshLocalCollections();
  activeDrawer.value = "addToPlaylist";
};

const addTrackToLocalPl = (pl: NativeLocalPlaylist): void => {
  const target = playlistTargetTrack.value;
  if (!target) return;
  getAndroidBridge()?.addTrackToLocalPlaylist(pl.id, JSON.stringify(target));
  refreshLocalCollections();
  if (accountSubView.value === "localPlaylist" && activeLocalPlaylist.value?.id === pl.id) {
    const raw = getAndroidBridge()?.getLocalPlaylistTracks(pl.id);
    if (raw) {
      try {
        accountPlaylistTracks.value = JSON.parse(raw) as MobileQueueItem[];
      } catch {
        // 忽略
      }
    }
  }
  activeDrawer.value = "none";
  showToast(`已添加到「${pl.name}」`);
};

const createAndAddLocalPlaylist = (): void => {
  const name = newPlaylistName.value.trim();
  if (!name) return;
  const raw = getAndroidBridge()?.createLocalPlaylist(name);
  if (!raw) return;
  try {
    const created = JSON.parse(raw) as NativeLocalPlaylist;
    newPlaylistName.value = "";
    if (playlistTargetTrack.value) {
      getAndroidBridge()?.addTrackToLocalPlaylist(
        created.id,
        JSON.stringify(playlistTargetTrack.value),
      );
      activeDrawer.value = "none";
      showToast(`已创建「${created.name}」并加入歌曲`);
    } else {
      showToast(`已创建歌单「${created.name}」`);
    }
    refreshLocalCollections();
  } catch {
    showToast("创建歌单失败");
  }
};

const addTrackToNcmPl = async (pl: NcmUserPlaylist): Promise<void> => {
  const target = playlistTargetTrack.value;
  if (!target || target.source !== "ncm" || !target.songId) {
    showToast("仅支持将 NCM 曲目添加到 NCM 歌单");
    return;
  }
  const ok = await updateNcmPlaylistTrack(pl.id, target.songId, "add").catch(() => false);
  if (ok) {
    activeDrawer.value = "none";
    showToast(`已添加到 NCM 歌单「${pl.name}」`);
  } else {
    showToast("添加到 NCM 歌单失败");
  }
};

const openLocalFavorites = (): void => {
  refreshLocalCollections();
  activeLocalPlaylist.value = null;
  accountSubView.value = "localFavorites";
  accountPlaylist.value = {
    id: "local_favorites",
    name: "本地收藏",
    subtitle: "保存在本机 SQLite 的红心歌曲",
    coverUrl: localFavoritesList.value[0]?.coverUrl || "",
  };
  accountPlaylistTracks.value = localFavoritesList.value;
};

const openLocalPlaylistView = (pl: NativeLocalPlaylist): void => {
  activeLocalPlaylist.value = pl;
  accountSubView.value = "localPlaylist";
  accountPlaylist.value = {
    id: pl.id,
    name: pl.name,
    subtitle: "本地自建歌单",
    coverUrl: pl.coverUrl,
  };
  accountPlaylistTracks.value = [];
  const raw = getAndroidBridge()?.getLocalPlaylistTracks(pl.id);
  if (raw) {
    try {
      accountPlaylistTracks.value = JSON.parse(raw) as MobileQueueItem[];
    } catch {
      // 忽略
    }
  }
};

const removeTrackFromCurrentLocalList = (item: MobileQueueItem): void => {
  const key = stableTrackKey(item);
  if (accountSubView.value === "localFavorites") {
    getAndroidBridge()?.toggleLocalFavorite(JSON.stringify(item));
    refreshLocalCollections();
    accountPlaylistTracks.value = localFavoritesList.value;
    showToast("已移出本地收藏");
  } else if (accountSubView.value === "localPlaylist" && activeLocalPlaylist.value) {
    getAndroidBridge()?.removeTrackFromLocalPlaylist(activeLocalPlaylist.value.id, key);
    const raw = getAndroidBridge()?.getLocalPlaylistTracks(activeLocalPlaylist.value.id);
    if (raw) {
      try {
        accountPlaylistTracks.value = JSON.parse(raw) as MobileQueueItem[];
      } catch {
        // 忽略
      }
    }
    refreshLocalCollections();
    showToast("已从歌单移除");
  }
};

const deleteCurrentLocalPlaylist = (): void => {
  const pl = activeLocalPlaylist.value;
  if (!pl) return;
  getAndroidBridge()?.deleteLocalPlaylist(pl.id);
  activeLocalPlaylist.value = null;
  accountPlaylist.value = null;
  accountPlaylistTracks.value = [];
  accountSubView.value = "none";
  refreshLocalCollections();
  showToast(`已删除歌单「${pl.name}」`);
};

const openStatsView = (tab: "recent" | "top"): void => {
  statsInitialTab.value = tab;
  accountPlaylist.value = null;
  accountSubView.value = "stats";
  refreshPlayStats();
};

const openDownloadsView = (): void => {
  accountPlaylist.value = null;
  accountSubView.value = "downloads";
  refreshDownloads();
};

const enqueueTrackDownload = (item: MobileQueueItem | null | undefined): void => {
  if (!item) return;
  if (item.source === "local") {
    showToast("该曲目已在本地存储");
    return;
  }
  getAndroidBridge()?.enqueueDownload(JSON.stringify(item));
  showToast("已加入离线下载队列");
};

const cancelDownloadTask = (taskId: string): void => {
  getAndroidBridge()?.cancelDownload(taskId);
};

const deleteDownloadTask = (taskId: string): void => {
  getAndroidBridge()?.deleteDownload(taskId);
  showToast("已删除离线文件");
};

const playDownloadedTrack = (item: MobileQueueItem): void => {
  playTrackList([item], 0, true);
};

let lastQualityNoticeKey = "";
let pendingQualitySwitch = false;

const applyTrackMeta = (meta: NativeTrackMeta): void => {
  loadingTrack.value = false;
  if (!meta.ok) {
    errorText.value = meta.error || "加载音频失败";
    pendingQualitySwitch = false;
    return;
  }
  errorText.value = "";
  title.value = meta.title?.trim() || "未知曲目";
  rawArtist.value = meta.artist?.trim() || "";
  album.value = meta.album?.trim() || "";
  artist.value = [rawArtist.value, album.value].filter(Boolean).join(" — ") || "未知歌手";
  coverUrl.value = meta.coverUrl || meta.queueItem?.coverUrl || "";
  currentSource.value = meta.queueItem?.source || meta.source || "";
  currentQualityInfo.value = meta.qualityInfo ?? null;
  durationMs.value = Math.max(0, Math.round((meta.duration || 0) * 1000));
  setDuration(durationMs.value);

  const parts: string[] = [];
  if (meta.codec) parts.push(meta.codec.toUpperCase());
  if (meta.sampleRate) {
    parts.push(`${(meta.sampleRate / 1000).toFixed(meta.sampleRate % 1000 === 0 ? 0 : 1)}kHz`);
  }
  if (meta.bitsPerSample) parts.push(`${meta.bitsPerSample}bit`);
  formatBadge.value = parts.join(" ");

  const qi = meta.qualityInfo;
  if (currentSource.value === "ncm" && qi?.actualLevel) {
    const noticeKey = `${meta.queueItem?.id ?? title.value}|${qi.requestedLevel ?? ""}|${qi.actualLevel}|${qi.isTrial ? 1 : 0}`;
    if (pendingQualitySwitch || noticeKey !== lastQualityNoticeKey) {
      lastQualityNoticeKey = noticeKey;
      const reqLabel = ncmLevelLabel(qi.requestedLevel);
      const actLabel = ncmLevelLabel(qi.actualLevel);
      const br = formatBitrateKbps(qi.bitrate);
      const brSuffix = br ? `（${br}）` : "";
      if (qi.isTrial) {
        showToast(`当前为试听片段：${actLabel}${brSuffix}`);
      } else if (qi.degraded) {
        showToast(`已从「${reqLabel}」降级为「${actLabel}」${brSuffix}`);
      } else if (pendingQualitySwitch) {
        showToast(`已切换为「${actLabel}」${brSuffix}`);
      }
      pendingQualitySwitch = false;
    }
  } else {
    pendingQualitySwitch = false;
  }

  refreshAppInfo();
  void resolveTrackLyric(meta);
};

let pendingPlayState: "playing" | "paused" | null = null;
let pendingPlayUntil = 0;

const applyPlaybackState = (snap: NativePlaybackState): void => {
  const now = performance.now();
  const effectiveState =
    pendingPlayState && now < pendingPlayUntil && snap.state !== pendingPlayState
      ? pendingPlayState
      : snap.state;
  if (pendingPlayState && (snap.state === pendingPlayState || now >= pendingPlayUntil)) {
    pendingPlayState = null;
  }

  const prevPlaying = playerState.value === "playing";
  playerState.value = effectiveState;
  eqEnabled.value = snap.equalizerEnabled;
  normalizationEnabled.value = snap.normalizationEnabled;
  speed.value = snap.speed || 1;
  pitch.value = snap.pitch || 0;
  syncPlaybackSpeed(speed.value);

  if (snap.duration > 0) {
    durationMs.value = Math.round(snap.duration * 1000);
    setDuration(durationMs.value);
  }
  const enginePosMs = Math.max(0, Math.round((snap.position || 0) * 1000));
  if (!isSeekingUi.value) {
    positionMs.value = enginePosMs;
    const synced = setCurrentTime(enginePosMs, { force: prevPlaying !== (effectiveState === "playing") });
    syncAmllTime(synced, false);
  }
  const nowPlaying = effectiveState === "playing";
  setPlaying(nowPlaying);
  if (prevPlaying !== nowPlaying) syncFftActive();

  if (Array.isArray(snap.fft)) {
    latestFft = snap.fft;
    setFftFrame(snap.fft, snap.fft);
  }
};

const applyQueueState = (payload: NativeQueueState): void => {
  queueItems.value = payload.items ?? [];
  currentIndex.value = payload.currentIndex ?? -1;
  repeatMode.value = payload.repeatMode ?? "list";
  shuffleMode.value = payload.shuffleMode ?? "off";
};

const mapScannedTracks = (raw: NativeScannedTrack[]): MobileQueueItem[] =>
  raw.map((t) => ({
    id: `local:${t.path}`,
    source: "local",
    title: t.title || "未知曲目",
    artist: t.artist || "未知歌手",
    album: t.album || "未知专辑",
    duration: t.duration || 0,
    path: t.path,
    folder: t.folder || "",
    codec: t.codec || "",
    sampleRate: t.sampleRate || 0,
    bitsPerSample: t.bitsPerSample || 0,
    coverFileName: t.coverFileName || "",
    coverUrl: t.coverFileName ? `https://splayer.local/covers/${t.coverFileName}` : "",
  }));

// 曲库扫描
const triggerScan = (): void => {
  const bridge = getAndroidBridge();
  if (!bridge) return;
  if (!bridge.hasAudioPermission()) {
    bridge.requestAudioPermission();
    return;
  }
  scanning.value = true;
  bridge.scanLocalMusic();
};

const loadCachedLibrary = (): void => {
  try {
    const raw = localStorage.getItem(LIBRARY_CACHE_KEY);
    if (!raw) return;
    const parsed = JSON.parse(raw) as MobileQueueItem[];
    if (Array.isArray(parsed)) libraryTracks.value = parsed;
  } catch {
    // 忽略
  }
};

// 播放列表与播放控制
const playTrackList = (items: MobileQueueItem[], startIndex: number, openPlayer = true): void => {
  if (items.length === 0) return;
  loadingTrack.value = true;
  errorText.value = "";
  lastLyricTrackKey = "";
  getAndroidBridge()?.setQueue(JSON.stringify(items), startIndex, true);
  if (openPlayer) playerExpanded.value = true;
};

/** 随机播放指定曲目列表 */
const playShuffledList = (items: MobileQueueItem[]): void => {
  if (items.length === 0) return;
  shuffleMode.value = "on";
  getAndroidBridge()?.setShuffleMode("on");
  const startIdx = Math.floor(Math.random() * items.length);
  playTrackList(items, startIdx, true);
};

const enqueueTrack = (item: MobileQueueItem): void => {
  getAndroidBridge()?.appendQueueItem(JSON.stringify(item));
  showToast(`已添加到待播清单`);
};

const togglePlay = (): void => {
  const bridge = getAndroidBridge();
  if (!bridge) return;
  triggerHaptic("tap");
  const nextState: "playing" | "paused" = isPlaying.value ? "paused" : "playing";
  pendingPlayState = nextState;
  pendingPlayUntil = performance.now() + 600;
  playerState.value = nextState;
  setPlaying(nextState === "playing");
  syncFftActive();
  if (nextState === "playing") bridge.play();
  else bridge.pause();
};

const selectNcmQuality = (level: string): void => {
  triggerHaptic("confirm");
  const changed = ncmQuality.value !== level;
  ncmQuality.value = level;
  const shouldReload = changed && currentSource.value === "ncm" && hasTrack.value;
  pendingQualitySwitch = shouldReload;
  getAndroidBridge()?.setNcmQuality(level, shouldReload);
  activeDrawer.value = "none";
  const label = ncmLevelLabel(level);
  showToast(shouldReload ? `正在请求「${label}」…` : `NCM 目标音质已设为「${label}」`);
};

const toggleNcmAllowFallback = (): void => {
  const next = !ncmAllowFallback.value;
  ncmAllowFallback.value = next;
  getAndroidBridge()?.setNcmAllowFallback(next);
  showToast(next ? "已开启无权限自动降级" : "已关闭自动降级（无权限将提示）");
};

const toggleNcmAllowTrial = (): void => {
  const next = !ncmAllowTrial.value;
  ncmAllowTrial.value = next;
  getAndroidBridge()?.setNcmAllowTrial(next);
  showToast(next ? "已允许播放试听片段" : "已关闭试听片段播放");
};

const updateFadeConfig = (enabled: boolean, durationMs: number): void => {
  fadeEnabled.value = enabled;
  fadeDurationMs.value = Math.max(0, Math.min(600, Math.round(durationMs)));
  getAndroidBridge()?.setFadeConfig(fadeEnabled.value, fadeDurationMs.value);
};

const togglePauseOnDeviceSwitch = (): void => {
  const next = !pauseOnDeviceSwitch.value;
  pauseOnDeviceSwitch.value = next;
  getAndroidBridge()?.setPauseOnDeviceSwitch(next);
  showToast(next ? "断开耳机或蓝牙时将自动暂停" : "已关闭断开设备自动暂停");
};

const toggleRememberLastTrack = (): void => {
  const next = !rememberLastTrack.value;
  rememberLastTrack.value = next;
  getAndroidBridge()?.setRememberLastTrack(next);
  showToast(next ? "已开启记住上次曲目与进度" : "已关闭记住上次曲目与进度");
};

const toggleDuckOnFocusLoss = (): void => {
  const next = !duckOnFocusLoss.value;
  duckOnFocusLoss.value = next;
  getAndroidBridge()?.setDuckOnFocusLoss(next);
  showToast(next ? "短暂失焦时将降低音量" : "短暂失焦时将直接暂停");
};

const playTrackByBehavior = (
  items: MobileQueueItem[],
  startIndex: number,
  context: "list" | "search",
): void => {
  const target = items[startIndex];
  if (!target) return;
  const behavior =
    context === "search"
      ? mobilePrefs.value.searchPlayBehavior
      : mobilePrefs.value.songListPlayBehavior;
  if (behavior === "current") {
    playTrackList([target], 0, true);
    return;
  }
  playTrackList(items, startIndex, true);
};

const refreshCacheStats = (): void => {
  const bridge = getAndroidBridge();
  if (!bridge) return;
  const raw = bridge.getCacheStats();
  if (raw) {
    try {
      cacheStats.value = JSON.parse(raw) as NativeCacheStats;
    } catch {
      // 忽略异常
    }
  }
  const rawCfg = bridge.getSongCacheConfig();
  if (rawCfg) {
    try {
      songCacheConfig.value = JSON.parse(rawCfg) as NativeSongCacheConfig;
    } catch {
      // 忽略异常
    }
  }
};

const updateSongCacheConfig = (
  enabled: boolean,
  sizeLimitMb: number,
  strategy: "lru" | "playCount" | "fifo",
): void => {
  const bridge = getAndroidBridge();
  if (!bridge) {
    songCacheConfig.value = { ...songCacheConfig.value, enabled, sizeLimitMb, strategy };
    return;
  }
  const raw = bridge.setSongCacheConfig(enabled, sizeLimitMb, strategy);
  if (raw) {
    try {
      songCacheConfig.value = JSON.parse(raw) as NativeSongCacheConfig;
    } catch {
      // 忽略异常
    }
  }
  // 立即刷新缓存统计以反映触发淘汰后的真实占用
  setTimeout(refreshCacheStats, 250);
};

const refreshAppInfo = (): void => {
  const raw = getAndroidBridge()?.getAppInfo();
  if (!raw) return;
  try {
    appInfo.value = JSON.parse(raw) as NativeAppInfo;
  } catch {
    // 忽略异常
  }
};

const handleClearCache = (
  target: "covers" | "tracks" | "songs" | "lyrics" | "webview" | "all",
): void => {
  const raw = getAndroidBridge()?.clearCache(target);
  if (raw) {
    try {
      cacheStats.value = JSON.parse(raw) as NativeCacheStats;
    } catch {
      // 忽略异常
    }
  }
  if (target === "songs" || target === "lyrics" || target === "all") {
    refreshCacheStats();
  }
  const label =
    target === "covers"
      ? "封面缓存"
      : target === "tracks"
        ? "临时音频缓存"
        : target === "songs"
          ? "在线歌曲缓存"
          : target === "lyrics"
            ? "歌词离线缓存"
            : target === "webview"
              ? "WebView 缓存"
              : "全部缓存";
  showToast(`已清理${label}（剩余 ${formatBytes(cacheStats.value.totalBytes)}）`);
};

const handleClearLibraryIndex = (): void => {
  libraryTracks.value = [];
  try {
    localStorage.removeItem(LIBRARY_CACHE_KEY);
  } catch {
    // 忽略
  }
  showToast("已清除本地曲库索引，可随时重新扫描");
};

const fallbackCopyText = (text: string): boolean => {
  const el = document.createElement("textarea");
  el.value = text;
  el.setAttribute("readonly", "");
  el.style.position = "fixed";
  el.style.opacity = "0";
  document.body.appendChild(el);
  el.select();
  let ok = false;
  try {
    ok = document.execCommand("copy");
  } catch {
    ok = false;
  }
  document.body.removeChild(el);
  return ok;
};

const handleExportPrefs = async (): Promise<void> => {
  const payload = JSON.stringify(
    {
      mobilePrefs: mobilePrefs.value,
      ncmQuality: ncmQuality.value,
      ncmAllowFallback: ncmAllowFallback.value,
      ncmAllowTrial: ncmAllowTrial.value,
      fadeEnabled: fadeEnabled.value,
      fadeDurationMs: fadeDurationMs.value,
      pauseOnDeviceSwitch: pauseOnDeviceSwitch.value,
      rememberLastTrack: rememberLastTrack.value,
      duckOnFocusLoss: duckOnFocusLoss.value,
    },
    null,
    2,
  );
  try {
    await navigator.clipboard.writeText(payload);
    showToast("设置 JSON 已复制到剪贴板");
  } catch {
    if (fallbackCopyText(payload)) {
      showToast("设置 JSON 已复制到剪贴板");
    } else {
      showToast("复制失败，请检查剪贴板权限");
    }
  }
};

const handleImportPrefs = (rawJson: string): void => {
  try {
    const parsed = JSON.parse(rawJson) as {
      mobilePrefs?: Partial<MobilePrefs>;
      ncmQuality?: string;
      ncmAllowFallback?: boolean;
      ncmAllowTrial?: boolean;
      fadeEnabled?: boolean;
      fadeDurationMs?: number;
      pauseOnDeviceSwitch?: boolean;
      rememberLastTrack?: boolean;
      duckOnFocusLoss?: boolean;
    };
    if (parsed.mobilePrefs) {
      mobilePrefs.value = { ...createDefaultMobilePrefs(), ...parsed.mobilePrefs };
      saveMobilePrefs(mobilePrefs.value);
      syncPrefsToSettingsStore();
      syncFftActive();
    }
    if (typeof parsed.ncmQuality === "string" && parsed.ncmQuality) {
      ncmQuality.value = parsed.ncmQuality;
      getAndroidBridge()?.setNcmQuality(parsed.ncmQuality, false);
    }
    if (typeof parsed.ncmAllowFallback === "boolean") {
      ncmAllowFallback.value = parsed.ncmAllowFallback;
      getAndroidBridge()?.setNcmAllowFallback(parsed.ncmAllowFallback);
    }
    if (typeof parsed.ncmAllowTrial === "boolean") {
      ncmAllowTrial.value = parsed.ncmAllowTrial;
      getAndroidBridge()?.setNcmAllowTrial(parsed.ncmAllowTrial);
    }
    if (typeof parsed.fadeEnabled === "boolean" && typeof parsed.fadeDurationMs === "number") {
      updateFadeConfig(parsed.fadeEnabled, parsed.fadeDurationMs);
    }
    if (typeof parsed.pauseOnDeviceSwitch === "boolean") {
      pauseOnDeviceSwitch.value = parsed.pauseOnDeviceSwitch;
      getAndroidBridge()?.setPauseOnDeviceSwitch(parsed.pauseOnDeviceSwitch);
    }
    if (typeof parsed.rememberLastTrack === "boolean") {
      rememberLastTrack.value = parsed.rememberLastTrack;
      getAndroidBridge()?.setRememberLastTrack(parsed.rememberLastTrack);
    }
    if (typeof parsed.duckOnFocusLoss === "boolean") {
      duckOnFocusLoss.value = parsed.duckOnFocusLoss;
      getAndroidBridge()?.setDuckOnFocusLoss(parsed.duckOnFocusLoss);
    }
    showToast("已导入并应用设置备份");
  } catch {
    showToast("JSON 格式无效，导入失败");
  }
};

const handleResetPrefs = (): void => {
  mobilePrefs.value = createDefaultMobilePrefs();
  saveMobilePrefs(mobilePrefs.value);
  syncPrefsToSettingsStore();
  syncFftActive();
  updateFadeConfig(true, 60);
  ncmQuality.value = "lossless";
  pauseOnDeviceSwitch.value = true;
  rememberLastTrack.value = true;
  duckOnFocusLoss.value = true;
  ncmAllowFallback.value = true;
  ncmAllowTrial.value = true;
  getAndroidBridge()?.setNcmQuality("lossless", false);
  getAndroidBridge()?.setPauseOnDeviceSwitch(true);
  getAndroidBridge()?.setRememberLastTrack(true);
  getAndroidBridge()?.setDuckOnFocusLoss(true);
  getAndroidBridge()?.setNcmAllowFallback(true);
  getAndroidBridge()?.setNcmAllowTrial(true);
  showToast("已恢复默认设置");
};

const skipPrev = (): void => {
  triggerHaptic("tap");
  loadingTrack.value = true;
  lastLyricTrackKey = "";
  getAndroidBridge()?.prev();
};

const skipNext = (): void => {
  triggerHaptic("tap");
  loadingTrack.value = true;
  lastLyricTrackKey = "";
  getAndroidBridge()?.next();
};

const cycleRepeatMode = (): void => {
  triggerHaptic("tick");
  const next = repeatMode.value === "list" ? "one" : repeatMode.value === "one" ? "off" : "list";
  repeatMode.value = next;
  getAndroidBridge()?.setRepeatMode(next);
  showToast(next === "list" ? "列表循环" : next === "one" ? "单曲循环" : "播完停止");
};

const toggleShuffleMode = (): void => {
  triggerHaptic("tick");
  const next = shuffleMode.value === "on" ? "off" : "on";
  shuffleMode.value = next;
  getAndroidBridge()?.setShuffleMode(next);
  showToast(next === "on" ? "随机播放已开启" : "顺序播放");
};

const handleSeekStart = (): void => {
  isSeekingUi.value = true;
  seekPreviewMs.value = positionMs.value;
  setSeeking(true);
};

const handleSeekInput = (e: Event): void => {
  seekPreviewMs.value = Number((e.target as HTMLInputElement).value);
};

const handleSeekEnd = (): void => {
  const targetMs = seekPreviewMs.value;
  isSeekingUi.value = false;
  positionMs.value = targetMs;
  clearLyricReturnTimer();
  showReturnToCurrent.value = false;
  setSeeking(false);
  setCurrentTime(targetMs, { force: true });
  amllRef.value?.lyricPlayer?.resetScroll();
  syncAmllTime(targetMs, true);
  getAndroidBridge()?.seek(targetMs);
};

const handleLyricSeek = (timeMs: number): void => {
  clearLyricReturnTimer();
  showReturnToCurrent.value = false;
  const engineTargetMs = Math.max(0, timeMs - lyricOffsetMs.value);
  positionMs.value = engineTargetMs;
  setCurrentTime(engineTargetMs, { force: true });
  amllRef.value?.lyricPlayer?.resetScroll();
  syncAmllTime(engineTargetMs, true);
  getAndroidBridge()?.seek(engineTargetMs);
};

// 发现页与搜索
const loadPlaylists = async (): Promise<void> => {
  if (playlists.value.length > 0 || loadingPlaylists.value) return;
  loadingPlaylists.value = true;
  try {
    playlists.value = await fetchNcmPlaylists(18);
  } catch {
    showToast("加载推荐歌单失败");
  } finally {
    loadingPlaylists.value = false;
  }
};

const openPlaylist = async (pl: OnlinePlaylist): Promise<void> => {
  activePlaylist.value = pl;
  activePlaylistTracks.value = [];
  loadingPlaylistTracks.value = true;
  try {
    activePlaylistTracks.value = await fetchNcmPlaylistTracks(pl.id);
  } catch {
    showToast("加载歌单曲目失败");
  } finally {
    loadingPlaylistTracks.value = false;
  }
};

const runSearch = async (): Promise<void> => {
  const kw = searchQuery.value.trim();
  if (!kw) return;
  hasSearched.value = true;
  searching.value = true;
  try {
    searchResults.value = await searchOnline(kw, searchPlatform.value);
  } catch {
    showToast("搜索失败，请检查网络");
  } finally {
    searching.value = false;
  }
};

const clearSearch = (): void => {
  searchQuery.value = "";
  searchResults.value = [];
  hasSearched.value = false;
};

const browseCategory = (keyword: string): void => {
  searchQuery.value = keyword;
  void runSearch();
};

watch(activeTab, (tab) => {
  if (tab === "discover") void loadPlaylists();
  if (tab === "account") {
    refreshLocalCollections();
    refreshPlayStats();
    refreshDownloads();
    if (ncmLoggedIn.value && !ncmProfile.value && !loadingAccount.value) {
      void loadNcmAccountData();
    }
  }
});

watch(playerExpanded, () => {
  syncFftActive();
});

// DSP 与手动导入
const handlePickAudio = (): void => {
  activeDrawer.value = "none";
  getAndroidBridge()?.pickAudio();
};

const handlePickLyric = (): void => {
  activeDrawer.value = "none";
  getAndroidBridge()?.pickLyric();
};

const handleLoadUrl = (): void => {
  const url = urlInput.value.trim();
  if (!url) return;
  loadingTrack.value = true;
  activeDrawer.value = "none";
  playerExpanded.value = true;
  getAndroidBridge()?.loadUrl(url);
};

const handlePasteLyric = (): void => {
  if (applyRawLyric(pasteLyricInput.value, "手动粘贴", undefined, undefined, undefined, { saveHistory: true })) {
    pasteLyricInput.value = "";
    playerCenterMode.value = "lyric";
    activeDrawer.value = "none";
    showToast("歌词已应用（可在菜单回滚）");
  } else {
    showToast("无法识别粘贴的歌词格式");
  }
};

const toggleEq = (): void => {
  const next = !eqEnabled.value;
  eqEnabled.value = next;
  getAndroidBridge()?.setEqualizerEnabled(next);
};

const applyEqPreset = (gains: number[]): void => {
  eqBands.value = [...gains];
  eqEnabled.value = true;
  const bridge = getAndroidBridge();
  bridge?.setEqualizerEnabled(true);
  bridge?.setEqualizerBands(JSON.stringify(gains));
};

const updateEqBand = (index: number, value: number): void => {
  eqBands.value[index] = value;
  if (!eqEnabled.value) {
    eqEnabled.value = true;
    getAndroidBridge()?.setEqualizerEnabled(true);
  }
  getAndroidBridge()?.setEqualizerBands(JSON.stringify(eqBands.value));
};

const toggleNormalization = (): void => {
  const next = !normalizationEnabled.value;
  normalizationEnabled.value = next;
  getAndroidBridge()?.setNormalizationEnabled(next);
};

const setSpeedValue = (val: number): void => {
  speed.value = val;
  syncPlaybackSpeed(val);
  getAndroidBridge()?.setSpeed(val);
};

const setPitchValue = (val: number): void => {
  pitch.value = val;
  getAndroidBridge()?.setPitch(val);
};

const updateSpeed = (e: Event): void => {
  setSpeedValue(Number((e.target as HTMLInputElement).value));
};

const updatePitch = (e: Event): void => {
  setPitchValue(Number((e.target as HTMLInputElement).value));
};

/** 轻量 Canvas 频谱动画循环（仅全屏+播放+开启频谱时运行） */
const drawSpectrum = (timestamp: number): void => {
  spectrumRaf = 0;
  if (!showSpectrum.value || !isPlaying.value || !playerExpanded.value || document.hidden) return;
  if (timestamp - lastSpectrumDrawAt >= 48) {
    lastSpectrumDrawAt = timestamp;
    const canvas = spectrumCanvas.value;
    if (canvas) {
      const ctx = canvas.getContext("2d");
      const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
      const width = canvas.clientWidth;
      const height = canvas.clientHeight;
      if (width > 0 && height > 0 && ctx) {
        const targetW = Math.round(width * dpr);
        const targetH = Math.round(height * dpr);
        if (canvas.width !== targetW || canvas.height !== targetH) {
          canvas.width = targetW;
          canvas.height = targetH;
          cachedGradient = null;
        }
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        ctx.clearRect(0, 0, width, height);
        if (!cachedGradient || cachedGradientHeight !== height) {
          cachedGradient = ctx.createLinearGradient(0, height, 0, 0);
          cachedGradient.addColorStop(0, "rgba(255, 255, 255, 0.2)");
          cachedGradient.addColorStop(1, "rgba(255, 255, 255, 0.78)");
          cachedGradientHeight = height;
        }
        ctx.fillStyle = cachedGradient;
        const count = smoothLevels.length;
        const step = Math.max(1, Math.floor(latestFft.length / count));
        const gap = 3;
        const barW = Math.max(2, (width - gap * (count - 1)) / count);
        for (let i = 0; i < count; i++) {
          let target = 0.06;
          if (latestFft.length > 0) {
            let sum = 0;
            const start = i * step;
            const end = Math.min(latestFft.length, start + step);
            for (let j = start; j < end; j++) sum += latestFft[j] || 0;
            const avg = end > start ? sum / (end - start) : 0;
            target = Math.min(1, Math.max(0.06, avg * 2.4));
          }
          smoothLevels[i] = smoothLevels[i] * 0.65 + target * 0.35;
          const barH = Math.max(2, smoothLevels[i] * height);
          ctx.fillRect(i * (barW + gap), height - barH, barW, barH);
        }
      }
    }
  }
  spectrumRaf = requestAnimationFrame(drawSpectrum);
};

// 全屏播放器真跟手下拉关闭手势（阻尼位移 + 速度判定）
const npDragY = ref(0);
const npDragging = ref(false);
let sheetDragStartY = 0;
let sheetDragStartAt = 0;
const onPlayerHeaderTouchStart = (e: TouchEvent): void => {
  sheetDragStartY = e.touches[0]?.clientY ?? 0;
  sheetDragStartAt = performance.now();
  npDragging.value = true;
};
const onPlayerHeaderTouchMove = (e: TouchEvent): void => {
  if (!npDragging.value) return;
  const curY = e.touches[0]?.clientY ?? sheetDragStartY;
  const delta = curY - sheetDragStartY;
  npDragY.value = delta > 0 ? delta * 0.92 : delta * 0.14;
};
const onPlayerHeaderTouchEnd = (e: TouchEvent): void => {
  const endY = e.changedTouches[0]?.clientY ?? sheetDragStartY;
  const delta = endY - sheetDragStartY;
  const elapsed = Math.max(1, performance.now() - sheetDragStartAt);
  const velocity = delta / elapsed; // px/ms
  npDragging.value = false;
  if (delta > 88 || (delta > 36 && velocity > 0.45)) {
    npDragY.value = 0;
    triggerHaptic("tick");
    playerExpanded.value = false;
    return;
  }
  npDragY.value = 0;
};

const handleBackPressed = (): boolean => {
  if (activeDrawer.value !== "none") {
    activeDrawer.value = "none";
    return true;
  }
  if (playerExpanded.value) {
    playerExpanded.value = false;
    return true;
  }
  if (activeTab.value === "account") {
    if (showSettingsPage.value) {
      if (settingsSection.value !== "home") {
        settingsSection.value = "home";
        return true;
      }
      showSettingsPage.value = false;
      return true;
    }
    if (accountSubView.value !== "none") {
      accountSubView.value = "none";
      accountPlaylist.value = null;
      activeLocalPlaylist.value = null;
      return true;
    }
    if (accountPlaylist.value) {
      accountPlaylist.value = null;
      return true;
    }
  }
  if (activeTab.value === "discover" && activePlaylist.value) {
    activePlaylist.value = null;
    return true;
  }
  if (activeTab.value === "library") {
    if (selectedGroupKey.value) {
      selectedGroupKey.value = null;
      return true;
    }
    if (librarySubOpen.value) {
      librarySubOpen.value = false;
      return true;
    }
  }
  return false;
};

const onVisibilityChange = (): void => {
  syncFftActive();
};

onMounted(() => {
  loadCachedLibrary();
  document.addEventListener("visibilitychange", onVisibilityChange);
  window.__SPLAYER_BACK__ = handleBackPressed;
  window.__SPLAYER_SAFE_AREA__ = (topPx: number, bottomPx: number) => {
    safeTop.value = Math.max(0, topPx);
    safeBottom.value = Math.max(0, bottomPx);
  };
  window.__SPLAYER_TRACK__ = (payload: NativeTrackMeta) => applyTrackMeta(payload);
  window.__SPLAYER_QUEUE__ = (payload: NativeQueueState) => applyQueueState(payload);
  window.__SPLAYER_PERMISSION__ = (granted: boolean) => {
    hasAudioPermission.value = granted;
    if (granted) scanning.value = true;
  };
  window.__SPLAYER_LIBRARY__ = (payload) => {
    scanning.value = false;
    const list = mapScannedTracks(payload.tracks ?? []);
    libraryTracks.value = list;
    try {
      localStorage.setItem(LIBRARY_CACHE_KEY, JSON.stringify(list));
    } catch {
      // 忽略超限
    }
    showToast(`已扫描 ${list.length} 首本地歌曲`);
  };
  window.__SPLAYER_LYRIC__ = (content: string, fileName: string) => {
    if (applyRawLyric(content, fileName || "外置歌词", undefined, undefined, undefined, { saveHistory: true })) {
      playerCenterMode.value = "lyric";
      showToast(`已加载歌词：${fileName}（可回滚）`);
    } else {
      showToast(`无法解析歌词文件: ${fileName}`);
    }
  };
  window.__SPLAYER_ERROR__ = (msg: string) => {
    loadingTrack.value = false;
    errorText.value = msg;
    showToast(msg);
  };
  window.__SPLAYER_STATE__ = (payload: NativePlaybackState) => applyPlaybackState(payload);
  window.__SPLAYER_NATIVE_SETTINGS__ = (payload) => {
    if (typeof payload.fadeEnabled === "boolean") fadeEnabled.value = payload.fadeEnabled;
    if (typeof payload.fadeDuration === "number") fadeDurationMs.value = payload.fadeDuration;
    if (typeof payload.pauseOnDeviceSwitch === "boolean") {
      pauseOnDeviceSwitch.value = payload.pauseOnDeviceSwitch;
    }
    if (typeof payload.rememberLastTrack === "boolean") {
      rememberLastTrack.value = payload.rememberLastTrack;
    }
    if (typeof payload.duckOnFocusLoss === "boolean") {
      duckOnFocusLoss.value = payload.duckOnFocusLoss;
    }
    if (payload.songCache) songCacheConfig.value = payload.songCache;
    if (payload.appInfo) appInfo.value = payload.appInfo;
  };
  window.__SPLAYER_NCM_AUTH__ = (cookie: string) => {
    if (cookie.includes("MUSIC_U=")) {
      ncmLoggedIn.value = true;
      showToast("NCM 登录成功，正在同步歌单…");
      void loadNcmAccountData();
    } else {
      ncmLoggedIn.value = false;
      ncmProfile.value = null;
      ncmPlaylists.value = [];
      ncmLikeIds.value = new Set();
    }
  };
  window.__SPLAYER_LIKE_TOGGLED__ = (item: MobileQueueItem, liked: boolean) => {
    refreshLocalCollections();
    if (accountSubView.value === "localFavorites") {
      accountPlaylistTracks.value = localFavoritesList.value;
    }
    if (item.source === "ncm" && ncmLoggedIn.value && item.songId) {
      void setNcmLike(item.songId, liked).then((ok) => {
        if (ok) {
          const next = new Set(ncmLikeIds.value);
          if (liked) next.add(item.songId!);
          else next.delete(item.songId!);
          ncmLikeIds.value = next;
        }
      });
    }
    showToast(liked ? "已喜欢" : "已取消喜欢");
  };
  window.__SPLAYER_DOWNLOADS__ = (list: NativeDownloadItem[]) => {
    downloads.value = Array.isArray(list) ? list : [];
  };

  const rawInit = getAndroidBridge()?.getInitialState();
  if (rawInit) {
    try {
      const parsed = JSON.parse(rawInit) as {
        safeTop?: number;
        safeBottom?: number;
        hasAudioPermission?: boolean;
        ncmLoggedIn?: boolean;
        ncmQuality?: string;
        ncmAllowFallback?: boolean;
        ncmAllowTrial?: boolean;
        fadeEnabled?: boolean;
        fadeDuration?: number;
        pauseOnDeviceSwitch?: boolean;
        rememberLastTrack?: boolean;
        duckOnFocusLoss?: boolean;
        songCache?: NativeSongCacheConfig;
        appInfo?: NativeAppInfo;
        track?: NativeTrackMeta | null;
        queue?: NativeQueueState | null;
        state?: NativePlaybackState | null;
      };
      if (typeof parsed.safeTop === "number") safeTop.value = parsed.safeTop;
      if (typeof parsed.safeBottom === "number") safeBottom.value = parsed.safeBottom;
      if (typeof parsed.hasAudioPermission === "boolean") {
        hasAudioPermission.value = parsed.hasAudioPermission;
      }
      if (typeof parsed.ncmQuality === "string" && parsed.ncmQuality) {
        ncmQuality.value = parsed.ncmQuality;
      }
      if (typeof parsed.ncmAllowFallback === "boolean") {
        ncmAllowFallback.value = parsed.ncmAllowFallback;
      }
      if (typeof parsed.ncmAllowTrial === "boolean") {
        ncmAllowTrial.value = parsed.ncmAllowTrial;
      }
      if (typeof parsed.fadeEnabled === "boolean") {
        fadeEnabled.value = parsed.fadeEnabled;
      }
      if (typeof parsed.fadeDuration === "number") {
        fadeDurationMs.value = parsed.fadeDuration;
      }
      if (typeof parsed.pauseOnDeviceSwitch === "boolean") {
        pauseOnDeviceSwitch.value = parsed.pauseOnDeviceSwitch;
      }
      if (typeof parsed.rememberLastTrack === "boolean") {
        rememberLastTrack.value = parsed.rememberLastTrack;
      }
      if (typeof parsed.duckOnFocusLoss === "boolean") {
        duckOnFocusLoss.value = parsed.duckOnFocusLoss;
      }
      if (parsed.songCache) songCacheConfig.value = parsed.songCache;
      if (parsed.appInfo) appInfo.value = parsed.appInfo;
      if (parsed.ncmLoggedIn) {
        ncmLoggedIn.value = true;
        void loadNcmAccountData();
      }
      if (parsed.queue) applyQueueState(parsed.queue);
      if (parsed.track) applyTrackMeta(parsed.track);
      if (parsed.state) applyPlaybackState(parsed.state);
    } catch (err) {
      console.warn("[mobile] 解析初始状态失败:", err);
    }
  }
  refreshCacheStats();
  refreshLocalCollections();
  refreshDownloads();
  refreshPlayStats();

  if (hasAudioPermission.value && libraryTracks.value.length === 0) {
    scanning.value = true;
    getAndroidBridge()?.scanLocalMusic();
  }
});

onUnmounted(() => {
  document.removeEventListener("visibilitychange", onVisibilityChange);
  clearLyricReturnTimer();
  if (toastTimer) clearTimeout(toastTimer);
  if (heartAnimTimer) clearTimeout(heartAnimTimer);
  if (spectrumRaf !== 0) cancelAnimationFrame(spectrumRaf);
  delete window.__SPLAYER_BACK__;
  delete window.__SPLAYER_SAFE_AREA__;
  delete window.__SPLAYER_TRACK__;
  delete window.__SPLAYER_QUEUE__;
  delete window.__SPLAYER_LIBRARY__;
  delete window.__SPLAYER_PERMISSION__;
  delete window.__SPLAYER_LYRIC__;
  delete window.__SPLAYER_ERROR__;
  delete window.__SPLAYER_STATE__;
  delete window.__SPLAYER_NATIVE_SETTINGS__;
  delete window.__SPLAYER_NCM_AUTH__;
  delete window.__SPLAYER_LIKE_TOGGLED__;
  delete window.__SPLAYER_DOWNLOADS__;
});
</script>

<template>
  <div
    class="am-shell"
    :class="{
      'compact-list': mobilePrefs.songListStyle === 'compact',
      'reduce-motion': mobilePrefs.reduceMotion,
    }"
  >
    <!-- 主内容滚动视图 -->
    <div
      ref="viewportRef"
      class="am-viewport"
      :class="{ recessed: playerExpanded }"
      :style="{
        paddingTop: `${Math.max(8, safeTop)}px`,
        paddingBottom: `${hasTrack ? 132 + safeBottom : 68 + safeBottom}px`,
      }"
    >
      <Transition name="am-tab">
      <!-- ==================== Tab 1: 资料库（Apple Music 经典结构） ==================== -->
      <section v-if="activeTab === 'library'" key="library" class="am-page">
        <div class="am-push-stack">
        <Transition
          :name="libNavDir"
          @before-leave="onBeforeNavLeave"
          @after-leave="onAfterNavLeave"
        >
        <!-- 二级页面：分组详情（专辑 / 歌手 / 文件夹） -->
        <div v-if="librarySubOpen && selectedGroupKey" :key="libViewKey" class="am-nav-pane">
          <div class="am-nav-bar">
            <button class="am-nav-back" @click="handleLibraryBack">
              <MobileIcon name="back" :size="20" />
              <span>{{ libraryViewTitle }}</span>
            </button>
          </div>

          <div class="am-hero">
            <div class="am-hero-art-wrap" :class="{ round: libraryView === 'artists' }">
              <img v-if="selectedGroupCover" :src="selectedGroupCover" alt="" class="am-hero-art" />
              <div v-else class="am-hero-art placeholder">
                <MobileIcon
                  :name="libraryView === 'folders' ? 'folder' : libraryView === 'artists' ? 'user' : 'disc'"
                  :size="56"
                />
              </div>
            </div>
            <h2 class="am-hero-title">{{ selectedGroupTitle }}</h2>
            <p class="am-hero-subtitle">{{ selectedGroupSubtitle }}</p>
            <p class="am-hero-meta">{{ activeGroupTracks.length }} 首歌曲</p>
            <div class="am-action-pair">
              <button class="am-tint-btn" @click="playTrackList(activeGroupTracks, 0)">
                <MobileIcon name="play" :size="16" />
                <span>播放</span>
              </button>
              <button class="am-tint-btn" @click="playShuffledList(activeGroupTracks)">
                <MobileIcon name="shuffle" :size="16" />
                <span>随机</span>
              </button>
            </div>
          </div>

          <div class="am-list">
            <div
              v-for="(item, idx) in activeGroupTracks"
              :key="item.id"
              class="am-track-row"
              :class="{ current: currentQueueItem?.id === item.id }"
              @click="playTrackByBehavior(activeGroupTracks, idx, 'list')"
            >
              <span class="am-track-num">{{ idx + 1 }}</span>
              <div class="am-track-body">
                <div class="am-track-title">{{ item.title }}</div>
                <div class="am-track-sub">{{ item.artist }}</div>
              </div>
              <span class="am-track-dur">{{ formatDurationSec(item.duration) }}</span>
              <button class="am-row-action" title="加入队列" @click.stop="enqueueTrack(item)">
                <MobileIcon name="plus" :size="17" />
              </button>
            </div>
          </div>
        </div>

        <!-- 二级页面：歌曲 / 专辑网格 / 歌手 / 文件夹 -->
        <div v-else-if="librarySubOpen" :key="libViewKey" class="am-nav-pane">
          <div class="am-nav-bar">
            <button class="am-nav-back" @click="handleLibraryBack">
              <MobileIcon name="back" :size="20" />
              <span>资料库</span>
            </button>
            <button v-if="libraryView === 'songs'" class="am-nav-text-action" @click="triggerScan">
              重新扫描
            </button>
          </div>
          <h1 class="am-large-title sub">{{ libraryViewTitle }}</h1>

          <div v-if="scanning" class="am-status-note">正在扫描本地音乐…</div>

          <!-- 全部歌曲 -->
          <template v-if="libraryView === 'songs'">
            <div v-if="visibleLibraryTracks.length > 0" class="am-action-pair inline">
              <button class="am-tint-btn" @click="playTrackList(visibleLibraryTracks, 0)">
                <MobileIcon name="play" :size="16" />
                <span>播放</span>
              </button>
              <button class="am-tint-btn" @click="playShuffledList(visibleLibraryTracks)">
                <MobileIcon name="shuffle" :size="16" />
                <span>随机</span>
              </button>
            </div>
            <div v-if="visibleLibraryTracks.length === 0 && !scanning" class="am-empty">
              <p>还没有本地歌曲</p>
              <button class="am-solid-btn" @click="triggerScan">扫描本地音乐</button>
            </div>
            <div v-else class="am-list">
              <div
                v-for="(item, idx) in visibleLibraryTracks"
                :key="item.id"
                class="am-track-row"
                :class="{ current: currentQueueItem?.id === item.id }"
                @click="playTrackByBehavior(visibleLibraryTracks, idx, 'list')"
              >
                <div class="am-row-art">
                  <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
                  <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
                </div>
                <div class="am-track-body">
                  <div class="am-track-title">{{ item.title }}</div>
                  <div class="am-track-sub">{{ item.artist }}</div>
                </div>
                <button class="am-row-action" title="加入队列" @click.stop="enqueueTrack(item)">
                  <MobileIcon name="plus" :size="17" />
                </button>
              </div>
            </div>
          </template>

          <!-- 专辑网格 -->
          <div v-else-if="libraryView === 'albums'" class="am-album-grid">
            <div
              v-for="group in albumGroups"
              :key="group.key"
              class="am-album-card"
              @click="openLibraryGroup(group)"
            >
              <div class="am-album-art-wrap">
                <img v-if="group.coverUrl" :src="group.coverUrl" loading="lazy" alt="" class="am-album-art" />
                <div v-else class="am-album-art placeholder">
                  <MobileIcon name="disc" :size="36" />
                </div>
              </div>
              <div class="am-album-title">{{ group.title }}</div>
              <div class="am-album-artist">{{ group.subtitle }}</div>
            </div>
          </div>

          <!-- 歌手 / 文件夹 -->
          <div v-else class="am-list">
            <div
              v-for="group in libraryGroups"
              :key="group.key"
              class="am-track-row"
              @click="openLibraryGroup(group)"
            >
              <div class="am-row-art" :class="{ round: libraryView === 'artists' }">
                <img v-if="group.coverUrl" :src="group.coverUrl" loading="lazy" alt="" />
                <MobileIcon
                  v-else
                  :name="libraryView === 'folders' ? 'folder' : 'user'"
                  :size="20"
                  class="am-art-placeholder-icon"
                />
              </div>
              <div class="am-track-body">
                <div class="am-track-title">{{ group.title }}</div>
                <div class="am-track-sub">{{ group.tracks.length }} 首歌曲</div>
              </div>
              <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
            </div>
          </div>
        </div>

        <!-- 一级首页：Apple Music 经典资料库 -->
        <div v-else :key="'lib-root'" class="am-nav-pane">
          <header class="am-top-bar">
            <div class="am-top-spacer" />
            <div class="am-top-actions">
              <button class="am-text-red-btn" @click="handlePickAudio">导入</button>
              <button class="am-icon-red-btn" :class="{ spinning: scanning }" title="扫描" @click="triggerScan">
                <MobileIcon name="refresh" :size="20" />
              </button>
            </div>
          </header>
          <h1 class="am-large-title">资料库</h1>

          <!-- 分类导航列表 -->
          <div class="am-category-list">
            <button class="am-category-row" @click="openLibraryCategory('songs')">
              <span class="am-cat-icon"><MobileIcon name="music" :size="21" /></span>
              <span class="am-cat-body">
                <span class="am-cat-label">歌曲</span>
                <span class="am-cat-count">{{ visibleLibraryTracks.length || "" }}</span>
                <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
              </span>
            </button>
            <button class="am-category-row" @click="openLibraryCategory('albums')">
              <span class="am-cat-icon"><MobileIcon name="disc" :size="21" /></span>
              <span class="am-cat-body">
                <span class="am-cat-label">专辑</span>
                <span class="am-cat-count">{{ albumGroups.length || "" }}</span>
                <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
              </span>
            </button>
            <button class="am-category-row" @click="openLibraryCategory('artists')">
              <span class="am-cat-icon"><MobileIcon name="user" :size="21" /></span>
              <span class="am-cat-body">
                <span class="am-cat-label">歌手</span>
                <span class="am-cat-count">{{ artistGroups.length || "" }}</span>
                <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
              </span>
            </button>
            <button class="am-category-row last" @click="openLibraryCategory('folders')">
              <span class="am-cat-icon"><MobileIcon name="folder" :size="21" /></span>
              <span class="am-cat-body">
                <span class="am-cat-label">文件夹</span>
                <span class="am-cat-count">{{ folderGroups.length || "" }}</span>
                <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
              </span>
            </button>
          </div>

          <div v-if="scanning" class="am-status-note">正在扫描本地音频…</div>

          <!-- 未授权空态 -->
          <div v-if="!hasAudioPermission && libraryTracks.length === 0" class="am-onboard">
            <div class="am-onboard-icon">
              <MobileIcon name="library" :size="36" />
            </div>
            <h2 class="am-onboard-title">你的本地音乐资料库</h2>
            <p class="am-onboard-desc">允许访问音频文件后，将自动扫描 FLAC、MP3、M4A 标签与高清封面</p>
            <button class="am-solid-btn" @click="triggerScan">允许访问本地音乐</button>
            <button class="am-link-btn" @click="handlePickAudio">选择单个音频文件</button>
          </div>

          <!-- 最近添加（2 列干净方形专辑封面网格） -->
          <template v-else-if="recentAlbums.length > 0">
            <div class="am-section-head">
              <h2 class="am-section-title">最近添加</h2>
            </div>
            <div class="am-album-grid">
              <div
                v-for="alb in recentAlbums"
                :key="alb.key"
                class="am-album-card"
                @click="openRecentAlbum(alb)"
              >
                <div class="am-album-art-wrap">
                  <img v-if="alb.coverUrl" :src="alb.coverUrl" loading="lazy" alt="" class="am-album-art" />
                  <div v-else class="am-album-art placeholder">
                    <MobileIcon name="disc" :size="36" />
                  </div>
                </div>
                <div class="am-album-title">{{ alb.title }}</div>
                <div class="am-album-artist">{{ alb.subtitle }}</div>
              </div>
            </div>
          </template>

          <div v-else-if="!scanning" class="am-empty">
            <p>未扫描到音频文件</p>
            <button class="am-solid-btn" @click="triggerScan">重新扫描</button>
          </div>
        </div>
        </Transition>
        </div>
      </section>

      <!-- ==================== Tab 2: 发现（Apple Music 现在就听 / 精选推荐） ==================== -->
      <section v-else-if="activeTab === 'discover'" key="discover" class="am-page">
        <div class="am-push-stack">
        <Transition
          :name="discoverNavDir"
          @before-leave="onBeforeNavLeave"
          @after-leave="onAfterNavLeave"
        >
        <!-- 歌单详情（Apple Music 居中大封面 + 环境底光） -->
        <div v-if="activePlaylist" :key="`pl-${activePlaylist.id}`" class="am-nav-pane">
          <div class="am-playlist-backdrop">
            <img v-if="activePlaylist.coverUrl" :src="activePlaylist.coverUrl" alt="" />
            <div class="am-playlist-backdrop-fade" />
          </div>

          <div class="am-nav-bar relative">
            <button class="am-nav-back" @click="activePlaylist = null">
              <MobileIcon name="back" :size="20" />
              <span>发现</span>
            </button>
          </div>

          <div class="am-hero relative">
            <div class="am-hero-art-wrap">
              <img :src="activePlaylist.coverUrl" alt="" class="am-hero-art" />
            </div>
            <h2 class="am-hero-title">{{ activePlaylist.name }}</h2>
            <p class="am-hero-subtitle">NCM 精选歌单</p>
            <p class="am-hero-meta">
              {{ formatPlayCount(activePlaylist.playCount) }}次播放
              <template v-if="activePlaylistTracks.length > 0"> · {{ activePlaylistTracks.length }} 首歌曲</template>
            </p>
            <div v-if="activePlaylistTracks.length > 0" class="am-action-pair">
              <button class="am-tint-btn" @click="playTrackList(activePlaylistTracks, 0)">
                <MobileIcon name="play" :size="16" />
                <span>播放</span>
              </button>
              <button class="am-tint-btn" @click="playShuffledList(activePlaylistTracks)">
                <MobileIcon name="shuffle" :size="16" />
                <span>随机</span>
              </button>
            </div>
          </div>

          <div v-if="loadingPlaylistTracks" class="am-status-note relative">正在加载歌单…</div>
          <div v-else class="am-list relative">
            <div
              v-for="(item, idx) in activePlaylistTracks"
              :key="item.id"
              class="am-track-row"
              :class="{ current: currentQueueItem?.id === item.id }"
              @click="playTrackByBehavior(activePlaylistTracks, idx, 'list')"
            >
              <div class="am-row-art">
                <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
                <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
              </div>
              <div class="am-track-body">
                <div class="am-track-title">{{ item.title }}</div>
                <div class="am-track-sub">{{ item.artist }}</div>
              </div>
              <button class="am-row-action" title="加入队列" @click.stop="enqueueTrack(item)">
                <MobileIcon name="plus" :size="17" />
              </button>
            </div>
          </div>
        </div>

        <!-- 发现首页 -->
        <div v-else key="discover-root" class="am-nav-pane">
          <header class="am-top-bar">
            <div class="am-top-spacer" />
            <button
              class="am-icon-red-btn"
              :class="{ spinning: loadingPlaylists }"
              title="刷新"
              @click="playlists = []; loadPlaylists()"
            >
              <MobileIcon name="refresh" :size="20" />
            </button>
          </header>
          <h1 class="am-large-title">发现</h1>

          <div v-if="loadingPlaylists" class="am-status-note">正在加载精选推荐…</div>

          <template v-else-if="playlists.length > 0">
            <!-- 横向编辑精选卡片（Apple Music Top Picks） -->
            <div class="am-section-head">
              <h2 class="am-section-title">为你推荐</h2>
            </div>
            <div class="am-carousel">
              <div
                v-for="pl in heroPlaylists"
                :key="pl.id"
                class="am-editorial-card"
                @click="openPlaylist(pl)"
              >
                <div class="am-editorial-kicker">NCM 精选歌单</div>
                <div class="am-editorial-heading">{{ pl.name }}</div>
                <div class="am-editorial-art-wrap">
                  <img :src="pl.coverUrl" loading="lazy" alt="" class="am-editorial-art" />
                </div>
              </div>
            </div>

            <!-- 2 列纯封面推荐网格 -->
            <div class="am-section-head">
              <h2 class="am-section-title">热门歌单</h2>
            </div>
            <div class="am-album-grid">
              <div
                v-for="pl in gridPlaylists"
                :key="pl.id"
                class="am-album-card"
                @click="openPlaylist(pl)"
              >
                <div class="am-album-art-wrap">
                  <img :src="pl.coverUrl" loading="lazy" alt="" class="am-album-art" />
                </div>
                <div class="am-album-title two-line">{{ pl.name }}</div>
                <div class="am-album-artist">{{ formatPlayCount(pl.playCount) }}次播放</div>
              </div>
            </div>
          </template>
        </div>
        </Transition>
        </div>
      </section>

      <!-- ==================== Tab 3: 搜索（Apple Music 搜索 + 浏览类别） ==================== -->
      <section v-else-if="activeTab === 'search'" key="search" class="am-page">
        <div class="am-top-spacer-lg" />
        <h1 class="am-large-title">搜索</h1>

        <div class="am-search-box">
          <MobileIcon name="search" :size="17" class="am-search-icon" />
          <input
            v-model="searchQuery"
            type="search"
            class="am-search-input"
            placeholder="艺人、歌曲、专辑"
            enterkeyhint="search"
            @keyup.enter="runSearch"
          />
          <button v-if="searchQuery" class="am-search-clear" title="清除" @click="clearSearch">
            <MobileIcon name="close" :size="12" />
          </button>
        </div>

        <div class="am-segmented">
          <button
            v-for="p in ([
              { key: 'all', label: '全部' },
              { key: 'ncm', label: 'NCM' },
              { key: 'qm', label: 'QM' },
              { key: 'kg', label: 'KG' },
            ] as const)"
            :key="p.key"
            class="am-seg-item"
            :class="{ active: searchPlatform === p.key }"
            @click="searchPlatform = p.key; if (searchQuery.trim()) runSearch()"
          >
            {{ p.label }}
          </button>
        </div>

        <div v-if="searching" class="am-status-note">正在搜索…</div>

        <!-- 空态：Apple Music 风格浏览类别瓷砖 -->
        <template v-else-if="!hasSearched">
          <div class="am-section-head compact">
            <h2 class="am-section-title">浏览类别</h2>
          </div>
          <div class="am-browse-grid">
            <button
              v-for="cat in BROWSE_CATEGORIES"
              :key="cat.label"
              class="am-browse-tile"
              :style="{ background: cat.gradient }"
              @click="browseCategory(cat.keyword)"
            >
              <span class="am-browse-label">{{ cat.label }}</span>
            </button>
          </div>
        </template>

        <div v-else-if="searchResults.length === 0" class="am-empty">
          <p>未找到与“{{ searchQuery }}”相关的结果</p>
        </div>

        <div v-else class="am-list">
          <div
            v-for="(item, idx) in searchResults"
            :key="item.id"
            class="am-track-row"
            :class="{ current: currentQueueItem?.id === item.id }"
            @click="playTrackByBehavior(searchResults, idx, 'search')"
          >
            <div class="am-row-art">
              <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
              <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
            </div>
            <div class="am-track-body">
              <div class="am-track-title">{{ item.title }}</div>
              <div class="am-track-sub">歌曲 · {{ item.artist }} · {{ platformLabel(item.source) }}</div>
            </div>
            <button class="am-row-action" title="加入队列" @click.stop="enqueueTrack(item)">
              <MobileIcon name="plus" :size="17" />
            </button>
          </div>
        </div>
      </section>

      <!-- ==================== Tab 4: 我的（NCM 账号 + 喜欢 + 歌单 + 设置入口） ==================== -->
      <section v-else key="account" class="am-page">
        <div class="am-push-stack">
        <Transition
          :name="accountNavDir"
          @before-leave="onBeforeNavLeave"
          @after-leave="onAfterNavLeave"
        >
        <!-- 二级页面：重构后的 Apple Music 风格设置 -->
        <div v-if="showSettingsPage" key="settings" class="am-nav-pane">
          <MobileSettings
            v-model:section="settingsSection"
            :prefs="mobilePrefs"
            :fade-enabled="fadeEnabled"
            :fade-duration-ms="fadeDurationMs"
            :normalization-enabled="normalizationEnabled"
            :eq-enabled="eqEnabled"
            :speed="speed"
            :pitch="pitch"
            :pause-on-device-switch="pauseOnDeviceSwitch"
            :remember-last-track="rememberLastTrack"
            :duck-on-focus-loss="duckOnFocusLoss"
            :ncm-logged-in="ncmLoggedIn"
            :ncm-nickname="ncmProfile?.nickname || ''"
            :ncm-quality-label="ncmQualityLabel"
            :ncm-actual-quality-text="ncmActualQualityText"
            :ncm-allow-fallback="ncmAllowFallback"
            :ncm-allow-trial="ncmAllowTrial"
            :library-count="libraryTracks.length"
            :song-cache-config="songCacheConfig"
            :cache-stats="cacheStats"
            :app-info="appInfo"
            @exit="showSettingsPage = false; settingsSection = 'home'"
            @apply-power-mode="applyPowerMode"
            @toggle-spectrum="toggleSpectrum"
            @patch-pref="patchMobilePref"
            @update-fade="updateFadeConfig"
            @toggle-normalization="toggleNormalization"
            @toggle-eq="toggleEq"
            @open-dsp="activeDrawer = 'dsp'"
            @update-speed="setSpeedValue"
            @update-pitch="setPitchValue"
            @toggle-pause-device="togglePauseOnDeviceSwitch"
            @toggle-remember-track="toggleRememberLastTrack"
            @toggle-duck-focus="toggleDuckOnFocusLoss"
            @open-quality="activeDrawer = 'quality'"
            @toggle-ncm-fallback="toggleNcmAllowFallback"
            @toggle-ncm-trial="toggleNcmAllowTrial"
            @open-login="openNcmWebLogin"
            @open-cookie="activeDrawer = 'cookie'"
            @open-lyric-sheet="openLyricSheet"
            @scan-local="triggerScan"
            @pick-audio="handlePickAudio"
            @open-url="activeDrawer = 'url'"
            @refresh-cache="refreshCacheStats"
            @refresh-app-info="refreshAppInfo"
            @update-song-cache="updateSongCacheConfig"
            @clear-cache="handleClearCache"
            @clear-library-index="handleClearLibraryIndex"
            @export-prefs="handleExportPrefs"
            @import-prefs="handleImportPrefs"
            @reset-prefs="handleResetPrefs"
          />
        </div>

        <!-- 二级页面：听歌统计与历史 -->
        <div v-else-if="accountSubView === 'stats'" key="stats" class="am-nav-pane">
          <MobileStatsView
            :data="playStatsData"
            :initial-tab="statsInitialTab"
            @back="accountSubView = 'none'"
            @refresh="refreshPlayStats"
            @play="(list, idx) => playTrackList(list, idx, true)"
          />
        </div>

        <!-- 二级页面：离线下载管理 -->
        <div v-else-if="accountSubView === 'downloads'" key="downloads" class="am-nav-pane">
          <MobileDownloadsView
            :items="downloads"
            @back="accountSubView = 'none'"
            @play="playDownloadedTrack"
            @retry="enqueueTrackDownload"
            @cancel="cancelDownloadTask"
            @delete="deleteDownloadTask"
          />
        </div>

        <!-- 二级页面：我的歌单 / 每日推荐 / 本地收藏 / 本地歌单详情 -->
        <div v-else-if="accountPlaylist" :key="`pl-${accountPlaylist.id}`" class="am-nav-pane">
          <div class="am-playlist-backdrop">
            <img v-if="accountPlaylist.coverUrl" :src="accountPlaylist.coverUrl" alt="" />
            <div class="am-playlist-backdrop-fade" />
          </div>

          <div class="am-nav-bar relative">
            <button
              class="am-nav-back"
              @click="
                accountPlaylist = null;
                accountSubView = 'none';
                activeLocalPlaylist = null;
              "
            >
              <MobileIcon name="back" :size="20" />
              <span>我的</span>
            </button>
            <button
              v-if="accountSubView === 'localPlaylist'"
              class="am-nav-text-action"
              @click="deleteCurrentLocalPlaylist"
            >
              删除歌单
            </button>
          </div>

          <div class="am-hero relative">
            <div class="am-hero-art-wrap">
              <img
                v-if="accountPlaylist.coverUrl && !accountPlaylist.isDaily"
                :src="accountPlaylist.coverUrl"
                alt=""
                class="am-hero-art"
              />
              <div v-else-if="accountPlaylist.isDaily" class="am-hero-art daily-hero-tile">
                <span class="daily-day">{{ new Date().getDate() }}</span>
                <span class="daily-cap">每日推荐</span>
              </div>
              <div v-else class="am-hero-art placeholder">
                <MobileIcon
                  :name="accountSubView === 'localFavorites' ? 'heart' : 'music'"
                  :size="56"
                />
              </div>
            </div>
            <h2 class="am-hero-title">{{ accountPlaylist.name }}</h2>
            <p class="am-hero-subtitle">{{ accountPlaylist.subtitle }}</p>
            <p v-if="accountPlaylistTracks.length > 0" class="am-hero-meta">
              {{ accountPlaylistTracks.length }} 首歌曲
            </p>
            <div v-if="accountPlaylistTracks.length > 0" class="am-action-pair">
              <button class="am-tint-btn" @click="playTrackList(accountPlaylistTracks, 0)">
                <MobileIcon name="play" :size="16" />
                <span>播放</span>
              </button>
              <button class="am-tint-btn" @click="playShuffledList(accountPlaylistTracks)">
                <MobileIcon name="shuffle" :size="16" />
                <span>随机</span>
              </button>
            </div>
          </div>

          <div v-if="loadingAccountTracks" class="am-status-note relative">正在加载曲目…</div>
          <div v-else-if="accountPlaylistTracks.length === 0" class="am-status-note relative">
            暂无歌曲
          </div>
          <div v-else class="am-list relative">
            <div
              v-for="(item, idx) in accountPlaylistTracks"
              :key="item.id"
              class="am-track-row"
              :class="{ current: currentQueueItem?.id === item.id }"
              @click="playTrackByBehavior(accountPlaylistTracks, idx, 'list')"
            >
              <div class="am-row-art">
                <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
                <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
              </div>
              <div class="am-track-body">
                <div class="am-track-title">{{ item.title }}</div>
                <div class="am-track-sub">{{ item.artist }}</div>
              </div>
              <button
                v-if="accountSubView === 'localFavorites' || accountSubView === 'localPlaylist'"
                class="am-row-action"
                title="移除"
                @click.stop="removeTrackFromCurrentLocalList(item)"
              >
                <MobileIcon name="trash" :size="16" />
              </button>
              <button class="am-row-action" title="加入队列" @click.stop="enqueueTrack(item)">
                <MobileIcon name="plus" :size="17" />
              </button>
            </div>
          </div>
        </div>

        <!-- 一级首页：我的账号与本机数据 -->
        <div v-else key="account-root" class="am-nav-pane">
          <header class="am-top-bar">
            <div class="am-top-spacer" />
            <div class="am-top-actions">
              <button
                v-if="ncmLoggedIn"
                class="am-icon-red-btn"
                :class="{ spinning: loadingAccount }"
                title="刷新"
                @click="loadNcmAccountData"
              >
                <MobileIcon name="refresh" :size="20" />
              </button>
              <button
                class="am-icon-red-btn"
                title="设置"
                @click="
                  settingsSection = 'home';
                  showSettingsPage = true;
                  refreshCacheStats();
                "
              >
                <MobileIcon name="settings" :size="21" />
              </button>
            </div>
          </header>
          <h1 class="am-large-title">我的</h1>

          <!-- 本机快捷入口（无论是否登录 NCM 均可用） -->
          <div class="am-quick-grid">
            <button class="am-quick-tile" @click="openStatsView('recent')">
              <MobileIcon name="history" :size="20" class="am-quick-ico red" />
              <div class="am-quick-text">
                <div class="am-quick-title">最近播放</div>
                <div class="am-quick-sub">{{ playStatsData.recent.length }} 首</div>
              </div>
            </button>
            <button class="am-quick-tile" @click="openStatsView('top')">
              <MobileIcon name="chart" :size="20" class="am-quick-ico purple" />
              <div class="am-quick-text">
                <div class="am-quick-title">听歌统计</div>
                <div class="am-quick-sub">{{ playStatsData.summary.totalPlayCount }} 次</div>
              </div>
            </button>
            <button class="am-quick-tile" @click="openDownloadsView">
              <MobileIcon name="download" :size="20" class="am-quick-ico blue" />
              <div class="am-quick-text">
                <div class="am-quick-title">离线下载</div>
                <div class="am-quick-sub">
                  {{
                    activeDownloadCount > 0
                      ? `${activeDownloadCount} 首下载中`
                      : `${doneDownloadCount} 首已下载`
                  }}
                </div>
              </div>
            </button>
            <button class="am-quick-tile" @click="openLocalFavorites">
              <MobileIcon name="heart" :size="20" class="am-quick-ico pink" />
              <div class="am-quick-text">
                <div class="am-quick-title">本地收藏</div>
                <div class="am-quick-sub">{{ localFavoritesList.length }} 首</div>
              </div>
            </button>
          </div>

          <!-- 本地自建歌单 -->
          <div class="am-section-head row">
            <h2 class="am-section-title">本地歌单</h2>
            <button
              class="am-text-red-btn"
              @click="
                playlistTargetTrack = null;
                newPlaylistName = '';
                activeDrawer = 'addToPlaylist';
              "
            >
              + 新建
            </button>
          </div>
          <div v-if="localPlaylists.length === 0" class="am-inline-empty">
            暂无本地歌单，点击右上角「+ 新建」或播放时收藏
          </div>
          <div v-else class="am-list">
            <div
              v-for="pl in localPlaylists"
              :key="pl.id"
              class="am-track-row"
              @click="openLocalPlaylistView(pl)"
            >
              <div class="am-row-art">
                <img v-if="pl.coverUrl" :src="pl.coverUrl" loading="lazy" alt="" />
                <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
              </div>
              <div class="am-track-body">
                <div class="am-track-title">{{ pl.name }}</div>
                <div class="am-track-sub">{{ pl.trackCount }} 首歌曲 · 本地</div>
              </div>
              <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
            </div>
          </div>

          <!-- 未登录态 -->
          <div v-if="!ncmLoggedIn" class="am-onboard compact">
            <div class="am-ncm-badge">NCM</div>
            <h2 class="am-onboard-title">登录你的 NCM 账号</h2>
            <p class="am-onboard-desc">同步我喜欢的音乐、每日推荐与个人歌单，并自动使用高音质播放直链</p>
            <button class="am-solid-btn" @click="openNcmWebLogin">网页登录 NCM</button>
            <button class="am-link-btn" @click="activeDrawer = 'cookie'">粘贴 Cookie 登录</button>
          </div>

          <!-- 已登录态 -->
          <template v-else>
            <div v-if="ncmProfile" class="am-profile-card">
              <img :src="ncmProfile.avatarUrl" alt="" class="am-profile-avatar" />
              <div class="am-profile-meta">
                <div class="am-profile-name">{{ ncmProfile.nickname }}</div>
                <div class="am-profile-sub">
                  <span>NCM 账号</span>
                  <span v-if="ncmProfile.vipType > 0" class="am-vip-tag">VIP</span>
                </div>
              </div>
            </div>
            <div v-else-if="loadingAccount" class="am-status-note">正在同步账号数据…</div>

            <!-- 每日推荐 & 我喜欢的音乐 双卡片 -->
            <div class="am-account-shortcuts">
              <button class="am-shortcut-card daily" @click="openDailyRecommend">
                <span class="am-shortcut-date">{{ new Date().getDate() }}</span>
                <div class="am-shortcut-info">
                  <div class="am-shortcut-title">每日推荐</div>
                  <div class="am-shortcut-sub">为你精选 30 首</div>
                </div>
              </button>

              <button
                v-if="likedPlaylist"
                class="am-shortcut-card liked"
                @click="openAccountPlaylist(likedPlaylist)"
              >
                <span class="am-shortcut-heart">
                  <MobileIcon name="heart" :size="26" />
                </span>
                <div class="am-shortcut-info">
                  <div class="am-shortcut-title">我喜欢的音乐</div>
                  <div class="am-shortcut-sub">{{ likedPlaylist.trackCount }} 首歌曲</div>
                </div>
              </button>
            </div>

            <!-- 创建的歌单 -->
            <template v-if="createdPlaylists.length > 0">
              <div class="am-section-head">
                <h2 class="am-section-title">创建的歌单</h2>
              </div>
              <div class="am-list">
                <div
                  v-for="pl in createdPlaylists"
                  :key="pl.id"
                  class="am-track-row"
                  @click="openAccountPlaylist(pl)"
                >
                  <div class="am-row-art">
                    <img v-if="pl.coverUrl" :src="pl.coverUrl" loading="lazy" alt="" />
                    <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
                  </div>
                  <div class="am-track-body">
                    <div class="am-track-title">{{ pl.name }}</div>
                    <div class="am-track-sub">{{ pl.trackCount }} 首歌曲</div>
                  </div>
                  <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
                </div>
              </div>
            </template>

            <!-- 收藏的歌单 -->
            <template v-if="subscribedPlaylists.length > 0">
              <div class="am-section-head">
                <h2 class="am-section-title">收藏的歌单</h2>
              </div>
              <div class="am-list">
                <div
                  v-for="pl in subscribedPlaylists"
                  :key="pl.id"
                  class="am-track-row"
                  @click="openAccountPlaylist(pl)"
                >
                  <div class="am-row-art">
                    <img v-if="pl.coverUrl" :src="pl.coverUrl" loading="lazy" alt="" />
                    <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
                  </div>
                  <div class="am-track-body">
                    <div class="am-track-title">{{ pl.name }}</div>
                    <div class="am-track-sub">{{ pl.trackCount }} 首歌曲</div>
                  </div>
                  <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
                </div>
              </div>
            </template>

            <div class="am-group-label">账号操作</div>
            <div class="am-inset-group">
              <button class="am-table-row btn" @click="activeDrawer = 'cookie'">
                <span class="am-table-label">更新 NCM Cookie</span>
                <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
              </button>
              <button class="am-table-row btn last" @click="handleLogoutNcm">
                <span class="am-table-label red">退出登录</span>
              </button>
            </div>
          </template>
        </div>
        </Transition>
        </div>
      </section>
      </Transition>
    </div>

    <!-- ==================== Apple Music 悬浮磨砂 Mini Player ==================== -->
    <Transition name="mini-slide">
      <div
        v-if="hasTrack && !playerExpanded"
        class="am-mini-player"
        :style="{ bottom: `${58 + Math.max(0, safeBottom)}px` }"
        @click="playerExpanded = true"
      >
        <div class="am-mini-cover">
          <img v-if="coverUrl" :src="coverUrl" alt="" />
          <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
        </div>
        <div class="am-mini-text">
          <div class="am-mini-title">{{ loadingTrack ? "正在加载…" : title }}</div>
          <div class="am-mini-artist">{{ rawArtist || artist }}</div>
        </div>
        <button class="am-mini-btn" title="播放/暂停" @click.stop="togglePlay">
          <MobileIcon :name="isPlaying ? 'pause' : 'play'" :size="20" />
        </button>
        <button class="am-mini-btn" title="下一曲" @click.stop="skipNext">
          <MobileIcon name="next" :size="21" />
        </button>
        <div class="am-mini-progress">
          <div class="am-mini-progress-fill" :style="{ width: `${progressPercent}%` }" />
        </div>
      </div>
    </Transition>

    <!-- ==================== Apple Music 底部磨砂 Tab 栏 ==================== -->
    <nav class="am-tab-bar" :style="{ paddingBottom: `${safeBottom}px` }">
      <button
        v-for="tab in ([
          { key: 'discover', label: '发现', icon: 'discover' },
          { key: 'library', label: '资料库', icon: 'library' },
          { key: 'search', label: '搜索', icon: 'search' },
          { key: 'account', label: '我的', icon: 'user' },
        ] as const)"
        :key="tab.key"
        class="am-tab-item"
        :class="{ active: activeTab === tab.key }"
        @click="switchTab(tab.key)"
      >
        <MobileIcon :name="tab.icon" :size="22" />
        <span class="am-tab-label">{{ tab.label }}</span>
      </button>
    </nav>

    <!-- ==================== Apple Music 全屏正在播放 ==================== -->
    <Transition name="sheet-up">
      <div
        v-if="playerExpanded"
        class="am-np"
        :class="{ dragging: npDragging }"
        :style="npDragY !== 0 ? { transform: `translate3d(0, ${npDragY}px, 0)` } : undefined"
      >
        <!-- 动态流体/静态模糊背景 -->
        <div class="am-np-bg">
          <BackgroundRender
            v-if="useWebglBg"
            :album="coverUrl || undefined"
            :playing="isPlaying"
            :has-lyric="lyricLines.length > 0"
            :render-engine="bgEngine"
            :fps="bgFps"
            :render-scale="bgScale"
            :enable-beat="false"
          />
          <img v-else-if="coverUrl" :src="coverUrl" alt="" class="am-np-static-bg" decoding="async" />
          <div class="am-np-scrim" />
        </div>

        <div
          class="am-np-inner"
          :style="{
            paddingTop: `${Math.max(10, safeTop)}px`,
            paddingBottom: `${Math.max(18, safeBottom + 8)}px`,
          }"
        >
          <!-- 顶部拖拽条 -->
          <div
            class="am-np-top-gesture"
            @touchstart.passive="onPlayerHeaderTouchStart"
            @touchmove.passive="onPlayerHeaderTouchMove"
            @touchend.passive="onPlayerHeaderTouchEnd"
            @touchcancel.passive="onPlayerHeaderTouchEnd"
          >
            <button class="am-np-grabber-hit" title="收起" @click="playerExpanded = false">
              <span class="am-np-grabber" />
            </button>

            <!-- 歌词模式下的 Apple Music 紧凑曲目头 -->
            <header v-if="playerCenterMode === 'lyric'" class="am-np-compact-head">
              <div class="am-np-compact-meta" @click="playerCenterMode = 'cover'">
                <div class="am-np-thumb">
                  <img v-if="coverUrl" :src="coverUrl" alt="" />
                  <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
                </div>
                <div class="am-np-compact-text">
                  <div class="am-np-compact-title">{{ loadingTrack ? "正在加载…" : title }}</div>
                  <div class="am-np-compact-artist">{{ artist }}</div>
                </div>
              </div>
              <button
                class="am-np-circle-btn"
                :class="[{ liked: isCurrentLiked }, heartAnimClass]"
                :title="isCurrentLiked ? '取消喜欢' : '喜欢'"
                @click="toggleLikeTrack(currentQueueItem)"
              >
                <MobileIcon :name="isCurrentLiked ? 'heart' : 'heart-outline'" :size="18" />
              </button>
              <button class="am-np-circle-btn" title="更多" @click="activeDrawer = 'more'">
                <MobileIcon name="more" :size="18" />
              </button>
              <button class="am-np-circle-btn" title="收起" @click="playerExpanded = false">
                <MobileIcon name="chevron-down" :size="18" />
              </button>
            </header>
          </div>

          <Transition name="stage-fade" mode="out-in">
            <!-- 舞台 A：Apple Music 经典大封面模式 -->
            <main v-if="playerCenterMode === 'cover'" key="cover" class="am-np-cover-stage">
              <div class="am-np-art-slot" @click="playerCenterMode = 'lyric'">
                <div class="am-np-art-frame" :class="{ playing: isPlaying }">
                  <img v-if="coverUrl" :src="coverUrl" alt="" class="am-np-art-img" />
                  <div v-else class="am-np-art-img placeholder">
                    <MobileIcon name="music" :size="76" />
                  </div>
                </div>
              </div>

              <div class="am-np-info-bar">
                <div class="am-np-info-text" @click="playerCenterMode = 'lyric'">
                  <div class="am-np-title">{{ loadingTrack ? "正在加载…" : title }}</div>
                  <div class="am-np-artist">{{ artist }}</div>
                </div>
                <button
                  class="am-np-circle-btn"
                  :class="[{ liked: isCurrentLiked }, heartAnimClass]"
                  :title="isCurrentLiked ? '取消喜欢' : '喜欢'"
                  @click="toggleLikeTrack(currentQueueItem)"
                >
                  <MobileIcon :name="isCurrentLiked ? 'heart' : 'heart-outline'" :size="18" />
                </button>
                <button class="am-np-circle-btn" title="更多" @click="activeDrawer = 'more'">
                  <MobileIcon name="more" :size="18" />
                </button>
              </div>
            </main>

            <!-- 舞台 B：AMLL 逐字歌词模式 -->
            <main
              v-else
              key="lyric"
              class="am-np-lyric-stage"
              @touchstart.passive="onLyricTouchStart"
              @touchmove.passive="onLyricTouchMove"
              @touchend.passive="onLyricTouchEnd"
              @touchcancel.passive="onLyricTouchEnd"
              @wheel.passive="onLyricWheel"
            >
              <AMLLLyrics
                v-if="displayLyricLines.length > 0"
                ref="amllRef"
                :lyric-lines="displayLyricLines"
                :playing="isPlaying"
                :align-position="mobilePrefs.alignPosition"
                :word-fade-width="mobilePrefs.wordFadeWidth"
                :hide-passed-lines="mobilePrefs.hidePassedLines"
                :bg-always-below="mobilePrefs.bgAlwaysBelow"
                :enable-blur="enableLyricBlur"
                :show-translation="showTranslation"
                :show-ruby="mobilePrefs.showRuby"
                :show-romanization="showRomanization"
                :show-word-romanization="showRomanization"
                :initial-time="Math.max(0, positionMs + lyricOffsetMs)"
                @ready="syncAmllBlurParams"
                @seek="handleLyricSeek"
              />
              <div v-else class="am-np-empty-lyric">
                <div class="am-np-empty-title">
                  {{ matchingLyric ? "正在匹配逐字歌词…" : "暂无歌词" }}
                </div>
                <div class="am-np-empty-actions">
                  <button class="am-np-ghost-btn" @click="openLyricSheet">选择在线歌词</button>
                </div>
              </div>

              <Transition name="fade">
                <button
                  v-if="showReturnToCurrent && lyricLines.length > 0"
                  class="am-return-btn"
                  @click="returnToCurrentLyric"
                >
                  回到当前歌词
                </button>
              </Transition>
            </main>
          </Transition>

          <!-- 底部统一控制区（极简 Apple Music 比例） -->
          <footer class="am-np-dock">
            <canvas v-if="showSpectrum" ref="spectrumCanvas" class="am-spectrum" />

            <!-- Apple Music 标志性无圆点胶囊进度条 -->
            <div class="am-scrubber-wrap">
              <div class="am-scrubber" :class="{ dragging: isSeekingUi }">
                <div class="am-scrubber-track">
                  <div class="am-scrubber-fill" :style="{ width: `${progressPercent}%` }" />
                </div>
                <input
                  type="range"
                  class="am-scrubber-input"
                  min="0"
                  :max="Math.max(1, durationMs)"
                  :value="displayPositionMs"
                  @pointerdown="handleSeekStart"
                  @input="handleSeekInput"
                  @change="handleSeekEnd"
                  @pointercancel="handleSeekEnd"
                />
              </div>
              <div class="am-time-row">
                <span>{{ formatTime(displayPositionMs) }}</span>
                <button
                  class="am-quality-pill"
                  :class="{
                    degraded: currentSource === 'ncm' && currentQualityInfo?.degraded && !currentQualityInfo?.isTrial,
                    trial: currentSource === 'ncm' && currentQualityInfo?.isTrial,
                  }"
                  @click="activeDrawer = 'quality'"
                >
                  {{ qualityBadgeText || ncmQualityLabel }}
                  <span v-if="currentSource === 'ncm'" class="am-pill-caret">▾</span>
                </button>
                <span
                  @click="
                    patchMobilePref(
                      'timeFormat',
                      mobilePrefs.timeFormat === 'remaining' ? 'duration' : 'remaining',
                    )
                  "
                >
                  {{
                    mobilePrefs.timeFormat === "remaining"
                      ? `-${formatTime(remainingMs)}`
                      : formatTime(durationMs)
                  }}
                </span>
              </div>
            </div>

            <!-- 标志性裸图标 3 键播控 -->
            <div class="am-transport">
              <button class="am-trans-btn side" title="上一曲" @click="skipPrev">
                <MobileIcon name="prev" :size="25" />
              </button>
              <button class="am-trans-btn main" title="播放/暂停" @click="togglePlay">
                <span :key="isPlaying ? 'pause' : 'play'" class="am-play-glyph">
                  <MobileIcon :name="isPlaying ? 'pause' : 'play'" :size="34" />
                </span>
              </button>
              <button class="am-trans-btn side" title="下一曲" @click="skipNext">
                <MobileIcon name="next" :size="25" />
              </button>
            </div>

            <!-- 底部 5 图标工具栏：随机 / 歌词 / 音效 / 循环 / 待播清单 -->
            <div class="am-np-footer">
              <button
                class="am-np-tool"
                :class="{ 'mode-on': shuffleMode === 'on' }"
                title="随机播放"
                @click="toggleShuffleMode"
              >
                <MobileIcon name="shuffle" :size="19" />
              </button>
              <button
                class="am-np-tool"
                :class="{ active: playerCenterMode === 'lyric' }"
                title="歌词"
                @click="playerCenterMode = playerCenterMode === 'lyric' ? 'cover' : 'lyric'"
              >
                <MobileIcon name="lyrics" :size="19" />
              </button>
              <button
                class="am-np-tool"
                :class="{ 'mode-on': eqEnabled || normalizationEnabled }"
                title="音效与功耗"
                @click="activeDrawer = 'dsp'"
              >
                <MobileIcon name="eq" :size="19" />
              </button>
              <button
                class="am-np-tool"
                :class="{ 'mode-on': repeatMode !== 'off' }"
                title="循环模式"
                @click="cycleRepeatMode"
              >
                <MobileIcon :name="repeatMode === 'one' ? 'repeat-one' : 'repeat'" :size="19" />
              </button>
              <button
                class="am-np-tool"
                :class="{ active: activeDrawer === 'queue' }"
                title="待播清单"
                @click="activeDrawer = 'queue'"
              >
                <MobileIcon name="queue" :size="19" />
              </button>
            </div>
          </footer>
        </div>
      </div>
    </Transition>

    <!-- 弹层遮罩 -->
    <Transition name="fade">
      <div v-if="activeDrawer !== 'none'" class="am-backdrop" @click="activeDrawer = 'none'" />
    </Transition>

    <Transition name="am-drawer" mode="out-in">
      <!-- 待播清单抽屉 -->
      <section
        v-if="activeDrawer === 'queue'"
        key="queue"
        class="am-sheet scrollable"
        :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
      >
        <div class="am-sheet-handle" />
        <div class="am-sheet-head">
          <div>
            <h3 class="am-sheet-title">待播清单</h3>
            <p class="am-sheet-sub">{{ queueItems.length }} 首歌曲</p>
          </div>
          <button class="am-text-red-btn" @click="getAndroidBridge()?.clearQueue()">清空</button>
        </div>
        <div v-if="queueItems.length === 0" class="am-status-note">队列为空</div>
        <div
          v-for="(item, idx) in queueItems"
          :key="`${item.id}_${idx}`"
          class="am-track-row"
          :class="{ current: idx === currentIndex }"
          @click="getAndroidBridge()?.playQueueIndex(idx); activeDrawer = 'none'"
        >
          <div class="am-row-art sm">
            <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
            <MobileIcon v-else name="music" :size="16" class="am-art-placeholder-icon" />
          </div>
          <div class="am-track-body">
            <div class="am-track-title">{{ item.title }}</div>
            <div class="am-track-sub">{{ item.artist }} · {{ platformLabel(item.source) }}</div>
          </div>
          <div v-if="idx === currentIndex" class="am-eq-bars" :class="{ paused: !isPlaying }">
            <span /><span /><span />
          </div>
          <button class="am-row-action" title="移除" @click.stop="getAndroidBridge()?.removeQueueIndex(idx)">
            <MobileIcon name="close" :size="15" />
          </button>
        </div>
      </section>

      <!-- 更多菜单抽屉（仅保留播放页内高频有效项） -->
      <section
        v-else-if="activeDrawer === 'more'"
        key="more"
        class="am-sheet"
        :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
      >
        <div class="am-sheet-handle" />
        <div class="am-more-header">
          <div class="am-row-art">
            <img v-if="coverUrl" :src="coverUrl" alt="" />
            <MobileIcon v-else name="music" :size="18" class="am-art-placeholder-icon" />
          </div>
          <div class="am-track-body">
            <div class="am-track-title">{{ title }}</div>
            <div class="am-track-sub">{{ artist }}</div>
          </div>
        </div>
        <div class="am-inset-group compact">
          <button
            v-if="currentQueueItem"
            class="am-table-row btn"
            @click="toggleLikeTrack(currentQueueItem); activeDrawer = 'none'"
          >
            <span class="am-table-label" :class="{ red: isCurrentLiked }">
              {{ isCurrentLiked ? "已喜欢" : "喜欢这首歌" }}
            </span>
            <MobileIcon
              :name="isCurrentLiked ? 'heart' : 'heart-outline'"
              :size="18"
              class="am-chevron"
              :class="{ red: isCurrentLiked }"
            />
          </button>
          <button
            v-if="currentQueueItem"
            class="am-table-row btn"
            @click="openAddToPlaylist(currentQueueItem)"
          >
            <span class="am-table-label">收藏到歌单</span>
            <MobileIcon name="folder-plus" :size="17" class="am-chevron" />
          </button>
          <button
            v-if="currentQueueItem && currentQueueItem.source !== 'local'"
            class="am-table-row btn"
            @click="enqueueTrackDownload(currentQueueItem); activeDrawer = 'none'"
          >
            <span class="am-table-label">
              {{ isTrackDownloaded(currentQueueItem) ? "已下载到本地" : "下载到本地" }}
            </span>
            <MobileIcon name="download" :size="17" class="am-chevron" />
          </button>
          <button class="am-table-row btn" @click="activeDrawer = 'quality'">
            <span class="am-table-label">NCM 播放音质</span>
            <span class="am-row-right-val">
              <span>{{ ncmQualityLabel }}</span>
              <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
            </span>
          </button>
          <button class="am-table-row btn" @click="openLyricSheet">
            <span class="am-table-label">歌词与在线匹配</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
          <button
            v-if="canRestoreOriginalLyric"
            class="am-table-row btn"
            @click="restoreOriginalLyric(); activeDrawer = 'none'"
          >
            <span class="am-table-label red">恢复原歌词</span>
            <MobileIcon name="undo" :size="17" class="am-chevron red" />
          </button>
          <button class="am-table-row btn" @click="activeDrawer = 'dsp'">
            <span class="am-table-label">音效与功耗</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
          <button class="am-table-row btn last" @click="activeDrawer = 'queue'">
            <span class="am-table-label">待播清单</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
        </div>
      </section>

      <!-- 收藏到歌单 / 新建本地歌单抽屉 -->
      <section
        v-else-if="activeDrawer === 'addToPlaylist'"
        key="addToPlaylist"
        class="am-sheet scrollable"
        :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
      >
        <div class="am-sheet-handle" />
        <div class="am-sheet-head">
          <div>
            <h3 class="am-sheet-title">
              {{ playlistTargetTrack ? "收藏到歌单" : "新建本地歌单" }}
            </h3>
            <p v-if="playlistTargetTrack" class="am-sheet-sub">
              {{ playlistTargetTrack.title }} · {{ playlistTargetTrack.artist }}
            </p>
          </div>
        </div>

        <div class="am-url-row spaced">
          <input
            v-model="newPlaylistName"
            type="text"
            class="am-url-input"
            placeholder="输入新歌单名称…"
            @keyup.enter="createAndAddLocalPlaylist"
          />
          <button class="am-solid-btn sm" @click="createAndAddLocalPlaylist">
            {{ playlistTargetTrack ? "创建并加入" : "创建" }}
          </button>
        </div>

        <template v-if="playlistTargetTrack">
          <div class="am-group-label tight">本地歌单</div>
          <div v-if="localPlaylists.length === 0" class="am-inline-empty">
            还没有本地歌单，可在上方直接新建
          </div>
          <div v-else class="am-inset-group compact">
            <button
              v-for="(pl, idx) in localPlaylists"
              :key="pl.id"
              class="am-table-row btn"
              :class="{ last: idx === localPlaylists.length - 1 }"
              @click="addTrackToLocalPl(pl)"
            >
              <span class="am-table-label">{{ pl.name }}</span>
              <span class="am-row-right-val">{{ pl.trackCount }} 首</span>
            </button>
          </div>

          <template
            v-if="
              playlistTargetTrack.source === 'ncm' &&
              ncmLoggedIn &&
              createdPlaylists.length > 0
            "
          >
            <div class="am-group-label tight">NCM 自建歌单</div>
            <div class="am-inset-group compact">
              <button
                v-for="(pl, idx) in createdPlaylists"
                :key="pl.id"
                class="am-table-row btn"
                :class="{ last: idx === createdPlaylists.length - 1 }"
                @click="addTrackToNcmPl(pl)"
              >
                <span class="am-table-label">{{ pl.name }}</span>
                <span class="am-row-right-val">{{ pl.trackCount }} 首</span>
              </button>
            </div>
          </template>
        </template>
      </section>

      <!-- 歌词候选匹配与回滚抽屉 -->
      <section
        v-else-if="activeDrawer === 'lyric'"
        key="lyric"
      class="am-sheet scrollable"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="am-sheet-handle" />
      <div class="am-sheet-head">
        <div>
          <h3 class="am-sheet-title">歌词与在线匹配</h3>
          <p class="am-sheet-sub">当前：{{ lyricSourceLabel || "暂无歌词" }}</p>
        </div>
      </div>

      <!-- 回滚操作区 -->
      <div v-if="canRollbackLyric || canRestoreOriginalLyric" class="am-action-pair compact">
        <button
          v-if="canRollbackLyric"
          class="am-neutral-btn sm"
          @click="rollbackPreviousLyric"
        >
          <MobileIcon name="undo" :size="15" />
          <span>回滚上一版</span>
        </button>
        <button
          v-if="canRestoreOriginalLyric"
          class="am-tint-btn sm"
          @click="restoreOriginalLyric"
        >
          <span>恢复原歌词</span>
        </button>
      </div>

      <!-- 歌词时间轴偏移微调 -->
      <div class="am-offset-row">
        <span class="am-offset-label">时间轴微调</span>
        <div class="am-offset-btns">
          <button class="am-offset-btn" @click="adjustLyricOffset(-500)">-0.5s</button>
          <button class="am-offset-btn" @click="adjustLyricOffset(-100)">-0.1s</button>
          <button class="am-offset-val" title="点击归零" @click="resetLyricOffset">
            {{ lyricOffsetMs > 0 ? "+" : "" }}{{ (lyricOffsetMs / 1000).toFixed(1) }}s
          </button>
          <button class="am-offset-btn" @click="adjustLyricOffset(100)">+0.1s</button>
          <button class="am-offset-btn" @click="adjustLyricOffset(500)">+0.5s</button>
        </div>
      </div>

      <!-- 候选搜索框 -->
      <div class="am-url-row spaced">
        <input
          v-model="lyricSearchQuery"
          type="search"
          class="am-url-input"
          placeholder="输入歌名或歌手搜索歌词"
          @keyup.enter="searchCandidatesForLyric"
        />
        <button class="am-solid-btn sm" @click="searchCandidatesForLyric">搜索</button>
      </div>

      <div v-if="searchingLyricCandidates" class="am-status-note">正在检索 NCM / QM / KG 候选…</div>
      <div v-else-if="lyricCandidates.length > 0" class="am-cand-list">
        <div
          v-for="cand in lyricCandidates"
          :key="cand.id"
          class="am-cand-row"
          @click="applyLyricCandidate(cand)"
        >
          <div class="am-track-body">
            <div class="am-track-title">{{ cand.title }}</div>
            <div class="am-track-sub">
              <span class="am-src-tag" :class="cand.source">{{ platformLabel(cand.source) }}</span>
              {{ cand.artist }}<template v-if="cand.album"> · {{ cand.album }}</template>
            </div>
          </div>
          <span class="am-track-dur">
            {{ applyingCandidateId === cand.id ? "拉取中" : formatDurationSec(cand.duration) }}
          </span>
        </div>
      </div>

      <div class="am-inset-group compact">
        <div class="am-table-row" @click="showTranslation = !showTranslation">
          <span class="am-table-label">显示翻译</span>
          <span class="ios-switch" :class="{ on: showTranslation }" />
        </div>
        <div class="am-table-row" @click="showRomanization = !showRomanization">
          <span class="am-table-label">显示音译</span>
          <span class="ios-switch" :class="{ on: showRomanization }" />
        </div>
        <div class="am-table-row" @click="enableLyricBlur = !enableLyricBlur">
          <span class="am-table-label">歌词景深模糊</span>
          <span class="ios-switch" :class="{ on: enableLyricBlur }" />
        </div>
        <template v-if="enableLyricBlur">
          <div class="am-slider-row">
            <div class="am-slider-head">
              <span>最大模糊强度</span>
              <span class="am-slider-val">{{ mobilePrefs.lyricBlurMaxPx.toFixed(1) }} px</span>
            </div>
            <input
              type="range"
              class="ios-range"
              min="0"
              max="5"
              step="0.2"
              :value="mobilePrefs.lyricBlurMaxPx"
              @input="
                patchMobilePref(
                  'lyricBlurMaxPx',
                  Number(($event.target as HTMLInputElement).value),
                )
              "
            />
          </div>
          <div class="am-slider-row">
            <div class="am-slider-head">
              <span>距离过渡曲线</span>
              <span class="am-slider-val">{{ mobilePrefs.lyricBlurCurve.toFixed(1) }}</span>
            </div>
            <input
              type="range"
              class="ios-range"
              min="0.5"
              max="2.5"
              step="0.1"
              :value="mobilePrefs.lyricBlurCurve"
              @input="
                patchMobilePref(
                  'lyricBlurCurve',
                  Number(($event.target as HTMLInputElement).value),
                )
              "
            />
          </div>
        </template>
        <button class="am-table-row btn last" @click="handlePickLyric">
          <span class="am-table-label">导入本地歌词文件</span>
          <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
        </button>
      </div>

      <textarea
        v-model="pasteLyricInput"
        class="am-textarea"
        placeholder="或直接粘贴 LRC / YRC / QRC / TTML 歌词…"
      />
      <button class="am-neutral-btn full" @click="handlePasteLyric">应用粘贴的歌词</button>
    </section>

    <!-- NCM Cookie 手动导入抽屉 -->
    <section
      v-else-if="activeDrawer === 'cookie'"
      key="cookie"
      class="am-sheet"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="am-sheet-handle" />
      <h3 class="am-sheet-title spaced">粘贴 NCM Cookie</h3>
      <p class="am-sheet-note">可直接粘贴完整的 Cookie 字符串，或仅粘贴 MUSIC_U 的值</p>
      <textarea
        v-model="cookieInput"
        class="am-textarea"
        placeholder="MUSIC_U=..."
      />
      <button class="am-solid-btn full" @click="submitManualNcmCookie">保存并同步账号</button>
    </section>

    <!-- NCM 音质选择抽屉 -->
    <section
      v-else-if="activeDrawer === 'quality'"
      key="quality"
      class="am-sheet scrollable"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="am-sheet-handle" />
      <div class="am-sheet-head">
        <div>
          <h3 class="am-sheet-title">NCM 播放音质</h3>
          <p class="am-sheet-sub">
            {{ ncmLoggedIn ? "切换后立即对当前 NCM 曲目按原进度重新加载" : "登录后可解锁无损 / Hi-Res / 母带音质" }}
          </p>
        </div>
      </div>

      <!-- 当前曲目真实返回音质信息卡 -->
      <div v-if="currentSource === 'ncm' && currentQualityInfo?.actualLevel" class="am-quality-summary">
        <div class="am-qs-row">
          <span class="am-qs-label">实际播放</span>
          <span class="am-qs-val">
            {{ ncmLevelLabel(currentQualityInfo.actualLevel) }}
            <span
              class="am-qs-badge"
              :class="{
                trial: currentQualityInfo.isTrial,
                degraded: currentQualityInfo.degraded && !currentQualityInfo.isTrial,
                matched: !currentQualityInfo.degraded && !currentQualityInfo.isTrial,
              }"
            >
              {{
                currentQualityInfo.isTrial
                  ? "试听片段"
                  : currentQualityInfo.degraded
                    ? "已降级"
                    : "原生档位"
              }}
            </span>
          </span>
        </div>
        <div class="am-qs-meta">
          <span>目标：{{ ncmLevelLabel(currentQualityInfo.requestedLevel) }}</span>
          <span v-if="qualityDetailSummary">{{ qualityDetailSummary }}</span>
          <span v-else-if="formatBadge">{{ formatBadge }}</span>
        </div>
      </div>

      <div class="am-inset-group compact">
        <div class="am-table-row" @click="toggleNcmAllowFallback">
          <div class="am-quality-item-text">
            <span class="am-table-label">无权限时自动降级</span>
            <span class="am-quality-desc">
              {{ ncmAllowFallback ? "自动回退至可播最高档并提示" : "无权限时直接提示，不静默降级" }}
            </span>
          </div>
          <span class="ios-switch" :class="{ on: ncmAllowFallback }" />
        </div>
        <div class="am-table-row last" @click="toggleNcmAllowTrial">
          <div class="am-quality-item-text">
            <span class="am-table-label">允许播放试听片段</span>
            <span class="am-quality-desc">
              {{ ncmAllowTrial ? "仅提供试听时仍允许播放" : "遇到试听片段直接提示并跳过" }}
            </span>
          </div>
          <span class="ios-switch" :class="{ on: ncmAllowTrial }" />
        </div>
      </div>

      <div class="am-inset-group compact">
        <button
          v-for="(opt, idx) in NCM_QUALITY_OPTIONS"
          :key="opt.key"
          class="am-table-row btn quality-row"
          :class="{ last: idx === NCM_QUALITY_OPTIONS.length - 1, selected: ncmQuality === opt.key }"
          @click="selectNcmQuality(opt.key)"
        >
          <div class="am-quality-item-text">
            <span class="am-table-label" :class="{ red: ncmQuality === opt.key }">
              {{ opt.label }}
              <span
                v-if="
                  currentSource === 'ncm' &&
                  currentQualityInfo?.degraded &&
                  currentQualityInfo?.actualLevel === opt.key
                "
                class="am-actual-tag"
              >
                实际播放
              </span>
            </span>
            <span class="am-quality-desc">{{ opt.desc }}</span>
          </div>
          <span v-if="ncmQuality === opt.key" class="am-check-dot">✓</span>
        </button>
      </div>
    </section>

    <!-- 直链输入抽屉 -->
    <section
      v-else-if="activeDrawer === 'url'"
      key="url"
      class="am-sheet"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="am-sheet-handle" />
      <h3 class="am-sheet-title spaced">播放网络直链</h3>
      <div class="am-url-row">
        <input
          v-model="urlInput"
          type="url"
          class="am-url-input"
          placeholder="输入 FLAC / MP3 / OGG / WAV 直链"
          @keyup.enter="handleLoadUrl"
        />
        <button class="am-solid-btn sm" @click="handleLoadUrl">播放</button>
      </div>
    </section>

    <!-- DSP + 功耗抽屉 -->
    <section
      v-else-if="activeDrawer === 'dsp'"
      key="dsp"
      class="am-sheet scrollable"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="am-sheet-handle" />
      <h3 class="am-sheet-title spaced">音效与功耗</h3>
      <div class="am-segmented modal">
        <button class="am-seg-item" :class="{ active: powerMode === 'eco' }" @click="applyPowerMode('eco')">
          省电
        </button>
        <button class="am-seg-item" :class="{ active: powerMode === 'balanced' }" @click="applyPowerMode('balanced')">
          均衡 12fps
        </button>
        <button class="am-seg-item" :class="{ active: powerMode === 'vivid' }" @click="applyPowerMode('vivid')">
          流畅 30fps
        </button>
      </div>
      <div class="am-inset-group compact">
        <div class="am-table-row" @click="toggleSpectrum">
          <span class="am-table-label">底部频谱可视化</span>
          <span class="ios-switch" :class="{ on: showSpectrum }" />
        </div>
        <div class="am-table-row" @click="toggleNormalization">
          <span class="am-table-label">音量均衡</span>
          <span class="ios-switch" :class="{ on: normalizationEnabled }" />
        </div>
        <div class="am-table-row last" @click="toggleEq">
          <span class="am-table-label">10 段均衡器</span>
          <span class="ios-switch" :class="{ on: eqEnabled }" />
        </div>
      </div>
      <div class="am-preset-strip">
        <button
          v-for="preset in EQ_PRESETS"
          :key="preset.name"
          class="am-preset-pill"
          @click="applyEqPreset(preset.gains)"
        >
          {{ preset.name }}
        </button>
      </div>
      <div class="am-eq-grid">
        <div v-for="(label, idx) in EQ_LABELS" :key="label" class="am-eq-cell">
          <span class="am-eq-val">{{ eqBands[idx] > 0 ? `+${eqBands[idx]}` : eqBands[idx] }}</span>
          <input
            type="range"
            class="ios-range"
            min="-12"
            max="12"
            step="1"
            :value="eqBands[idx]"
            @input="updateEqBand(idx, Number(($event.target as HTMLInputElement).value))"
          />
          <span class="am-eq-label">{{ label }}</span>
        </div>
      </div>
      <div class="am-inset-group compact">
        <div class="am-slider-row">
          <div class="am-slider-head">
            <span>播放倍速</span>
            <span class="am-slider-val">{{ speed.toFixed(2) }}×</span>
          </div>
          <input type="range" class="ios-range" min="0.5" max="2" step="0.05" :value="speed" @input="updateSpeed" />
        </div>
        <div class="am-slider-row last">
          <div class="am-slider-head">
            <span>音高变调</span>
            <span class="am-slider-val">{{ pitch > 0 ? `+${pitch}` : pitch }} 半音</span>
          </div>
          <input type="range" class="ios-range" min="-12" max="12" step="1" :value="pitch" @input="updatePitch" />
        </div>
      </div>
      <div v-if="powerMode !== 'eco'" class="am-preset-strip">
        <button
          v-for="mode in (['mesh', 'isolation', 'titanium'] as PlayerBgRenderer[])"
          :key="mode"
          class="am-preset-pill"
          :class="{ active: bgEngine === mode }"
          @click="bgEngine = mode"
        >
          {{ mode }}
        </button>
      </div>
    </section>
    </Transition>

    <!-- 轻量 Apple 风格 Toast -->
    <Transition name="fade">
      <div v-if="toastText" class="am-toast">{{ toastText }}</div>
    </Transition>
  </div>
</template>

<style>
* {
  box-sizing: border-box;
  -webkit-tap-highlight-color: transparent;
}
html,
body,
#app {
  width: 100%;
  height: 100%;
  margin: 0;
  padding: 0;
  overflow: hidden;
  font-family:
    -apple-system, BlinkMacSystemFont, "SF Pro Display", "SF Pro Text", "PingFang SC",
    "Noto Sans SC", "HarmonyOS Sans", sans-serif;
  background: #000000;
  color: #ffffff;
  -webkit-font-smoothing: antialiased;
}
button {
  font: inherit;
  color: inherit;
  cursor: pointer;
}
</style>

<style scoped>
/* 设计令牌：纯正 Apple Music 深色模式 */
.am-shell {
  --am-red: #fa2d48;
  --am-red-tint: rgba(250, 45, 72, 0.16);
  --am-bg: #000000;
  --am-surface: #1c1c1e;
  --am-surface-2: #2c2c2e;
  --am-sep: rgba(255, 255, 255, 0.11);
  --am-label: #ffffff;
  --am-label-2: rgba(235, 235, 245, 0.6);
  --am-label-3: rgba(235, 235, 245, 0.36);

  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  background: var(--am-bg);
  color: var(--am-label);
}

.am-viewport {
  width: 100%;
  height: 100%;
  overflow-y: auto;
  overflow-x: hidden;
  -webkit-overflow-scrolling: touch;
  transform-origin: center top;
  transition:
    transform var(--dur-sheet-in, 270ms) var(--ease-ios-nav, cubic-bezier(0.32, 0.72, 0, 1)),
    opacity 220ms ease;
}

.am-viewport.recessed {
  transform: scale(0.955);
  opacity: 0.68;
  pointer-events: none;
}

.am-nav-pane {
  width: 100%;
}

.am-page {
  position: relative;
  padding: 0 20px 24px;
}

.am-top-bar {
  height: 44px;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.am-top-spacer {
  flex: 1;
}

.am-top-spacer-lg {
  height: 36px;
}

.am-top-actions {
  display: flex;
  align-items: center;
  gap: 14px;
}

.am-large-title {
  margin: 0 0 14px;
  font-size: 34px;
  font-weight: 700;
  letter-spacing: -0.025em;
  line-height: 1.12;
}

.am-large-title.sub {
  margin-top: 2px;
}

.am-nav-bar {
  height: 44px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-left: -8px;
}

.am-nav-bar.relative,
.relative {
  position: relative;
  z-index: 2;
}

.am-nav-back {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  border: none;
  background: transparent;
  color: var(--am-red);
  font-size: 17px;
  font-weight: 400;
  padding: 6px 4px;
}

.am-nav-text-action,
.am-text-red-btn {
  border: none;
  background: transparent;
  color: var(--am-red);
  font-size: 16px;
  font-weight: 400;
  padding: 4px 0;
}

.am-icon-red-btn {
  width: 34px;
  height: 34px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: var(--am-red);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.am-icon-red-btn.spinning {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

/* 资料库顶部 Apple Music 分类列表 */
.am-category-list {
  margin: 2px 0 28px;
  border-top: 0.5px solid var(--am-sep);
}

.am-category-row {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 14px;
  border: none;
  background: transparent;
  padding: 0;
  text-align: left;
}

.am-category-row:active {
  background: rgba(255, 255, 255, 0.08);
}

.am-cat-icon {
  width: 28px;
  color: var(--am-red);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.am-cat-body {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 13px 0;
  border-bottom: 0.5px solid var(--am-sep);
}

.am-category-row.last .am-cat-body {
  border-bottom: 0.5px solid var(--am-sep);
}

.am-cat-label {
  flex: 1;
  font-size: 20px;
  font-weight: 400;
  letter-spacing: -0.015em;
}

.am-cat-count {
  font-size: 16px;
  color: var(--am-label-3);
  font-variant-numeric: tabular-nums;
}

.am-chevron {
  color: var(--am-label-3);
  flex-shrink: 0;
}

/* 区块标题 */
.am-section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin: 22px 0 12px;
}

.am-section-head.compact {
  margin-top: 18px;
}

.am-section-title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: -0.02em;
}

/* 2 列纯洁专辑/歌单封面网格 */
.am-album-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px 16px;
}

.am-album-card {
  min-width: 0;
}

.am-album-card:active .am-album-art-wrap {
  transform: scale(0.97);
}

.am-album-art-wrap {
  aspect-ratio: 1;
  border-radius: 10px;
  overflow: hidden;
  background: var(--am-surface);
  box-shadow: 0 4px 18px rgba(0, 0, 0, 0.45);
  transition: transform 0.14s ease;
}

.am-album-art {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.am-album-art.placeholder {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--am-label-3);
}

.am-album-title {
  margin-top: 7px;
  font-size: 14px;
  font-weight: 500;
  line-height: 1.28;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-album-title.two-line {
  white-space: normal;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.am-album-artist {
  margin-top: 2px;
  font-size: 13px;
  color: var(--am-label-2);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 发现页横向精选轮播 */
.am-carousel {
  display: flex;
  gap: 14px;
  overflow-x: auto;
  scroll-snap-type: x mandatory;
  margin: 0 -20px;
  padding: 0 20px 6px;
  scrollbar-width: none;
}

.am-carousel::-webkit-scrollbar {
  display: none;
}

.am-editorial-card {
  width: 238px;
  flex-shrink: 0;
  scroll-snap-align: start;
}

.am-editorial-kicker {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--am-label-2);
  text-transform: uppercase;
}

.am-editorial-heading {
  margin: 2px 0 8px;
  font-size: 17px;
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-editorial-art-wrap {
  aspect-ratio: 1;
  border-radius: 12px;
  overflow: hidden;
  background: var(--am-surface);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.5);
}

.am-editorial-art {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

/* 详情页（专辑 / 歌单 / 歌手 / 文件夹） */
.am-playlist-backdrop {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 390px;
  overflow: hidden;
  pointer-events: none;
  z-index: 0;
}

.am-playlist-backdrop img {
  width: 120%;
  height: 120%;
  margin: -10%;
  object-fit: cover;
  filter: blur(48px) saturate(1.4) brightness(0.5);
}

.am-playlist-backdrop-fade {
  position: absolute;
  inset: 0;
  background: linear-gradient(180deg, rgba(0, 0, 0, 0.15) 0%, #000000 100%);
}

.am-hero {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  padding: 6px 8px 22px;
}

.am-hero-art-wrap {
  width: 216px;
  height: 216px;
  border-radius: 12px;
  overflow: hidden;
  background: var(--am-surface);
  box-shadow: 0 18px 44px rgba(0, 0, 0, 0.58);
  margin-bottom: 18px;
}

.am-hero-art-wrap.round {
  border-radius: 999px;
}

.am-hero-art {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.am-hero-art.placeholder {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--am-label-3);
}

.am-hero-title {
  margin: 0;
  font-size: 21px;
  font-weight: 700;
  line-height: 1.25;
  letter-spacing: -0.015em;
}

.am-hero-subtitle {
  margin: 4px 0 0;
  font-size: 16px;
  color: var(--am-red);
}

.am-hero-meta {
  margin: 4px 0 0;
  font-size: 12px;
  font-weight: 500;
  color: var(--am-label-2);
}

/* Apple Music 标志性并排双按钮 */
.am-action-pair {
  width: 100%;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  margin-top: 18px;
}

.am-action-pair.inline {
  margin: 0 0 16px;
}

.am-action-pair.compact {
  margin: 0 0 14px;
}

.am-tint-btn {
  height: 46px;
  border: none;
  border-radius: 12px;
  background: var(--am-red-tint);
  color: var(--am-red);
  font-size: 16px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
}

.am-tint-btn:active {
  background: rgba(250, 45, 72, 0.28);
}

.am-neutral-btn {
  height: 46px;
  border: none;
  border-radius: 12px;
  background: var(--am-surface-2);
  color: #ffffff;
  font-size: 16px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.am-solid-btn {
  height: 48px;
  padding: 0 26px;
  border: none;
  border-radius: 12px;
  background: var(--am-red);
  color: #ffffff;
  font-size: 16px;
  font-weight: 600;
}

.am-solid-btn.full {
  width: 100%;
}

.am-solid-btn.sm {
  height: 42px;
  padding: 0 18px;
  flex-shrink: 0;
}

.am-link-btn {
  margin-top: 12px;
  border: none;
  background: transparent;
  color: var(--am-red);
  font-size: 15px;
  font-weight: 500;
}

/* 歌曲列表（细线与标题对齐） */
.am-list {
  display: flex;
  flex-direction: column;
}

.am-track-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 7px 0;
}

.am-track-row:active {
  background: rgba(255, 255, 255, 0.06);
}

.am-track-row.current .am-track-title {
  color: var(--am-red);
}

.am-track-num {
  width: 24px;
  text-align: center;
  font-size: 15px;
  color: var(--am-label-2);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

.am-row-art {
  width: 48px;
  height: 48px;
  flex-shrink: 0;
  border-radius: 6px;
  overflow: hidden;
  background: var(--am-surface);
  display: flex;
  align-items: center;
  justify-content: center;
}

.am-row-art.sm {
  width: 42px;
  height: 42px;
}

.am-row-art.round {
  border-radius: 999px;
}

.am-row-art img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.am-art-placeholder-icon {
  color: var(--am-label-3);
}

.am-track-body {
  flex: 1;
  min-width: 0;
  padding: 4px 0;
  border-bottom: 0.5px solid var(--am-sep);
}

.am-track-title {
  font-size: 16px;
  font-weight: 400;
  line-height: 1.3;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-track-sub {
  margin-top: 2px;
  font-size: 13px;
  color: var(--am-label-2);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-track-dur {
  font-size: 13px;
  color: var(--am-label-3);
  font-variant-numeric: tabular-nums;
}

.am-row-action {
  width: 32px;
  height: 32px;
  border: none;
  background: transparent;
  color: var(--am-label-2);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

/* 授权空态 */
.am-onboard {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  padding: 36px 16px 24px;
}

.am-onboard-icon {
  color: var(--am-red);
  margin-bottom: 14px;
}

.am-onboard-title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
}

.am-onboard-desc {
  margin: 8px 0 22px;
  font-size: 14px;
  line-height: 1.5;
  color: var(--am-label-2);
  max-width: 280px;
}

.am-status-note {
  padding: 20px 0;
  text-align: center;
  font-size: 14px;
  color: var(--am-label-2);
}

.am-empty {
  padding: 48px 12px;
  text-align: center;
  font-size: 15px;
  color: var(--am-label-2);
}

/* 搜索页 */
.am-search-box {
  height: 38px;
  border-radius: 10px;
  background: var(--am-surface);
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 10px;
  margin-bottom: 12px;
}

.am-search-icon {
  color: var(--am-label-2);
  flex-shrink: 0;
}

.am-search-input {
  flex: 1;
  min-width: 0;
  border: none;
  background: transparent;
  color: #ffffff;
  font-size: 16px;
  outline: none;
}

.am-search-input::placeholder {
  color: var(--am-label-2);
}

.am-search-clear {
  width: 20px;
  height: 20px;
  border: none;
  border-radius: 999px;
  background: rgba(235, 235, 245, 0.3);
  color: #000000;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

/* iOS 分段控制器 */
.am-segmented {
  display: flex;
  padding: 2px;
  border-radius: 9px;
  background: var(--am-surface);
  margin-bottom: 14px;
}

.am-segmented.inside {
  background: #2c2c2e;
  margin-bottom: 0;
}

.am-segmented.modal {
  background: #2c2c2e;
  margin-bottom: 14px;
}

.am-seg-item {
  flex: 1;
  height: 30px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--am-label-2);
  font-size: 13px;
  font-weight: 500;
  transition: background 0.16s ease, color 0.16s ease;
}

.am-seg-item.active {
  background: #636366;
  color: #ffffff;
  font-weight: 600;
}

/* Apple Music 浏览类别瓷砖 */
.am-browse-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.am-browse-tile {
  height: 98px;
  border: none;
  border-radius: 10px;
  padding: 12px 14px;
  display: flex;
  align-items: flex-end;
  justify-content: flex-start;
  text-align: left;
  box-shadow: 0 4px 16px rgba(0, 0, 0, 0.35);
}

.am-browse-tile:active {
  transform: scale(0.97);
}

.am-browse-label {
  font-size: 16px;
  font-weight: 700;
  color: #ffffff;
  letter-spacing: -0.01em;
}

/* iOS Grouped Inset Table 设置页 */
.am-group-label {
  margin: 22px 0 8px 14px;
  font-size: 13px;
  color: var(--am-label-2);
  letter-spacing: 0.02em;
}

.am-group-footer {
  margin: 8px 14px 0;
  font-size: 12px;
  line-height: 1.4;
  color: var(--am-label-2);
}

.am-inset-group {
  border-radius: 12px;
  background: var(--am-surface);
  overflow: hidden;
}

.am-inset-group.compact {
  margin-bottom: 12px;
}

.am-group-pad {
  padding: 10px 14px;
  border-bottom: 0.5px solid var(--am-sep);
}

.am-table-row {
  width: 100%;
  min-height: 48px;
  padding: 0 16px;
  border: none;
  background: transparent;
  display: flex;
  align-items: center;
  justify-content: space-between;
  text-align: left;
  position: relative;
}

.am-table-row:not(.last)::after {
  content: "";
  position: absolute;
  left: 16px;
  right: 0;
  bottom: 0;
  height: 0.5px;
  background: var(--am-sep);
}

.am-table-row.btn:active {
  background: rgba(255, 255, 255, 0.08);
}

.am-table-label {
  font-size: 16px;
  font-weight: 400;
  color: #ffffff;
}

.am-table-label.red {
  color: var(--am-red);
}

.am-table-val {
  font-size: 15px;
  color: var(--am-label-2);
}

/* 纯正 iOS 开关 */
.ios-switch {
  width: 51px;
  height: 31px;
  border-radius: 999px;
  background: rgba(120, 120, 128, 0.36);
  position: relative;
  transition: background 0.2s ease;
  flex-shrink: 0;
}

.ios-switch::after {
  content: "";
  position: absolute;
  top: 2px;
  left: 2px;
  width: 27px;
  height: 27px;
  border-radius: 999px;
  background: #ffffff;
  box-shadow: 0 2px 5px rgba(0, 0, 0, 0.25);
  transition: transform 0.2s cubic-bezier(0.22, 1, 0.36, 1);
}

.ios-switch.on {
  background: #34c759;
}

.ios-switch.on::after {
  transform: translateX(20px);
}

.am-preset-strip {
  display: flex;
  gap: 8px;
  overflow-x: auto;
  scrollbar-width: none;
}

.am-preset-pill {
  flex: 1;
  min-width: 54px;
  height: 32px;
  border: none;
  border-radius: 8px;
  background: var(--am-surface-2);
  color: #ffffff;
  font-size: 13px;
  font-weight: 500;
  white-space: nowrap;
}

.am-preset-pill.active {
  background: var(--am-red);
}

.am-slider-row {
  padding: 12px 16px;
  position: relative;
}

.am-slider-row:not(.last)::after {
  content: "";
  position: absolute;
  left: 16px;
  right: 0;
  bottom: 0;
  height: 0.5px;
  background: var(--am-sep);
}

.am-slider-head {
  display: flex;
  justify-content: space-between;
  font-size: 15px;
  margin-bottom: 6px;
}

.am-slider-val {
  color: var(--am-label-2);
  font-variant-numeric: tabular-nums;
}

.ios-range {
  width: 100%;
  accent-color: #fa2d48;
}

/* ==================== 悬浮磨砂 Mini Player ==================== */
.am-mini-player {
  position: fixed;
  left: 10px;
  right: 10px;
  height: 58px;
  border-radius: 14px;
  background: rgba(36, 36, 38, 0.88);
  backdrop-filter: blur(22px) saturate(180%);
  -webkit-backdrop-filter: blur(22px) saturate(180%);
  border: 0.5px solid rgba(255, 255, 255, 0.12);
  box-shadow: 0 10px 30px rgba(0, 0, 0, 0.5);
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 8px 0 9px;
  overflow: hidden;
  z-index: 20;
}

.am-mini-cover {
  width: 40px;
  height: 40px;
  border-radius: 7px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.1);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.35);
}

.am-mini-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.am-mini-text {
  flex: 1;
  min-width: 0;
}

.am-mini-title {
  font-size: 15px;
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-mini-btn {
  width: 38px;
  height: 38px;
  border: none;
  background: transparent;
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.am-mini-progress {
  position: absolute;
  left: 12px;
  right: 12px;
  bottom: 0;
  height: 1.5px;
  background: rgba(255, 255, 255, 0.08);
}

.am-mini-progress-fill {
  height: 100%;
  background: rgba(255, 255, 255, 0.55);
}

/* ==================== 底部磨砂 Tab 栏 ==================== */
.am-tab-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  background: rgba(16, 16, 18, 0.9);
  backdrop-filter: blur(20px) saturate(180%);
  -webkit-backdrop-filter: blur(20px) saturate(180%);
  border-top: 0.5px solid rgba(255, 255, 255, 0.1);
  display: flex;
  z-index: 21;
}

.am-tab-item {
  flex: 1;
  height: 52px;
  border: none;
  background: transparent;
  color: rgba(235, 235, 245, 0.45);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
}

.am-tab-item.active {
  color: var(--am-red);
}

.am-tab-label {
  font-size: 10px;
  font-weight: 500;
}

/* ==================== Apple Music 全屏播放页 ==================== */
.am-np {
  position: fixed;
  inset: 0;
  z-index: 30;
  overflow: hidden;
  background: #0c0c0e;
  --lp-color: #ffffff;
  --lp-sub-font-size: 0.56em;
  --lyric-line-padding-x: 24px;
}

.am-np-bg {
  position: absolute;
  inset: 0;
  overflow: hidden;
  background: radial-gradient(circle at 30% 25%, #2b2235 0%, #111116 58%, #070709 100%);
}

.am-np-static-bg {
  position: absolute;
  inset: -16%;
  width: 132%;
  height: 132%;
  object-fit: cover;
  filter: blur(64px) saturate(1.55) brightness(0.56);
  pointer-events: none;
  transform: translateZ(0);
}

.am-np-scrim {
  position: absolute;
  inset: 0;
  background: linear-gradient(
    180deg,
    rgba(0, 0, 0, 0.22) 0%,
    rgba(0, 0, 0, 0.12) 45%,
    rgba(0, 0, 0, 0.52) 100%
  );
  pointer-events: none;
}

.am-np-inner {
  position: relative;
  z-index: 1;
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
}

.am-np-top-gesture {
  padding: 0 24px;
}

.am-np-grabber-hit {
  width: 100%;
  height: 28px;
  border: none;
  background: transparent;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 0;
}

.am-np-grabber {
  width: 38px;
  height: 5px;
  border-radius: 99px;
  background: rgba(255, 255, 255, 0.36);
}

/* 歌词模式顶部紧凑曲目栏 */
.am-np-compact-head {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 4px 0 12px;
}

.am-np-compact-meta {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 12px;
}

.am-np-thumb {
  width: 48px;
  height: 48px;
  flex-shrink: 0;
  border-radius: 8px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.14);
  box-shadow: 0 8px 20px rgba(0, 0, 0, 0.38);
  display: flex;
  align-items: center;
  justify-content: center;
}

.am-np-thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.am-np-compact-text {
  min-width: 0;
}

.am-np-compact-title {
  font-size: 16px;
  font-weight: 600;
  line-height: 1.25;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-np-compact-artist {
  font-size: 14px;
  color: rgba(255, 255, 255, 0.66);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-np-circle-btn {
  width: 32px;
  height: 32px;
  flex-shrink: 0;
  border: none;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.14);
  color: rgba(255, 255, 255, 0.92);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.am-np-circle-btn:active {
  background: rgba(255, 255, 255, 0.24);
}

/* 大封面舞台（纯正 Apple Music 比例） */
.am-np-cover-stage {
  flex: 1;
  min-height: 0;
  padding: 0 28px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
}

.am-np-art-slot {
  flex: 1;
  min-height: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 12px 0;
}

.am-np-art-frame {
  width: min(84vw, 356px, 43vh);
  aspect-ratio: 1;
  border-radius: 12px;
  overflow: hidden;
  box-shadow: 0 26px 64px rgba(0, 0, 0, 0.56);
  transform: scale(0.84);
  transition:
    transform 0.32s var(--ease-ios-nav, cubic-bezier(0.32, 0.72, 0, 1)),
    box-shadow 0.32s ease;
}

.am-np-art-frame.playing {
  transform: scale(1);
  box-shadow: 0 32px 72px rgba(0, 0, 0, 0.62);
}

.am-np-art-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.am-np-art-img.placeholder {
  background: rgba(255, 255, 255, 0.1);
  display: flex;
  align-items: center;
  justify-content: center;
  color: rgba(255, 255, 255, 0.4);
}

.am-np-info-bar {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 8px 0 18px;
}

.am-np-info-text {
  flex: 1;
  min-width: 0;
}

.am-np-title {
  font-size: 22px;
  font-weight: 700;
  line-height: 1.25;
  letter-spacing: -0.02em;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-np-artist {
  margin-top: 2px;
  font-size: 17px;
  color: rgba(255, 255, 255, 0.66);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 歌词舞台 */
.am-np-lyric-stage {
  flex: 1;
  min-height: 0;
  position: relative;
  font-size: 27px;
  font-weight: 700;
  mask-image: linear-gradient(180deg, transparent 0%, #000 7%, #000 90%, transparent 100%);
  -webkit-mask-image: linear-gradient(180deg, transparent 0%, #000 7%, #000 90%, transparent 100%);
}

/* 规避 amll-core 亮度窗口（当前行 +2）预建亮暗副本时 opacity 过渡闪烁及 WebView 图层延迟 */
.am-np-lyric-stage :deep([class*="lyricLine"]:not([class*="Wrapper"])) {
  content-visibility: visible;
}

.am-np-lyric-stage
  :deep(
    [class*="lyricLine"]:not([class*="Wrapper"]):not([class*="gradientMask"])
      > [class*="lyricMainLineBright"]
  ) {
  opacity: 0;
  transition: none;
}

.am-np-lyric-stage
  :deep(
    [class*="lyricLine"]:not([class*="Wrapper"]):not([class*="gradientMask"])
      > [class*="lyricMainLineDim"]
  ) {
  transition: none;
}

.am-np-empty-lyric {
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 16px;
}

.am-np-empty-title {
  font-size: 18px;
  font-weight: 600;
  color: rgba(255, 255, 255, 0.72);
}

.am-np-empty-actions {
  display: flex;
  gap: 10px;
}

.am-np-ghost-btn {
  padding: 9px 18px;
  border-radius: 999px;
  border: none;
  background: rgba(255, 255, 255, 0.16);
  color: #ffffff;
  font-size: 14px;
  font-weight: 500;
}

.am-return-btn {
  position: absolute;
  left: 50%;
  bottom: 14px;
  transform: translateX(-50%);
  z-index: 5;
  padding: 7px 16px;
  border: none;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.22);
  backdrop-filter: blur(12px);
  -webkit-backdrop-filter: blur(12px);
  color: #ffffff;
  font-size: 13px;
  font-weight: 600;
}

/* 底部统一控制区 */
.am-np-dock {
  padding: 4px 28px 2px;
}

.am-spectrum {
  width: 100%;
  height: 22px;
  display: block;
  margin-bottom: 4px;
}

.am-scrubber-wrap {
  margin-bottom: 14px;
}

.am-scrubber {
  position: relative;
  height: 24px;
  display: flex;
  align-items: center;
}

.am-scrubber-track {
  width: 100%;
  height: 6px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.22);
  overflow: hidden;
  transition: height 0.16s ease;
}

.am-scrubber.dragging .am-scrubber-track {
  height: 11px;
}

.am-scrubber-fill {
  height: 100%;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.88);
}

.am-scrubber-input {
  position: absolute;
  inset: 0;
  width: 100%;
  opacity: 0;
  margin: 0;
}

.am-time-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  color: rgba(255, 255, 255, 0.56);
}

.am-quality-pill {
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.02em;
  padding: 2px 7px;
  border-radius: 4px;
  background: rgba(255, 255, 255, 0.14);
  color: rgba(255, 255, 255, 0.82);
}

/* Apple Music 标志性裸图标 3 键播控 */
.am-transport {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 38px 20px;
}

.am-trans-btn {
  border: none;
  background: transparent;
  color: rgba(255, 255, 255, 0.94);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 999px;
  transition: transform 0.12s ease, opacity 0.12s ease;
}

.am-trans-btn.side {
  width: 46px;
  height: 46px;
}

.am-trans-btn.main {
  width: 56px;
  height: 56px;
}

.am-trans-btn:active {
  transform: scale(0.86);
  opacity: 0.72;
}

/* 底部 5 图标工具栏 */
.am-np-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 6px 4px;
}

.am-np-tool {
  width: 42px;
  height: 34px;
  border: none;
  border-radius: 10px;
  background: transparent;
  color: rgba(255, 255, 255, 0.56);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  transition: background 0.18s ease, color 0.18s ease;
}

.am-np-tool.mode-on {
  color: #ffffff;
  background: rgba(255, 255, 255, 0.14);
}

.am-np-tool.active {
  background: rgba(255, 255, 255, 0.88);
  color: #1c1c1e;
}

/* ==================== 底部 Sheet 弹层 ==================== */
.am-backdrop {
  position: fixed;
  inset: 0;
  z-index: 40;
  background: rgba(0, 0, 0, 0.56);
}

.am-sheet {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 41;
  background: #1c1c1e;
  border-top-left-radius: 18px;
  border-top-right-radius: 18px;
  padding: 10px 20px 20px;
}

.am-sheet.scrollable {
  max-height: 74%;
  overflow-y: auto;
}

.am-sheet-handle {
  width: 38px;
  height: 5px;
  border-radius: 99px;
  background: rgba(255, 255, 255, 0.25);
  margin: 0 auto 14px;
}

.am-sheet-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.am-sheet-title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
}

.am-sheet-title.spaced {
  margin-bottom: 14px;
}

.am-sheet-sub {
  margin: 2px 0 0;
  font-size: 13px;
  color: var(--am-label-2);
}

.am-queue-modes {
  display: flex;
  align-items: center;
  gap: 10px;
}

.am-mode-pill {
  width: 38px;
  height: 32px;
  border: none;
  border-radius: 8px;
  background: var(--am-surface-2);
  color: var(--am-label-2);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.am-mode-pill.active {
  background: var(--am-red);
  color: #ffffff;
}

.am-more-header {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
}

.am-textarea {
  width: 100%;
  height: 112px;
  border-radius: 10px;
  border: none;
  background: var(--am-surface-2);
  color: #ffffff;
  padding: 12px;
  font-size: 13px;
  margin-bottom: 12px;
  resize: none;
  outline: none;
}

.am-url-row {
  display: flex;
  gap: 8px;
}

.am-url-input {
  flex: 1;
  min-width: 0;
  height: 42px;
  border-radius: 10px;
  border: none;
  background: var(--am-surface-2);
  color: #ffffff;
  padding: 0 12px;
  font-size: 14px;
  outline: none;
}

.am-eq-grid {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 8px;
  margin: 12px 0;
}

.am-eq-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  background: var(--am-surface-2);
  border-radius: 10px;
  padding: 8px 4px;
}

.am-eq-val {
  font-size: 11px;
  color: var(--am-red);
  font-variant-numeric: tabular-nums;
}

.am-eq-label {
  font-size: 10px;
  color: var(--am-label-2);
}

.am-toast {
  position: fixed;
  left: 50%;
  top: 66px;
  transform: translateX(-50%);
  z-index: 60;
  padding: 9px 18px;
  border-radius: 999px;
  background: rgba(44, 44, 46, 0.94);
  backdrop-filter: blur(14px);
  -webkit-backdrop-filter: blur(14px);
  color: #ffffff;
  font-size: 13px;
  font-weight: 500;
  box-shadow: 0 8px 28px rgba(0, 0, 0, 0.48);
  max-width: 86vw;
  text-align: center;
}

.sheet-up-enter-active {
  transition:
    transform var(--dur-sheet-in, 270ms) var(--ease-ios-nav, cubic-bezier(0.32, 0.72, 0, 1)),
    opacity 190ms ease;
  will-change: transform, opacity;
}

.sheet-up-leave-active {
  transition:
    transform var(--dur-sheet-out, 200ms) var(--ease-press-in, cubic-bezier(0.2, 0, 0, 1)),
    opacity 160ms ease;
  will-change: transform, opacity;
}

.sheet-up-enter-from,
.sheet-up-leave-to {
  transform: translate3d(0, 100%, 0);
  opacity: 0.78;
}

.am-np.dragging {
  transition: none !important;
}

.fade-enter-active,
.fade-leave-active {
  transition: opacity 160ms ease;
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}

/* ==================== 我的（NCM 账号页） ==================== */
.am-ncm-badge {
  width: 68px;
  height: 68px;
  border-radius: 18px;
  background: linear-gradient(135deg, #fa2d48 0%, #c81932 100%);
  color: #ffffff;
  font-size: 20px;
  font-weight: 800;
  letter-spacing: 0.04em;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 16px;
  box-shadow: 0 12px 28px rgba(250, 45, 72, 0.35);
}

.am-profile-card {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 14px 16px;
  border-radius: 14px;
  background: var(--am-surface);
  margin-bottom: 16px;
}

.am-profile-avatar {
  width: 56px;
  height: 56px;
  border-radius: 999px;
  object-fit: cover;
  flex-shrink: 0;
  background: var(--am-surface-2);
}

.am-profile-meta {
  min-width: 0;
}

.am-profile-name {
  font-size: 19px;
  font-weight: 700;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-profile-sub {
  margin-top: 3px;
  font-size: 13px;
  color: var(--am-label-2);
  display: flex;
  align-items: center;
  gap: 6px;
}

.am-vip-tag {
  font-size: 10px;
  font-weight: 700;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(250, 45, 72, 0.22);
  color: #ff6b7f;
}

.am-account-shortcuts {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  margin-bottom: 8px;
}

.am-shortcut-card {
  border: none;
  border-radius: 14px;
  padding: 16px 14px;
  min-height: 112px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  text-align: left;
  color: #ffffff;
}

.am-shortcut-card.daily {
  background: linear-gradient(145deg, #fa2d48 0%, #8e142d 100%);
}

.am-shortcut-card.liked {
  background: linear-gradient(145deg, #3c1e3e 0%, #1c1c28 100%);
}

.am-shortcut-date {
  font-size: 32px;
  font-weight: 800;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}

.am-shortcut-heart {
  color: #fa2d48;
  display: inline-flex;
}

.am-shortcut-title {
  font-size: 16px;
  font-weight: 700;
}

.am-shortcut-sub {
  margin-top: 2px;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.72);
}

.daily-hero-tile {
  background: linear-gradient(145deg, #fa2d48 0%, #7d1127 100%);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  color: #ffffff;
}

.daily-day {
  font-size: 72px;
  font-weight: 800;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}

.daily-cap {
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.08em;
  opacity: 0.9;
}

/* 歌词候选列表与回滚按钮 */
.am-chevron.red {
  color: var(--am-red);
}

.am-url-row.spaced {
  margin-bottom: 12px;
}

.am-tint-btn.sm,
.am-neutral-btn.sm {
  height: 38px;
  font-size: 14px;
  gap: 5px;
}

.am-neutral-btn.full {
  width: 100%;
  height: 44px;
}

.am-cand-list {
  margin-bottom: 14px;
  border-radius: 12px;
  background: var(--am-surface-2);
  overflow: hidden;
}

.am-cand-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  position: relative;
}

.am-cand-row:active {
  background: rgba(255, 255, 255, 0.08);
}

.am-cand-row:not(:last-child)::after {
  content: "";
  position: absolute;
  left: 12px;
  right: 0;
  bottom: 0;
  height: 0.5px;
  background: var(--am-sep);
}

.am-cand-row .am-track-body {
  border-bottom: none;
  padding: 0;
}

.am-src-tag {
  display: inline-block;
  font-size: 10px;
  font-weight: 700;
  padding: 1px 5px;
  border-radius: 4px;
  margin-right: 4px;
  background: rgba(255, 255, 255, 0.14);
  color: #ffffff;
}

.am-src-tag.ncm {
  background: rgba(250, 45, 72, 0.25);
  color: #ff8e9e;
}

.am-src-tag.qm {
  background: rgba(48, 209, 88, 0.22);
  color: #7ee89c;
}

.am-src-tag.kg {
  background: rgba(10, 132, 255, 0.24);
  color: #7ac0ff;
}

.am-sheet-note {
  margin: -6px 0 12px;
  font-size: 13px;
  color: var(--am-label-2);
  line-height: 1.45;
}

/* ==================== 旗舰质感精修与微交互动效 ==================== */
/* 封面 0.5px 内描边：防止暗色专辑封面与纯黑底色融成一片 */
.am-album-art-wrap,
.am-editorial-art-wrap,
.am-hero-art-wrap,
.am-row-art,
.am-mini-cover,
.am-np-thumb,
.am-np-art-frame {
  position: relative;
}

.am-album-art-wrap::after,
.am-editorial-art-wrap::after,
.am-hero-art-wrap::after,
.am-row-art::after,
.am-mini-cover::after,
.am-np-thumb::after,
.am-np-art-frame::after {
  content: "";
  position: absolute;
  inset: 0;
  border-radius: inherit;
  box-shadow: inset 0 0 0 0.5px rgba(255, 255, 255, 0.14);
  pointer-events: none;
}

/* 资料库分类图标容器微质感 */
.am-cat-icon {
  width: 34px;
  height: 34px;
  border-radius: 9px;
  background: rgba(250, 45, 72, 0.14);
  color: var(--am-red);
}

.am-category-row {
  transition: background 0.16s ease, transform 0.16s cubic-bezier(0.22, 1, 0.36, 1);
}

.am-category-row:active {
  transform: scale(0.985);
}

/* 卡片与按钮统一弹性按压反馈 */
.am-album-card,
.am-editorial-card,
.am-browse-tile,
.am-shortcut-card,
.am-tint-btn,
.am-neutral-btn,
.am-solid-btn,
.am-np-circle-btn,
.am-mini-player,
.am-tab-item {
  transition:
    transform 0.16s cubic-bezier(0.22, 1, 0.36, 1),
    background 0.18s ease,
    opacity 0.18s ease;
}

.am-editorial-card:active {
  transform: scale(0.975);
}

.am-shortcut-card {
  position: relative;
  overflow: hidden;
  box-shadow:
    0 10px 26px rgba(0, 0, 0, 0.36),
    inset 0 0.5px 0 rgba(255, 255, 255, 0.22);
}

.am-shortcut-card::after {
  content: "";
  position: absolute;
  top: -28px;
  right: -28px;
  width: 96px;
  height: 96px;
  border-radius: 999px;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.18) 0%, transparent 72%);
  pointer-events: none;
}

.am-shortcut-card:active {
  transform: scale(0.96);
}

.am-tint-btn:active,
.am-neutral-btn:active,
.am-solid-btn:active {
  transform: scale(0.97);
}

.am-tab-item:active svg {
  transform: scale(0.88);
}

.am-tab-item svg {
  transition: transform 0.18s cubic-bezier(0.22, 1, 0.36, 1);
}

/* 搜索浏览类别瓷砖：微光泽 + 右下角唱片水印 */
.am-browse-tile {
  position: relative;
  overflow: hidden;
  box-shadow:
    0 8px 22px rgba(0, 0, 0, 0.38),
    inset 0 0.5px 0 rgba(255, 255, 255, 0.22);
}

.am-browse-tile::after {
  content: "";
  position: absolute;
  right: -18px;
  bottom: -24px;
  width: 72px;
  height: 72px;
  border-radius: 999px;
  border: 14px solid rgba(255, 255, 255, 0.13);
  pointer-events: none;
}

.am-browse-label {
  position: relative;
  z-index: 1;
  text-shadow: 0 1px 8px rgba(0, 0, 0, 0.25);
}

/* Mini Player 双行排版与高光磨砂边缘 */
.am-mini-player {
  background: rgba(34, 34, 38, 0.88);
  backdrop-filter: blur(26px) saturate(190%);
  -webkit-backdrop-filter: blur(26px) saturate(190%);
  box-shadow:
    0 12px 32px rgba(0, 0, 0, 0.55),
    inset 0 0.5px 0 rgba(255, 255, 255, 0.18);
}

.am-mini-player:active {
  transform: scale(0.982);
}

.am-mini-title {
  font-size: 14.5px;
  font-weight: 600;
  line-height: 1.25;
}

.am-mini-artist {
  font-size: 11.5px;
  line-height: 1.25;
  color: rgba(235, 235, 245, 0.6);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.am-mini-progress-fill {
  background: linear-gradient(90deg, rgba(255, 255, 255, 0.48), rgba(255, 255, 255, 0.82));
}

/* 播放页封面弹性缩放与可点击品质徽章 */
.am-np-art-frame {
  transition:
    transform 0.38s cubic-bezier(0.18, 1.24, 0.34, 1),
    box-shadow 0.38s ease;
}

.am-quality-pill {
  border: none;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2.5px 8px;
  border-radius: 5px;
  background: rgba(255, 255, 255, 0.15);
  color: rgba(255, 255, 255, 0.88);
  transition: background 0.15s ease, transform 0.14s ease;
}

.am-quality-pill:active {
  background: rgba(255, 255, 255, 0.28);
  transform: scale(0.94);
}

.am-pill-caret {
  font-size: 9px;
  opacity: 0.72;
}

/* 列表行右侧值与音质选择样式 */
.am-row-right-val {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 15px;
  color: var(--am-label-2);
}

.am-table-row.quality-row {
  padding-top: 10px;
  padding-bottom: 10px;
}

.am-quality-item-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.am-quality-desc {
  font-size: 12px;
  color: var(--am-label-2);
}

.am-check-dot {
  color: var(--am-red);
  font-size: 17px;
  font-weight: 700;
}

/* 纯 CSS 播放中跳动音柱（暂停自动静止，零 JS 开销） */
.am-eq-bars {
  width: 14px;
  height: 14px;
  display: inline-flex;
  align-items: flex-end;
  justify-content: space-between;
  flex-shrink: 0;
  margin-right: 4px;
}

.am-eq-bars span {
  width: 3px;
  height: 100%;
  border-radius: 2px;
  background: var(--am-red);
  transform-origin: bottom;
  animation: eq-bounce 0.85s ease-in-out infinite;
}

.am-eq-bars span:nth-child(2) {
  animation-delay: -0.28s;
}

.am-eq-bars span:nth-child(3) {
  animation-delay: -0.56s;
}

.am-eq-bars.paused span {
  animation-play-state: paused;
  transform: scaleY(0.28);
}

@keyframes eq-bounce {
  0%,
  100% {
    transform: scaleY(0.28);
  }
  50% {
    transform: scaleY(1);
  }
}

/* 页面与弹层过渡动画 */
.mini-slide-enter-active,
.mini-slide-leave-active {
  transition:
    transform 240ms var(--ease-ios-nav, cubic-bezier(0.32, 0.72, 0, 1)),
    opacity 180ms ease;
}

.mini-slide-enter-from,
.mini-slide-leave-to {
  transform: translate3d(0, 18px, 0) scale(0.96);
  opacity: 0;
}

.stage-fade-enter-active,
.stage-fade-leave-active {
  transition:
    opacity 160ms ease,
    transform 190ms var(--ease-spring-out, cubic-bezier(0.22, 1, 0.36, 1));
}

.stage-fade-enter-from {
  opacity: 0;
  transform: scale(0.965);
}

.stage-fade-leave-to {
  opacity: 0;
  transform: scale(0.985);
}

.am-row-action,
.am-mini-btn,
.am-np-tool,
.am-nav-back,
.am-text-red-btn,
.am-icon-red-btn {
  transition:
    transform var(--dur-press-out, 180ms) var(--ease-spring-out, cubic-bezier(0.22, 1, 0.36, 1)),
    opacity 140ms ease,
    background 140ms ease;
}

.am-row-action:active,
.am-mini-btn:active,
.am-np-tool:active,
.am-icon-red-btn:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.86);
  opacity: 0.76;
}

.am-nav-back:active,
.am-text-red-btn:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.92);
  opacity: 0.76;
}

.am-table-row:active .ios-switch::after {
  width: 31px;
}

.am-table-row:active .ios-switch.on::after {
  transform: translateX(16px);
}

.am-track-row {
  transition:
    transform var(--dur-press-out, 180ms) var(--ease-spring-out, cubic-bezier(0.22, 1, 0.36, 1)),
    background 140ms ease;
}

.am-track-row:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.992);
}

/* 音质真实回显与降级状态样式 */
.am-quality-pill.degraded {
  background: rgba(255, 159, 10, 0.22);
  color: #ffd080;
}

.am-quality-pill.trial {
  background: rgba(250, 45, 72, 0.24);
  color: #ff8e9e;
}

.am-quality-summary {
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--am-surface-2);
  margin-bottom: 12px;
}

.am-qs-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.am-qs-label {
  font-size: 13px;
  color: var(--am-label-2);
}

.am-qs-val {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 15px;
  font-weight: 600;
  color: #ffffff;
}

.am-qs-badge {
  font-size: 10px;
  font-weight: 700;
  padding: 2px 6px;
  border-radius: 4px;
}

.am-qs-badge.matched {
  background: rgba(48, 209, 88, 0.2);
  color: #7ee89c;
}

.am-qs-badge.degraded {
  background: rgba(255, 159, 10, 0.22);
  color: #ffd080;
}

.am-qs-badge.trial {
  background: rgba(250, 45, 72, 0.24);
  color: #ff8e9e;
}

.am-qs-meta {
  margin-top: 6px;
  display: flex;
  flex-wrap: wrap;
  gap: 6px 12px;
  font-size: 12px;
  color: var(--am-label-2);
  font-variant-numeric: tabular-nums;
}

.am-actual-tag {
  display: inline-block;
  margin-left: 6px;
  font-size: 10px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(255, 159, 10, 0.22);
  color: #ffd080;
  vertical-align: middle;
}

/* 设置项：紧凑列表密度 */
.am-shell.compact-list .am-track-row {
  padding-top: 6px;
  padding-bottom: 6px;
  min-height: 48px;
}

.am-shell.compact-list .am-row-art {
  width: 38px;
  height: 38px;
  border-radius: 6px;
}

.am-shell.compact-list .am-track-title {
  font-size: 14px;
}

.am-shell.compact-list .am-track-sub {
  font-size: 12px;
}

/* 设置项：减少动态效果 */
.am-shell.reduce-motion *,
.am-shell.reduce-motion *::before,
.am-shell.reduce-motion *::after {
  animation-duration: 0.01ms !important;
  animation-iteration-count: 1 !important;
  transition-duration: 0.01ms !important;
}

/* 红心按钮高亮 */
.am-np-circle-btn.liked {
  color: var(--am-red);
}

/* 我的页：本机 2x2 快捷入口 */
.am-quick-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 10px;
  margin-bottom: 16px;
}

.am-quick-tile {
  border: none;
  border-radius: 14px;
  background: var(--am-surface);
  padding: 13px 14px;
  display: flex;
  align-items: center;
  gap: 11px;
  text-align: left;
  transition: transform 0.14s ease, background 0.14s ease;
}

.am-quick-tile:active {
  transform: scale(0.97);
  background: var(--am-surface-2);
}

.am-quick-ico {
  flex-shrink: 0;
}

.am-quick-ico.red {
  color: #fa2d48;
}

.am-quick-ico.purple {
  color: #bf5af2;
}

.am-quick-ico.blue {
  color: #0a84ff;
}

.am-quick-ico.pink {
  color: #ff375f;
}

.am-quick-text {
  min-width: 0;
}

.am-quick-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--am-label);
}

.am-quick-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--am-label-2);
  font-variant-numeric: tabular-nums;
}

.am-section-head.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.am-inline-empty {
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.04);
  font-size: 13px;
  color: var(--am-label-2);
  margin-bottom: 14px;
}

.am-onboard.compact {
  margin-top: 24px;
  padding: 24px 18px;
}

.am-group-label.tight {
  margin: 12px 0 6px 6px;
}

/* 歌词时间轴微调行 */
.am-offset-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 12px;
  background: var(--am-surface-2);
  margin-bottom: 12px;
}

.am-offset-label {
  font-size: 13px;
  color: var(--am-label-2);
  white-space: nowrap;
}

.am-offset-btns {
  display: flex;
  align-items: center;
  gap: 5px;
}

.am-offset-btn,
.am-offset-val {
  height: 28px;
  padding: 0 8px;
  border: none;
  border-radius: 7px;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.am-offset-btn {
  background: rgba(255, 255, 255, 0.1);
  color: #ffffff;
}

.am-offset-btn:active {
  background: rgba(255, 255, 255, 0.22);
}

.am-offset-val {
  min-width: 50px;
  background: rgba(250, 45, 72, 0.16);
  color: #ff8e9e;
  font-weight: 600;
}
</style>

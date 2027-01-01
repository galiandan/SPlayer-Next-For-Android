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
  type NativePlaybackState,
  type NativeQueueState,
  type NativeScannedTrack,
  type NativeTrackMeta,
} from "./androidBridge";
import {
  fetchNcmPlaylists,
  fetchNcmPlaylistTracks,
  fetchOnlineLyric,
  matchBestOnlineLyric,
  searchOnline,
  type OnlinePlatform,
  type OnlinePlaylist,
} from "./platformApi";
import MobileIcon from "./MobileIcon.vue";

type TabKey = "library" | "discover" | "search" | "settings";
type LibraryView = "songs" | "albums" | "artists" | "folders";
type PowerMode = "eco" | "balanced" | "vivid";
type DrawerKind = "none" | "queue" | "dsp" | "lyric" | "url" | "more";

const POWER_MODE_KEY = "splayer_mobile_power_mode";
const LIBRARY_CACHE_KEY = "splayer_mobile_library_v1";
const LYRIC_RETURN_DELAY_MS = 3500;

const settings = useSettingsStore();

// 安全区（由 Android WindowInsets 注入，单位 CSS dp）
const safeTop = ref(0);
const safeBottom = ref(0);

// 顶层导航与全屏播放器状态
const activeTab = ref<TabKey>("library");
const playerExpanded = ref(false);
const playerCenterMode = ref<"lyric" | "cover">("lyric");
const activeDrawer = ref<DrawerKind>("none");

// 权限与本地曲库（复用 Rust scanner.rs）
const hasAudioPermission = ref(false);
const scanning = ref(false);
const libraryView = ref<LibraryView>("songs");
const libraryTracks = shallowRef<MobileQueueItem[]>([]);
const selectedGroupKey = ref<string | null>(null);
const selectedGroupTitle = ref("");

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

// 播放队列与当前播放状态
const queueItems = shallowRef<MobileQueueItem[]>([]);
const currentIndex = ref(-1);
const repeatMode = ref<"list" | "one" | "off">("list");
const shuffleMode = ref<"off" | "on">("off");

const title = ref("未在播放");
const artist = ref("从曲库或搜索选择一首歌");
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

// 功耗与视觉模式
const loadSavedPowerMode = (): PowerMode => {
  try {
    const raw = localStorage.getItem(POWER_MODE_KEY);
    if (raw === "eco" || raw === "balanced" || raw === "vivid") return raw;
  } catch {
    // 忽略存储异常
  }
  return "eco";
};
const powerMode = ref<PowerMode>(loadSavedPowerMode());
const showSpectrum = ref(powerMode.value === "vivid");
const bgEngine = ref<PlayerBgRenderer>("mesh");

const useWebglBg = computed(() => powerMode.value !== "eco" && playerExpanded.value);
const bgFps = computed(() => (powerMode.value === "vivid" ? 30 : 12));
const bgScale = computed(() => (powerMode.value === "vivid" ? 0.45 : 0.28));

// 歌词状态
const amllRef = ref<InstanceType<typeof AMLLLyrics> | null>(null);
const lyricLines = shallowRef<LyricLine[]>([]);
const lyricSourceLabel = ref("");
const matchingLyric = ref(false);
const showTranslation = ref(true);
const showRomanization = ref(true);
const enableLyricBlur = ref(powerMode.value === "vivid");
let lastLyricTrackKey = "";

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

/** 曲库分组（专辑 / 歌手 / 文件夹） */
const libraryGroups = computed(() => {
  const mode = libraryView.value;
  if (mode === "songs") return [];
  const map = new Map<string, { key: string; title: string; subtitle: string; coverUrl: string; tracks: MobileQueueItem[] }>();
  for (const t of libraryTracks.value) {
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
});

const activeGroupTracks = computed(() => {
  if (!selectedGroupKey.value) return [];
  return libraryGroups.value.find((g) => g.key === selectedGroupKey.value)?.tracks ?? [];
});

const showToast = (msg: string): void => {
  toastText.value = msg;
  if (toastTimer) clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    toastText.value = "";
    toastTimer = null;
  }, 2400);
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
  player.setCurrentTime(getCurrentTime(), true);
};

const scheduleLyricReturn = (): void => {
  if (lyricLines.value.length === 0) return;
  clearLyricReturnTimer();
  showReturnToCurrent.value = true;
  if (isTouchingLyrics) return;
  lyricReturnTimer = setTimeout(() => {
    lyricReturnTimer = null;
    if (!isTouchingLyrics) returnToCurrentLyric();
  }, LYRIC_RETURN_DELAY_MS);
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
  powerMode.value = mode;
  try {
    localStorage.setItem(POWER_MODE_KEY, mode);
  } catch {
    // 忽略
  }
  showSpectrum.value = mode === "vivid";
  enableLyricBlur.value = mode === "vivid";
  syncFftActive();
};

const toggleSpectrum = (): void => {
  showSpectrum.value = !showSpectrum.value;
  syncFftActive();
};

/** 合并译文/音译到逐字歌词行（简易按时间戳最近邻对齐） */
const mergeAuxLrc = (lines: LyricLine[], rawAux: string | undefined, field: "translatedLyric" | "romanLyric"): void => {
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

/** 统一解析多种歌词格式 */
const applyRawLyric = (
  raw: string,
  label: string,
  hintedFormat?: string,
  trans?: string,
  roma?: string,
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
    clearLyricReturnTimer();
    showReturnToCurrent.value = false;
    lyricLines.value = lines;
    lyricSourceLabel.value = `${label}${hasWordTiming(lines) ? " · 逐字" : " · 逐行"}`;
    amllRef.value?.setCurrentTime(getCurrentTime(), true);
    return true;
  } catch (err) {
    console.warn("[mobile-lyric] 解析歌词失败:", err);
    return false;
  }
};

/** 自动读取本地内嵌/外置歌词，无歌词时按平台或关键词自动匹配在线逐字歌词 */
const resolveTrackLyric = async (meta: NativeTrackMeta): Promise<void> => {
  const item = meta.queueItem ?? currentQueueItem.value;
  const trackKey = `${item?.id ?? ""}|${meta.title ?? ""}|${meta.artist ?? ""}`;
  if (trackKey === lastLyricTrackKey && lyricLines.value.length > 0) return;
  lastLyricTrackKey = trackKey;

  lyricLines.value = [];
  lyricSourceLabel.value = "";
  clearLyricReturnTimer();
  showReturnToCurrent.value = false;

  // 1. 先检查本地外置/内嵌歌词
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
      candidates.push({ label: ext.format.toUpperCase(), format: ext.format, content: ext.content, score: rank(ext.format) + 1 });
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
    if (applyRawLyric(c.content, c.label, c.format || undefined)) return;
  }

  // 2. 在线歌曲：直接向对应平台拉取 YRC / QRC / KRC 逐字歌词
  if (item && (item.source === "ncm" || item.source === "qm" || item.source === "kg")) {
    matchingLyric.value = true;
    const online = await fetchOnlineLyric(item).catch(() => null);
    matchingLyric.value = false;
    if (trackKey === lastLyricTrackKey && online) {
      applyRawLyric(online.content, online.label, online.format, online.trans, online.roma);
    }
    return;
  }

  // 3. 本地歌曲无内嵌歌词时自动在线匹配一次
  if (meta.title && meta.title !== "未知曲目") {
    matchingLyric.value = true;
    const matched = await matchBestOnlineLyric(meta.title, meta.artist || "", meta.duration || 0).catch(() => null);
    matchingLyric.value = false;
    if (trackKey === lastLyricTrackKey && matched) {
      applyRawLyric(matched.content, matched.label, matched.format, matched.trans, matched.roma);
    }
  }
};

const manualMatchOnlineLyric = async (): Promise<void> => {
  if (!hasTrack.value) return;
  matchingLyric.value = true;
  activeDrawer.value = "none";
  const matched = await matchBestOnlineLyric(title.value, artist.value, durationMs.value / 1000).catch(() => null);
  matchingLyric.value = false;
  if (matched && applyRawLyric(matched.content, matched.label, matched.format, matched.trans, matched.roma)) {
    showToast(`已匹配 ${matched.label} 歌词`);
  } else {
    showToast("未找到合适的在线歌词");
  }
};

const applyTrackMeta = (meta: NativeTrackMeta): void => {
  loadingTrack.value = false;
  if (!meta.ok) {
    errorText.value = meta.error || "加载音频失败";
    return;
  }
  errorText.value = "";
  title.value = meta.title?.trim() || "未知曲目";
  album.value = meta.album?.trim() || "";
  artist.value = [meta.artist?.trim(), album.value].filter(Boolean).join(" · ") || "未知歌手";
  coverUrl.value = meta.coverUrl || meta.queueItem?.coverUrl || "";
  currentSource.value = meta.queueItem?.source || meta.source || "";
  durationMs.value = Math.max(0, Math.round((meta.duration || 0) * 1000));
  setDuration(durationMs.value);

  const parts: string[] = [];
  if (meta.codec) parts.push(meta.codec.toUpperCase());
  if (meta.sampleRate) parts.push(`${(meta.sampleRate / 1000).toFixed(meta.sampleRate % 1000 === 0 ? 0 : 1)}kHz`);
  if (meta.bitsPerSample) parts.push(`${meta.bitsPerSample}bit`);
  if (meta.outputSampleRate) parts.push(`${meta.outputSampleRate}Hz`);
  formatBadge.value = parts.join(" · ");

  void resolveTrackLyric(meta);
};

const applyPlaybackState = (snap: NativePlaybackState): void => {
  const prevPlaying = playerState.value === "playing";
  playerState.value = snap.state;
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
    const synced = setCurrentTime(enginePosMs, { force: prevPlaying !== (snap.state === "playing") });
    amllRef.value?.setCurrentTime(synced, false);
  }
  const nowPlaying = snap.state === "playing";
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

const enqueueTrack = (item: MobileQueueItem): void => {
  getAndroidBridge()?.appendQueueItem(JSON.stringify(item));
  showToast(`已加入队列：${item.title}`);
};

const togglePlay = (): void => {
  const bridge = getAndroidBridge();
  if (!bridge) return;
  if (isPlaying.value) bridge.pause();
  else bridge.play();
};

const skipPrev = (): void => {
  loadingTrack.value = true;
  lastLyricTrackKey = "";
  getAndroidBridge()?.prev();
};

const skipNext = (): void => {
  loadingTrack.value = true;
  lastLyricTrackKey = "";
  getAndroidBridge()?.next();
};

const cycleRepeatMode = (): void => {
  const next = repeatMode.value === "list" ? "one" : repeatMode.value === "one" ? "off" : "list";
  repeatMode.value = next;
  getAndroidBridge()?.setRepeatMode(next);
  showToast(next === "list" ? "列表循环" : next === "one" ? "单曲循环" : "播完停止");
};

const toggleShuffleMode = (): void => {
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
  amllRef.value?.setCurrentTime(targetMs, true);
  getAndroidBridge()?.seek(targetMs);
};

const handleLyricSeek = (timeMs: number): void => {
  clearLyricReturnTimer();
  showReturnToCurrent.value = false;
  positionMs.value = timeMs;
  setCurrentTime(timeMs, { force: true });
  amllRef.value?.lyricPlayer?.resetScroll();
  amllRef.value?.setCurrentTime(timeMs, true);
  getAndroidBridge()?.seek(timeMs);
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
  searching.value = true;
  try {
    searchResults.value = await searchOnline(kw, searchPlatform.value);
  } catch {
    showToast("搜索失败，请检查网络");
  } finally {
    searching.value = false;
  }
};

watch(activeTab, (tab) => {
  if (tab === "discover") void loadPlaylists();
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
  if (applyRawLyric(pasteLyricInput.value, "手动粘贴")) {
    pasteLyricInput.value = "";
    activeDrawer.value = "none";
    showToast("歌词已应用");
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

const updateSpeed = (e: Event): void => {
  const val = Number((e.target as HTMLInputElement).value);
  speed.value = val;
  syncPlaybackSpeed(val);
  getAndroidBridge()?.setSpeed(val);
};

const updatePitch = (e: Event): void => {
  const val = Number((e.target as HTMLInputElement).value);
  pitch.value = val;
  getAndroidBridge()?.setPitch(val);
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

// 全屏播放器下拉关闭手势
let sheetDragStartY = 0;
const onPlayerHeaderTouchStart = (e: TouchEvent): void => {
  sheetDragStartY = e.touches[0]?.clientY ?? 0;
};
const onPlayerHeaderTouchEnd = (e: TouchEvent): void => {
  const endY = e.changedTouches[0]?.clientY ?? 0;
  if (endY - sheetDragStartY > 70) {
    playerExpanded.value = false;
  }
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
  if (activePlaylist.value) {
    activePlaylist.value = null;
    return true;
  }
  if (selectedGroupKey.value) {
    selectedGroupKey.value = null;
    return true;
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
    if (applyRawLyric(content, fileName || "外置歌词")) {
      showToast(`已加载歌词：${fileName}`);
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

  const rawInit = getAndroidBridge()?.getInitialState();
  if (rawInit) {
    try {
      const parsed = JSON.parse(rawInit) as {
        safeTop?: number;
        safeBottom?: number;
        hasAudioPermission?: boolean;
        track?: NativeTrackMeta | null;
        queue?: NativeQueueState | null;
        state?: NativePlaybackState | null;
      };
      if (typeof parsed.safeTop === "number") safeTop.value = parsed.safeTop;
      if (typeof parsed.safeBottom === "number") safeBottom.value = parsed.safeBottom;
      if (typeof parsed.hasAudioPermission === "boolean") {
        hasAudioPermission.value = parsed.hasAudioPermission;
      }
      if (parsed.queue) applyQueueState(parsed.queue);
      if (parsed.track) applyTrackMeta(parsed.track);
      if (parsed.state) applyPlaybackState(parsed.state);
    } catch (err) {
      console.warn("[mobile] 解析初始状态失败:", err);
    }
  }

  // 有权限且无缓存时自动触发一次 Rust 扫描
  if (hasAudioPermission.value && libraryTracks.value.length === 0) {
    scanning.value = true;
    getAndroidBridge()?.scanLocalMusic();
  }
});

onUnmounted(() => {
  document.removeEventListener("visibilitychange", onVisibilityChange);
  clearLyricReturnTimer();
  if (toastTimer) clearTimeout(toastTimer);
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
});
</script>

<template>
  <div class="app-shell">
    <!-- 主页面区域 -->
    <div
      class="main-viewport"
      :style="{
        paddingTop: `${Math.max(10, safeTop)}px`,
        paddingBottom: `${hasTrack ? 132 + safeBottom : 68 + safeBottom}px`,
      }"
    >
      <!-- Tab 1: 本地曲库 -->
      <section v-if="activeTab === 'library'" class="tab-page">
        <header class="page-header">
          <div>
            <h1 class="page-title">曲库</h1>
            <p class="page-sub">
              {{ libraryTracks.length > 0 ? `${libraryTracks.length} 首本地音乐 · Rust 引擎` : "本地音乐库" }}
            </p>
          </div>
          <div class="header-pills">
            <button class="circle-action" title="导入单文件" @click="handlePickAudio">
              <MobileIcon name="plus" :size="18" />
            </button>
            <button
              class="circle-action"
              :class="{ spinning: scanning }"
              title="重新扫描"
              @click="triggerScan"
            >
              <MobileIcon name="refresh" :size="18" />
            </button>
          </div>
        </header>

        <!-- 未授权引导卡片 -->
        <div v-if="!hasAudioPermission && libraryTracks.length === 0" class="permission-card">
          <div class="perm-icon">
            <MobileIcon name="library" :size="28" />
          </div>
          <div class="perm-title">扫描手机里的本地音乐</div>
          <div class="perm-desc">授予音频读取权限后，将直接用 Rust scanner.rs 提取 FLAC / MP3 / M4A 标签与封面</div>
          <div class="perm-actions">
            <button class="pill-btn primary" @click="triggerScan">授权并扫描</button>
            <button class="pill-btn" @click="handlePickAudio">仅选择单曲</button>
          </div>
        </div>

        <template v-else>
          <!-- 分组视图切换 -->
          <div class="segment-row">
            <button
              v-for="tab in ([
                { key: 'songs', label: '全部' },
                { key: 'albums', label: '专辑' },
                { key: 'artists', label: '歌手' },
                { key: 'folders', label: '文件夹' },
              ] as const)"
              :key="tab.key"
              class="segment-pill"
              :class="{ active: libraryView === tab.key }"
              @click="libraryView = tab.key; selectedGroupKey = null"
            >
              {{ tab.label }}
            </button>
          </div>

          <div v-if="scanning" class="inline-status">正在调用 Rust 引擎扫描本地音频…</div>

          <!-- 分组详情子视图 -->
          <template v-if="selectedGroupKey">
            <div class="subview-bar" @click="selectedGroupKey = null">
              <MobileIcon name="back" :size="18" />
              <span class="subview-title">{{ selectedGroupTitle }}</span>
              <button
                class="play-all-chip"
                @click.stop="playTrackList(activeGroupTracks, 0)"
              >
                <MobileIcon name="play" :size="13" /> 播放全部
              </button>
            </div>
            <div class="track-list">
              <div
                v-for="(item, idx) in activeGroupTracks"
                :key="item.id"
                class="track-row"
                :class="{ current: currentQueueItem?.id === item.id }"
                @click="playTrackList(activeGroupTracks, idx)"
              >
                <div class="row-cover">
                  <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
                  <MobileIcon v-else name="music" :size="18" class="row-cover-icon" />
                </div>
                <div class="row-info">
                  <div class="row-title">{{ item.title }}</div>
                  <div class="row-sub">
                    {{ item.artist }}
                    <span v-if="item.codec" class="mini-tag">{{ item.codec.toUpperCase() }}</span>
                  </div>
                </div>
                <button class="row-more" @click.stop="enqueueTrack(item)">
                  <MobileIcon name="plus" :size="16" />
                </button>
              </div>
            </div>
          </template>

          <!-- 全部歌曲列表 -->
          <div v-else-if="libraryView === 'songs'" class="track-list">
            <div v-if="libraryTracks.length === 0 && !scanning" class="empty-block">
              <p>未扫描到音频文件</p>
              <button class="pill-btn primary" @click="triggerScan">重新扫描</button>
            </div>
            <div
              v-for="(item, idx) in libraryTracks"
              :key="item.id"
              class="track-row"
              :class="{ current: currentQueueItem?.id === item.id }"
              @click="playTrackList(libraryTracks, idx)"
            >
              <div class="row-cover">
                <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
                <MobileIcon v-else name="music" :size="18" class="row-cover-icon" />
              </div>
              <div class="row-info">
                <div class="row-title">{{ item.title }}</div>
                <div class="row-sub">
                  {{ item.artist }} · {{ item.album }}
                  <span v-if="item.codec" class="mini-tag">{{ item.codec.toUpperCase() }}</span>
                </div>
              </div>
              <span class="row-time">{{ formatDurationSec(item.duration) }}</span>
              <button class="row-more" @click.stop="enqueueTrack(item)">
                <MobileIcon name="plus" :size="16" />
              </button>
            </div>
          </div>

          <!-- 专辑 / 歌手 / 文件夹分组列表 -->
          <div v-else class="track-list">
            <div
              v-for="group in libraryGroups"
              :key="group.key"
              class="track-row"
              @click="selectedGroupKey = group.key; selectedGroupTitle = group.title"
            >
              <div class="row-cover" :class="{ round: libraryView === 'artists' }">
                <img v-if="group.coverUrl" :src="group.coverUrl" loading="lazy" alt="" />
                <MobileIcon
                  v-else
                  :name="libraryView === 'folders' ? 'folder' : libraryView === 'artists' ? 'user' : 'disc'"
                  :size="18"
                  class="row-cover-icon"
                />
              </div>
              <div class="row-info">
                <div class="row-title">{{ group.title }}</div>
                <div class="row-sub">{{ group.tracks.length }} 首 · {{ group.subtitle }}</div>
              </div>
            </div>
          </div>
        </template>
      </section>

      <!-- Tab 2: 发现（NCM 推荐歌单） -->
      <section v-else-if="activeTab === 'discover'" class="tab-page">
        <template v-if="activePlaylist">
          <div class="playlist-detail-header">
            <button class="circle-action" @click="activePlaylist = null">
              <MobileIcon name="back" :size="18" />
            </button>
            <span class="subview-title">歌单详情</span>
          </div>
          <div class="playlist-hero">
            <img :src="activePlaylist.coverUrl" alt="" class="playlist-hero-cover" />
            <div class="playlist-hero-meta">
              <div class="playlist-hero-title">{{ activePlaylist.name }}</div>
              <div class="playlist-hero-sub">
                NCM · {{ formatPlayCount(activePlaylist.playCount) }} 播放
              </div>
              <button
                v-if="activePlaylistTracks.length > 0"
                class="pill-btn primary"
                @click="playTrackList(activePlaylistTracks, 0)"
              >
                播放全部（{{ activePlaylistTracks.length }}）
              </button>
            </div>
          </div>
          <div v-if="loadingPlaylistTracks" class="inline-status">正在加载歌单曲目…</div>
          <div v-else class="track-list">
            <div
              v-for="(item, idx) in activePlaylistTracks"
              :key="item.id"
              class="track-row"
              :class="{ current: currentQueueItem?.id === item.id }"
              @click="playTrackList(activePlaylistTracks, idx)"
            >
              <div class="row-cover">
                <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
                <MobileIcon v-else name="music" :size="18" class="row-cover-icon" />
              </div>
              <div class="row-info">
                <div class="row-title">{{ item.title }}</div>
                <div class="row-sub">{{ item.artist }} · {{ item.album }}</div>
              </div>
              <button class="row-more" @click.stop="enqueueTrack(item)">
                <MobileIcon name="plus" :size="16" />
              </button>
            </div>
          </div>
        </template>

        <template v-else>
          <header class="page-header">
            <div>
              <h1 class="page-title">发现</h1>
              <p class="page-sub">NCM 精选推荐歌单</p>
            </div>
            <button class="circle-action" @click="playlists = []; loadPlaylists()">
              <MobileIcon name="refresh" :size="18" />
            </button>
          </header>
          <div v-if="loadingPlaylists" class="inline-status">正在加载推荐歌单…</div>
          <div class="playlist-grid">
            <div
              v-for="pl in playlists"
              :key="pl.id"
              class="playlist-card"
              @click="openPlaylist(pl)"
            >
              <div class="playlist-cover-wrap">
                <img :src="pl.coverUrl" loading="lazy" alt="" class="playlist-cover" />
                <span class="play-count-badge">{{ formatPlayCount(pl.playCount) }}</span>
              </div>
              <div class="playlist-name">{{ pl.name }}</div>
            </div>
          </div>
        </template>
      </section>

      <!-- Tab 3: 在线搜索（NCM / QM / KG） -->
      <section v-else-if="activeTab === 'search'" class="tab-page">
        <header class="page-header">
          <div>
            <h1 class="page-title">搜索</h1>
            <p class="page-sub">聚合 NCM · QM · KG 曲库与逐字歌词</p>
          </div>
        </header>

        <div class="search-bar">
          <MobileIcon name="search" :size="18" class="search-icon" />
          <input
            v-model="searchQuery"
            type="search"
            class="search-input"
            placeholder="搜索歌曲、歌手或专辑"
            @keyup.enter="runSearch"
          />
          <button class="search-go" @click="runSearch">搜索</button>
        </div>

        <div class="segment-row">
          <button
            v-for="p in ([
              { key: 'all', label: '全部' },
              { key: 'ncm', label: 'NCM' },
              { key: 'qm', label: 'QM' },
              { key: 'kg', label: 'KG' },
            ] as const)"
            :key="p.key"
            class="segment-pill"
            :class="{ active: searchPlatform === p.key }"
            @click="searchPlatform = p.key; if (searchQuery.trim()) runSearch()"
          >
            {{ p.label }}
          </button>
        </div>

        <div v-if="searching" class="inline-status">正在检索曲库…</div>
        <div v-else-if="searchResults.length === 0" class="empty-block">
          <p>输入关键词搜索 NCM / QM / KG 歌曲</p>
        </div>
        <div v-else class="track-list">
          <div
            v-for="(item, idx) in searchResults"
            :key="item.id"
            class="track-row"
            :class="{ current: currentQueueItem?.id === item.id }"
            @click="playTrackList(searchResults, idx)"
          >
            <div class="row-cover">
              <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
              <MobileIcon v-else name="music" :size="18" class="row-cover-icon" />
            </div>
            <div class="row-info">
              <div class="row-title">{{ item.title }}</div>
              <div class="row-sub">
                <span class="mini-tag" :class="item.source">{{ platformLabel(item.source) }}</span>
                {{ item.artist }}
              </div>
            </div>
            <span class="row-time">{{ formatDurationSec(item.duration) }}</span>
            <button class="row-more" @click.stop="enqueueTrack(item)">
              <MobileIcon name="plus" :size="16" />
            </button>
          </div>
        </div>
      </section>

      <!-- Tab 4: 设置（功耗 + Rust DSP + 音源工具） -->
      <section v-else class="tab-page">
        <header class="page-header">
          <div>
            <h1 class="page-title">设置</h1>
            <p class="page-sub">功耗模式 · Rust DSP · 工具</p>
          </div>
        </header>

        <div class="settings-card">
          <div class="card-heading">渲染功耗模式</div>
          <div class="segment-row compact">
            <button
              class="segment-pill"
              :class="{ active: powerMode === 'eco' }"
              @click="applyPowerMode('eco')"
            >
              省电（静态）
            </button>
            <button
              class="segment-pill"
              :class="{ active: powerMode === 'balanced' }"
              @click="applyPowerMode('balanced')"
            >
              均衡（12fps）
            </button>
            <button
              class="segment-pill"
              :class="{ active: powerMode === 'vivid' }"
              @click="applyPowerMode('vivid')"
            >
              流畅（30fps）
            </button>
          </div>
          <div class="setting-row" @click="toggleSpectrum">
            <span>底部 FFT 频谱可视化</span>
            <span class="chip" :class="{ on: showSpectrum }">{{ showSpectrum ? "开" : "关" }}</span>
          </div>
          <div class="setting-row" @click="settings.lyric.useAMSpring = !settings.lyric.useAMSpring">
            <span>AMLL 物理弹簧动效</span>
            <span class="chip" :class="{ on: settings.lyric.useAMSpring }">
              {{ settings.lyric.useAMSpring ? "开" : "关" }}
            </span>
          </div>
          <div class="setting-row" @click="enableLyricBlur = !enableLyricBlur">
            <span>歌词逐行景深模糊</span>
            <span class="chip" :class="{ on: enableLyricBlur }">{{ enableLyricBlur ? "开" : "关" }}</span>
          </div>
        </div>

        <div class="settings-card">
          <div class="card-heading">Rust 音频引擎 DSP</div>
          <div class="setting-row" @click="toggleNormalization">
            <span>响度均衡（Normalization）</span>
            <span class="chip" :class="{ on: normalizationEnabled }">
              {{ normalizationEnabled ? "开" : "关" }}
            </span>
          </div>
          <div class="setting-row" @click="toggleEq">
            <span>10 段均衡器（EQ）</span>
            <span class="chip" :class="{ on: eqEnabled }">{{ eqEnabled ? "开" : "关" }}</span>
          </div>
          <div class="preset-row">
            <button
              v-for="preset in EQ_PRESETS"
              :key="preset.name"
              class="preset-btn"
              @click="applyEqPreset(preset.gains)"
            >
              {{ preset.name }}
            </button>
          </div>
          <div class="param-block">
            <div class="param-label">倍速（Signalsmith Stretch）：{{ speed.toFixed(2) }}x</div>
            <input type="range" class="apple-slider" min="0.5" max="2" step="0.05" :value="speed" @input="updateSpeed" />
          </div>
          <div class="param-block">
            <div class="param-label">变调：{{ pitch > 0 ? `+${pitch}` : pitch }} 半音</div>
            <input type="range" class="apple-slider" min="-12" max="12" step="1" :value="pitch" @input="updatePitch" />
          </div>
        </div>

        <div class="settings-card">
          <div class="card-heading">音源与歌词工具</div>
          <div class="tool-grid">
            <button class="pill-btn" @click="triggerScan">重新扫描曲库</button>
            <button class="pill-btn" @click="handlePickAudio">打开单曲文件</button>
            <button class="pill-btn" @click="activeDrawer = 'url'">播放直链</button>
            <button class="pill-btn" @click="activeDrawer = 'lyric'">歌词管理</button>
          </div>
        </div>
      </section>
    </div>

    <!-- 底部悬浮 Mini Player（Apple Music 风格） -->
    <div
      v-if="hasTrack && !playerExpanded"
      class="mini-player"
      :style="{ bottom: `${62 + safeBottom}px` }"
      @click="playerExpanded = true"
    >
      <div class="mini-progress-track">
        <div class="mini-progress-fill" :style="{ width: `${progressPercent}%` }" />
      </div>
      <div class="mini-cover">
        <img v-if="coverUrl" :src="coverUrl" alt="" />
        <MobileIcon v-else name="music" :size="18" class="row-cover-icon" />
      </div>
      <div class="mini-meta">
        <div class="mini-title">{{ loadingTrack ? "正在加载…" : title }}</div>
        <div class="mini-artist">{{ artist }}</div>
      </div>
      <button class="mini-btn" @click.stop="togglePlay">
        <MobileIcon :name="isPlaying ? 'pause' : 'play'" :size="20" />
      </button>
      <button class="mini-btn" @click.stop="skipNext">
        <MobileIcon name="next" :size="20" />
      </button>
    </div>

    <!-- 底部导航栏 -->
    <nav class="bottom-nav" :style="{ paddingBottom: `${safeBottom}px` }">
      <button
        v-for="tab in ([
          { key: 'library', label: '曲库', icon: 'library' },
          { key: 'discover', label: '发现', icon: 'discover' },
          { key: 'search', label: '搜索', icon: 'search' },
          { key: 'settings', label: '设置', icon: 'settings' },
        ] as const)"
        :key="tab.key"
        class="nav-item"
        :class="{ active: activeTab === tab.key }"
        @click="activeTab = tab.key"
      >
        <MobileIcon :name="tab.icon" :size="21" />
        <span class="nav-label">{{ tab.label }}</span>
      </button>
    </nav>

    <!-- 全屏沉浸式播放页（参考 Apple Music / Salt Player / OuterTune 重新设计上下栏） -->
    <Transition name="sheet-up">
      <div v-if="playerExpanded" class="now-playing">
        <!-- 背景层 -->
        <div class="np-bg">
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
          <img v-else-if="coverUrl" :src="coverUrl" alt="" class="static-cover-bg" decoding="async" />
          <div class="np-scrim" />
        </div>

        <div
          class="np-content"
          :style="{
            paddingTop: `${Math.max(10, safeTop)}px`,
            paddingBottom: `${Math.max(16, safeBottom + 6)}px`,
          }"
        >
          <!-- 顶部拖拽条 + 干净的 Apple Music 风格紧凑曲目头 -->
          <div
            class="np-top-area"
            @touchstart.passive="onPlayerHeaderTouchStart"
            @touchend.passive="onPlayerHeaderTouchEnd"
          >
            <div class="np-grabber" @click="playerExpanded = false" />
            <header class="np-header">
              <button class="np-icon-btn" title="收起" @click="playerExpanded = false">
                <MobileIcon name="chevron-down" :size="24" />
              </button>

              <div
                class="np-track-pill"
                @click="playerCenterMode = playerCenterMode === 'lyric' ? 'cover' : 'lyric'"
              >
                <div class="np-mini-cover">
                  <img v-if="coverUrl" :src="coverUrl" alt="" />
                  <MobileIcon v-else name="music" :size="16" class="row-cover-icon" />
                </div>
                <div class="np-track-text">
                  <div class="np-title">{{ loadingTrack ? "正在加载…" : title }}</div>
                  <div class="np-artist">{{ artist }}</div>
                </div>
              </div>

              <button class="np-icon-btn" title="更多" @click="activeDrawer = 'more'">
                <MobileIcon name="more" :size="22" />
              </button>
            </header>
          </div>

          <!-- 中央舞台：AMLL 逐字歌词 ↔ 大封面模式 -->
          <main
            v-if="playerCenterMode === 'lyric'"
            class="np-lyric-stage"
            @touchstart.passive="onLyricTouchStart"
            @touchmove.passive="onLyricTouchMove"
            @touchend.passive="onLyricTouchEnd"
            @touchcancel.passive="onLyricTouchEnd"
            @wheel.passive="onLyricWheel"
          >
            <AMLLLyrics
              v-if="lyricLines.length > 0"
              ref="amllRef"
              :lyric-lines="lyricLines"
              :playing="isPlaying"
              :align-position="0.35"
              :enable-blur="enableLyricBlur"
              :show-translation="showTranslation"
              :show-romanization="showRomanization"
              :show-word-romanization="showRomanization"
              :initial-time="positionMs"
              @seek="handleLyricSeek"
            />
            <div v-else class="np-empty-lyric">
              <div class="np-empty-title">
                {{ matchingLyric ? "正在匹配逐字歌词…" : "暂无歌词" }}
              </div>
              <div class="np-empty-actions">
                <button class="np-ghost-chip" @click="manualMatchOnlineLyric">在线匹配逐字歌词</button>
                <button class="np-ghost-chip" @click="activeDrawer = 'lyric'">导入 / 粘贴</button>
              </div>
            </div>

            <Transition name="fade">
              <button
                v-if="showReturnToCurrent && lyricLines.length > 0"
                class="return-current-btn"
                @click="returnToCurrentLyric"
              >
                回到当前歌词
              </button>
            </Transition>
          </main>

          <main
            v-else
            class="np-cover-stage"
            @click="playerCenterMode = 'lyric'"
          >
            <div class="np-big-cover-wrap" :class="{ playing: isPlaying }">
              <img v-if="coverUrl" :src="coverUrl" alt="" class="np-big-cover" />
              <div v-else class="np-big-cover placeholder">
                <MobileIcon name="music" :size="68" />
              </div>
            </div>
            <div v-if="formatBadge || lyricSourceLabel" class="np-meta-chips">
              <span v-if="currentSource" class="np-quality-chip">{{ platformLabel(currentSource) }}</span>
              <span v-if="formatBadge" class="np-quality-chip">{{ formatBadge }}</span>
              <span v-if="lyricSourceLabel" class="np-quality-chip accent">{{ lyricSourceLabel }}</span>
            </div>
          </main>

          <!-- 底部控制区：极简进度条 + 对称 5 键播控 + 低干扰 3 图标底栏 -->
          <footer class="np-dock">
            <canvas v-if="showSpectrum" ref="spectrumCanvas" class="spectrum-canvas" />

            <!-- Apple Music 风格纤细进度条 -->
            <div class="np-progress-wrap">
              <div class="np-slider-box" :class="{ dragging: isSeekingUi }">
                <div class="np-slider-track">
                  <div class="np-slider-fill" :style="{ width: `${progressPercent}%` }" />
                </div>
                <input
                  type="range"
                  class="np-range-input"
                  min="0"
                  :max="Math.max(1, durationMs)"
                  :value="displayPositionMs"
                  @pointerdown="handleSeekStart"
                  @input="handleSeekInput"
                  @change="handleSeekEnd"
                  @pointercancel="handleSeekEnd"
                />
              </div>
              <div class="np-time-row">
                <span>{{ formatTime(displayPositionMs) }}</span>
                <span v-if="formatBadge && playerCenterMode === 'lyric'" class="np-inline-quality">
                  {{ formatBadge }}
                </span>
                <span>-{{ formatTime(remainingMs) }}</span>
              </div>
            </div>

            <!-- 主 5 键对称播控 -->
            <div class="np-transport">
              <button
                class="np-ctrl-sm"
                :class="{ active: shuffleMode === 'on' }"
                title="随机播放"
                @click="toggleShuffleMode"
              >
                <MobileIcon name="shuffle" :size="20" />
              </button>
              <button class="np-ctrl-md" title="上一曲" @click="skipPrev">
                <MobileIcon name="prev" :size="30" />
              </button>
              <button class="np-ctrl-play" title="播放/暂停" @click="togglePlay">
                <MobileIcon :name="isPlaying ? 'pause' : 'play'" :size="30" />
              </button>
              <button class="np-ctrl-md" title="下一曲" @click="skipNext">
                <MobileIcon name="next" :size="30" />
              </button>
              <button
                class="np-ctrl-sm"
                :class="{ active: repeatMode !== 'off' }"
                title="循环模式"
                @click="cycleRepeatMode"
              >
                <MobileIcon :name="repeatMode === 'one' ? 'repeat-one' : 'repeat'" :size="20" />
              </button>
            </div>

            <!-- 底部 3 图标工具栏（模仿 Apple Music 安静克制的布局） -->
            <div class="np-footer-tools">
              <button
                class="np-tool-btn"
                :class="{ active: playerCenterMode === 'lyric' }"
                title="歌词/封面切换"
                @click="playerCenterMode = playerCenterMode === 'lyric' ? 'cover' : 'lyric'"
              >
                <MobileIcon name="lyrics" :size="21" />
              </button>
              <button
                class="np-tool-btn"
                :class="{ active: eqEnabled || normalizationEnabled }"
                title="音效与功耗"
                @click="activeDrawer = 'dsp'"
              >
                <MobileIcon name="eq" :size="21" />
              </button>
              <button class="np-tool-btn" title="播放队列" @click="activeDrawer = 'queue'">
                <MobileIcon name="queue" :size="21" />
              </button>
            </div>
          </footer>
        </div>
      </div>
    </Transition>

    <!-- 弹层遮罩 -->
    <div v-if="activeDrawer !== 'none'" class="drawer-backdrop" @click="activeDrawer = 'none'" />

    <!-- 播放队列抽屉 -->
    <section
      v-if="activeDrawer === 'queue'"
      class="drawer-sheet drawer-scroll"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="drawer-handle" />
      <div class="drawer-header-row">
        <h3 class="drawer-title">播放队列（{{ queueItems.length }}）</h3>
        <button class="text-action" @click="getAndroidBridge()?.clearQueue()">清空</button>
      </div>
      <div v-if="queueItems.length === 0" class="inline-status">队列为空</div>
      <div
        v-for="(item, idx) in queueItems"
        :key="`${item.id}_${idx}`"
        class="track-row compact"
        :class="{ current: idx === currentIndex }"
        @click="getAndroidBridge()?.playQueueIndex(idx); activeDrawer = 'none'"
      >
        <div class="row-info">
          <div class="row-title">{{ item.title }}</div>
          <div class="row-sub">
            <span class="mini-tag" :class="item.source">{{ platformLabel(item.source) }}</span>
            {{ item.artist }}
          </div>
        </div>
        <button class="row-more" @click.stop="getAndroidBridge()?.removeQueueIndex(idx)">
          <MobileIcon name="close" :size="16" />
        </button>
      </div>
    </section>

    <!-- 更多菜单抽屉 -->
    <section
      v-if="activeDrawer === 'more'"
      class="drawer-sheet"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="drawer-handle" />
      <h3 class="drawer-title">曲目与显示</h3>
      <button class="menu-row" @click="manualMatchOnlineLyric">在线匹配逐字歌词（NCM / QM / KG）</button>
      <button class="menu-row" @click="activeDrawer = 'lyric'">导入或粘贴歌词</button>
      <button class="menu-row" @click="activeDrawer = 'dsp'">Rust DSP 与功耗设置</button>
      <button class="menu-row" @click="activeDrawer = 'url'">播放网络直链</button>
      <button class="menu-row" @click="handlePickAudio">选择本地音频文件</button>
    </section>

    <!-- 歌词导入/粘贴抽屉 -->
    <section
      v-if="activeDrawer === 'lyric'"
      class="drawer-sheet"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="drawer-handle" />
      <h3 class="drawer-title">歌词管理</h3>
      <div class="drawer-grid">
        <button class="pill-btn primary" @click="manualMatchOnlineLyric">在线匹配逐字</button>
        <button class="pill-btn" @click="handlePickLyric">选择本地歌词文件</button>
      </div>
      <div class="drawer-grid">
        <button class="pill-btn" @click="showTranslation = !showTranslation">
          翻译：{{ showTranslation ? "开" : "关" }}
        </button>
        <button class="pill-btn" @click="showRomanization = !showRomanization">
          音译：{{ showRomanization ? "开" : "关" }}
        </button>
      </div>
      <textarea
        v-model="pasteLyricInput"
        class="lyric-textarea"
        placeholder="直接粘贴 LRC / YRC / QRC / TTML 歌词文本…"
      />
      <button class="pill-btn primary full-btn" @click="handlePasteLyric">应用粘贴的歌词</button>
    </section>

    <!-- 直链输入抽屉 -->
    <section
      v-if="activeDrawer === 'url'"
      class="drawer-sheet"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="drawer-handle" />
      <h3 class="drawer-title">播放网络直链</h3>
      <div class="input-group">
        <input
          v-model="urlInput"
          type="url"
          class="text-input"
          placeholder="输入 FLAC / MP3 / OGG / WAV 直链"
          @keyup.enter="handleLoadUrl"
        />
        <button class="pill-btn primary" @click="handleLoadUrl">播放</button>
      </div>
    </section>

    <!-- DSP + 功耗抽屉 -->
    <section
      v-if="activeDrawer === 'dsp'"
      class="drawer-sheet drawer-scroll"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="drawer-handle" />
      <h3 class="drawer-title">Rust DSP 与功耗模式</h3>
      <div class="segment-row compact">
        <button class="segment-pill" :class="{ active: powerMode === 'eco' }" @click="applyPowerMode('eco')">
          省电
        </button>
        <button class="segment-pill" :class="{ active: powerMode === 'balanced' }" @click="applyPowerMode('balanced')">
          均衡 12fps
        </button>
        <button class="segment-pill" :class="{ active: powerMode === 'vivid' }" @click="applyPowerMode('vivid')">
          流畅 30fps
        </button>
      </div>
      <div class="setting-row" @click="toggleSpectrum">
        <span>底部 FFT 频谱</span>
        <span class="chip" :class="{ on: showSpectrum }">{{ showSpectrum ? "开" : "关" }}</span>
      </div>
      <div class="setting-row" @click="toggleNormalization">
        <span>响度均衡（Normalization）</span>
        <span class="chip" :class="{ on: normalizationEnabled }">{{ normalizationEnabled ? "开" : "关" }}</span>
      </div>
      <div class="setting-row" @click="toggleEq">
        <span>10 段均衡器（EQ）</span>
        <span class="chip" :class="{ on: eqEnabled }">{{ eqEnabled ? "开" : "关" }}</span>
      </div>
      <div class="preset-row">
        <button
          v-for="preset in EQ_PRESETS"
          :key="preset.name"
          class="preset-btn"
          @click="applyEqPreset(preset.gains)"
        >
          {{ preset.name }}
        </button>
      </div>
      <div class="eq-grid">
        <div v-for="(label, idx) in EQ_LABELS" :key="label" class="eq-item">
          <span class="eq-val">{{ eqBands[idx] > 0 ? `+${eqBands[idx]}` : eqBands[idx] }}</span>
          <input
            type="range"
            class="eq-slider"
            min="-12"
            max="12"
            step="1"
            :value="eqBands[idx]"
            @input="updateEqBand(idx, Number(($event.target as HTMLInputElement).value))"
          />
          <span class="eq-label">{{ label }}</span>
        </div>
      </div>
      <div class="param-block">
        <div class="param-label">倍速：{{ speed.toFixed(2) }}x</div>
        <input type="range" class="apple-slider" min="0.5" max="2" step="0.05" :value="speed" @input="updateSpeed" />
      </div>
      <div class="param-block">
        <div class="param-label">变调：{{ pitch > 0 ? `+${pitch}` : pitch }} 半音</div>
        <input type="range" class="apple-slider" min="-12" max="12" step="1" :value="pitch" @input="updatePitch" />
      </div>
      <div v-if="powerMode !== 'eco'" class="param-block">
        <div class="param-label">背景引擎</div>
        <div class="preset-row">
          <button
            v-for="mode in (['mesh', 'isolation', 'titanium'] as PlayerBgRenderer[])"
            :key="mode"
            class="preset-btn"
            :class="{ active: bgEngine === mode }"
            @click="bgEngine = mode"
          >
            {{ mode }}
          </button>
        </div>
      </div>
    </section>

    <!-- 轻量 Toast -->
    <Transition name="fade">
      <div v-if="toastText" class="toast-pill">{{ toastText }}</div>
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
    -apple-system, BlinkMacSystemFont, "PingFang SC", "Noto Sans SC", "HarmonyOS Sans", sans-serif;
  background: #0b0d12;
  color: #f4f6fb;
}
button {
  font: inherit;
  color: inherit;
  cursor: pointer;
}
</style>

<style scoped>
.app-shell {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  background: #0b0d12;
}

.main-viewport {
  width: 100%;
  height: 100%;
  overflow-y: auto;
  -webkit-overflow-scrolling: touch;
}

.tab-page {
  padding: 6px 16px 20px;
}

.page-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 0 12px;
}

.page-title {
  margin: 0;
  font-size: 28px;
  font-weight: 800;
  letter-spacing: -0.5px;
}

.page-sub {
  margin: 2px 0 0;
  font-size: 12px;
  color: rgba(244, 246, 251, 0.56);
}

.header-pills {
  display: flex;
  gap: 8px;
}

.circle-action {
  width: 38px;
  height: 38px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  background: rgba(255, 255, 255, 0.08);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.circle-action.spinning {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

.segment-row {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
  overflow-x: auto;
  scrollbar-width: none;
}

.segment-row.compact {
  margin: 6px 0 12px;
}

.segment-pill {
  padding: 6px 14px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  background: rgba(255, 255, 255, 0.06);
  color: rgba(255, 255, 255, 0.72);
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
}

.segment-pill.active {
  background: #ff5a5f;
  border-color: #ff5a5f;
  color: #fff;
}

.permission-card {
  margin-top: 28px;
  padding: 28px 20px;
  border-radius: 20px;
  background: rgba(255, 255, 255, 0.06);
  border: 1px solid rgba(255, 255, 255, 0.1);
  text-align: center;
}

.perm-icon {
  width: 56px;
  height: 56px;
  border-radius: 16px;
  background: rgba(255, 90, 95, 0.2);
  color: #ff8a8d;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 12px;
}

.perm-title {
  font-size: 17px;
  font-weight: 700;
}

.perm-desc {
  margin: 8px 0 18px;
  font-size: 13px;
  line-height: 1.5;
  color: rgba(255, 255, 255, 0.62);
}

.perm-actions {
  display: flex;
  justify-content: center;
  gap: 10px;
}

.inline-status {
  padding: 18px 0;
  text-align: center;
  font-size: 13px;
  color: rgba(255, 255, 255, 0.58);
}

.empty-block {
  padding: 40px 16px;
  text-align: center;
  color: rgba(255, 255, 255, 0.55);
  font-size: 13px;
}

.subview-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 0 12px;
}

.subview-title {
  flex: 1;
  font-size: 16px;
  font-weight: 700;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.play-all-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 6px 12px;
  border: none;
  border-radius: 999px;
  background: #ff5a5f;
  color: #fff;
  font-size: 12px;
  font-weight: 600;
}

.track-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.track-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 6px;
  border-radius: 12px;
}

.track-row:active {
  background: rgba(255, 255, 255, 0.08);
}

.track-row.current .row-title {
  color: #ff7a7e;
}

.track-row.compact {
  padding: 10px 4px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.06);
  border-radius: 0;
}

.row-cover {
  width: 48px;
  height: 48px;
  flex-shrink: 0;
  border-radius: 10px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.08);
  display: flex;
  align-items: center;
  justify-content: center;
}

.row-cover.round {
  border-radius: 999px;
}

.row-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.row-cover-icon {
  color: rgba(255, 255, 255, 0.45);
}

.row-info {
  flex: 1;
  min-width: 0;
}

.row-title {
  font-size: 15px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.row-sub {
  margin-top: 2px;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.56);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  display: flex;
  align-items: center;
  gap: 5px;
}

.mini-tag {
  font-size: 9px;
  font-weight: 700;
  padding: 1px 4px;
  border-radius: 4px;
  background: rgba(255, 255, 255, 0.14);
  color: rgba(255, 255, 255, 0.85);
}

.mini-tag.ncm {
  background: rgba(239, 68, 68, 0.25);
  color: #fca5a5;
}

.mini-tag.qm {
  background: rgba(34, 197, 94, 0.25);
  color: #86efac;
}

.mini-tag.kg {
  background: rgba(59, 130, 246, 0.25);
  color: #93c5fd;
}

.row-time {
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  color: rgba(255, 255, 255, 0.42);
}

.row-more {
  width: 30px;
  height: 30px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: rgba(255, 255, 255, 0.55);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

/* 发现歌单 */
.playlist-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 14px;
}

.playlist-cover-wrap {
  position: relative;
  aspect-ratio: 1;
  border-radius: 14px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.08);
}

.playlist-cover {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.play-count-badge {
  position: absolute;
  top: 6px;
  right: 6px;
  font-size: 10px;
  padding: 2px 6px;
  border-radius: 999px;
  background: rgba(0, 0, 0, 0.56);
  color: #fff;
}

.playlist-name {
  margin-top: 6px;
  font-size: 13px;
  line-height: 1.35;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.playlist-detail-header {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}

.playlist-hero {
  display: flex;
  gap: 14px;
  margin-bottom: 16px;
}

.playlist-hero-cover {
  width: 108px;
  height: 108px;
  border-radius: 14px;
  object-fit: cover;
  flex-shrink: 0;
}

.playlist-hero-meta {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 8px;
}

.playlist-hero-title {
  font-size: 16px;
  font-weight: 700;
  line-height: 1.3;
}

.playlist-hero-sub {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.58);
}

/* 搜索 */
.search-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 44px;
  padding: 0 6px 0 12px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.09);
  margin-bottom: 12px;
}

.search-icon {
  color: rgba(255, 255, 255, 0.5);
}

.search-input {
  flex: 1;
  border: none;
  background: transparent;
  color: #fff;
  font-size: 14px;
  outline: none;
}

.search-go {
  border: none;
  border-radius: 10px;
  background: #ff5a5f;
  color: #fff;
  padding: 7px 14px;
  font-size: 13px;
  font-weight: 600;
}

/* 设置页 */
.settings-card {
  padding: 14px 16px;
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.055);
  border: 1px solid rgba(255, 255, 255, 0.08);
  margin-bottom: 14px;
}

.card-heading {
  font-size: 13px;
  font-weight: 700;
  color: rgba(255, 255, 255, 0.65);
  margin-bottom: 8px;
}

.tool-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

/* 悬浮 Mini Player */
.mini-player {
  position: fixed;
  left: 10px;
  right: 10px;
  height: 58px;
  border-radius: 16px;
  background: rgba(26, 29, 41, 0.96);
  border: 1px solid rgba(255, 255, 255, 0.12);
  box-shadow: 0 10px 28px rgba(0, 0, 0, 0.45);
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 8px 0 8px;
  overflow: hidden;
  z-index: 15;
}

.mini-progress-track {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 2px;
  background: rgba(255, 255, 255, 0.08);
}

.mini-progress-fill {
  height: 100%;
  background: #ff5a5f;
}

.mini-cover {
  width: 42px;
  height: 42px;
  border-radius: 10px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.1);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.mini-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.mini-meta {
  flex: 1;
  min-width: 0;
}

.mini-title {
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mini-artist {
  font-size: 11px;
  color: rgba(255, 255, 255, 0.58);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mini-btn {
  width: 38px;
  height: 38px;
  border: none;
  background: transparent;
  color: #fff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

/* 底部导航 */
.bottom-nav {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  background: rgba(14, 16, 23, 0.96);
  border-top: 1px solid rgba(255, 255, 255, 0.08);
  display: flex;
  z-index: 16;
}

.nav-item {
  flex: 1;
  height: 58px;
  border: none;
  background: transparent;
  color: rgba(255, 255, 255, 0.48);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
}

.nav-item.active {
  color: #ff696e;
}

.nav-label {
  font-size: 10px;
  font-weight: 600;
}

/* 全屏 Now Playing 播放器 */
.now-playing {
  position: fixed;
  inset: 0;
  z-index: 30;
  overflow: hidden;
  background: #0b0d12;
  --lp-color: #ffffff;
  --lp-sub-font-size: 0.56em;
  --lyric-line-padding-x: 20px;
}

.np-bg {
  position: absolute;
  inset: 0;
  overflow: hidden;
  background: radial-gradient(circle at 20% 20%, #26294a 0%, #10121c 55%, #08090f 100%);
}

.static-cover-bg {
  position: absolute;
  inset: -14%;
  width: 128%;
  height: 128%;
  object-fit: cover;
  filter: blur(56px) saturate(1.35) brightness(0.58);
  pointer-events: none;
  transform: translateZ(0);
}

.np-scrim {
  position: absolute;
  inset: 0;
  background: linear-gradient(
    180deg,
    rgba(0, 0, 0, 0.28) 0%,
    rgba(0, 0, 0, 0.14) 48%,
    rgba(0, 0, 0, 0.62) 100%
  );
  pointer-events: none;
}

.np-content {
  position: relative;
  z-index: 1;
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
}

.np-top-area {
  padding: 2px 12px 6px;
}

.np-grabber {
  width: 38px;
  height: 4px;
  border-radius: 99px;
  background: rgba(255, 255, 255, 0.32);
  margin: 0 auto 8px;
}

.np-header {
  display: flex;
  align-items: center;
  gap: 8px;
}

.np-icon-btn {
  width: 40px;
  height: 40px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: rgba(255, 255, 255, 0.85);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.np-icon-btn:active {
  background: rgba(255, 255, 255, 0.12);
}

.np-track-pill {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 4px 8px;
}

.np-mini-cover {
  width: 40px;
  height: 40px;
  flex-shrink: 0;
  border-radius: 9px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.14);
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.32);
  display: flex;
  align-items: center;
  justify-content: center;
}

.np-mini-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.np-track-text {
  min-width: 0;
  text-align: left;
}

.np-title {
  font-size: 15px;
  font-weight: 700;
  line-height: 1.25;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.np-artist {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.68);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.np-lyric-stage {
  flex: 1;
  min-height: 0;
  position: relative;
  font-size: 26px;
  font-weight: 700;
  mask-image: linear-gradient(180deg, transparent 0%, #000 7%, #000 90%, transparent 100%);
  -webkit-mask-image: linear-gradient(180deg, transparent 0%, #000 7%, #000 90%, transparent 100%);
}

.np-empty-lyric {
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 14px;
  font-weight: 500;
}

.np-empty-title {
  font-size: 17px;
  color: rgba(255, 255, 255, 0.72);
}

.np-empty-actions {
  display: flex;
  gap: 10px;
}

.np-ghost-chip {
  padding: 8px 16px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.22);
  background: rgba(255, 255, 255, 0.1);
  color: #fff;
  font-size: 13px;
}

.np-cover-stage {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 12px 32px;
  gap: 20px;
}

.np-big-cover-wrap {
  width: min(76vw, 320px);
  aspect-ratio: 1;
  border-radius: 20px;
  overflow: hidden;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.5);
  transform: scale(0.92);
  transition: transform 0.35s cubic-bezier(0.22, 1, 0.36, 1);
}

.np-big-cover-wrap.playing {
  transform: scale(1);
}

.np-big-cover {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.np-big-cover.placeholder {
  background: rgba(255, 255, 255, 0.1);
  display: flex;
  align-items: center;
  justify-content: center;
  color: rgba(255, 255, 255, 0.45);
}

.np-meta-chips {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 6px;
}

.np-quality-chip {
  font-size: 11px;
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.14);
  color: rgba(255, 255, 255, 0.88);
}

.np-quality-chip.accent {
  background: rgba(79, 209, 197, 0.24);
  color: #a3f7ef;
}

.return-current-btn {
  position: absolute;
  left: 50%;
  bottom: 14px;
  transform: translateX(-50%);
  z-index: 5;
  padding: 6px 16px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.24);
  background: rgba(22, 25, 36, 0.82);
  color: #fff;
  font-size: 12px;
  font-weight: 600;
}

/* 底部控制区 */
.np-dock {
  padding: 6px 24px 6px;
}

.spectrum-canvas {
  width: 100%;
  height: 26px;
  display: block;
  margin-bottom: 4px;
}

.np-progress-wrap {
  margin-bottom: 12px;
}

.np-slider-box {
  position: relative;
  height: 24px;
  display: flex;
  align-items: center;
}

.np-slider-track {
  width: 100%;
  height: 4px;
  border-radius: 99px;
  background: rgba(255, 255, 255, 0.24);
  overflow: hidden;
  transition: height 0.15s ease;
}

.np-slider-box.dragging .np-slider-track {
  height: 8px;
}

.np-slider-fill {
  height: 100%;
  border-radius: 99px;
  background: rgba(255, 255, 255, 0.92);
}

.np-range-input {
  position: absolute;
  inset: 0;
  width: 100%;
  opacity: 0;
  margin: 0;
}

.np-time-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  color: rgba(255, 255, 255, 0.58);
}

.np-inline-quality {
  font-size: 10px;
  padding: 1px 7px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.12);
  color: rgba(255, 255, 255, 0.78);
}

.np-transport {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 6px 14px;
}

.np-ctrl-sm {
  width: 40px;
  height: 40px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: rgba(255, 255, 255, 0.45);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.np-ctrl-sm.active {
  color: #fff;
}

.np-ctrl-md {
  width: 52px;
  height: 52px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: rgba(255, 255, 255, 0.92);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.np-ctrl-md:active,
.np-ctrl-play:active {
  transform: scale(0.92);
}

.np-ctrl-play {
  width: 66px;
  height: 66px;
  border: none;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.95);
  color: #11131a;
  box-shadow: 0 12px 30px rgba(0, 0, 0, 0.35);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  transition: transform 0.12s ease;
}

.np-footer-tools {
  display: flex;
  align-items: center;
  justify-content: space-around;
  padding-top: 2px;
}

.np-tool-btn {
  width: 44px;
  height: 36px;
  border: none;
  border-radius: 10px;
  background: transparent;
  color: rgba(255, 255, 255, 0.5);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.np-tool-btn.active {
  color: #fff;
  background: rgba(255, 255, 255, 0.14);
}

/* 抽屉弹层 */
.drawer-backdrop {
  position: fixed;
  inset: 0;
  z-index: 40;
  background: rgba(0, 0, 0, 0.48);
}

.drawer-sheet {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 41;
  background: rgba(22, 25, 36, 0.98);
  border-top-left-radius: 22px;
  border-top-right-radius: 22px;
  border-top: 1px solid rgba(255, 255, 255, 0.12);
  padding: 10px 18px 20px;
}

.drawer-scroll {
  max-height: 72%;
  overflow-y: auto;
}

.drawer-handle {
  width: 40px;
  height: 4px;
  border-radius: 99px;
  background: rgba(255, 255, 255, 0.25);
  margin: 0 auto 12px;
}

.drawer-header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.drawer-title {
  margin: 0 0 12px;
  font-size: 16px;
  font-weight: 700;
}

.drawer-header-row .drawer-title {
  margin: 0;
}

.text-action {
  border: none;
  background: transparent;
  color: #ff7a7e;
  font-size: 13px;
  font-weight: 600;
}

.menu-row {
  width: 100%;
  text-align: left;
  padding: 14px 4px;
  border: none;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  background: transparent;
  font-size: 14px;
}

.drawer-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  margin-bottom: 10px;
}

.input-group {
  display: flex;
  gap: 8px;
}

.text-input {
  flex: 1;
  height: 40px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.16);
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
  padding: 0 12px;
  font-size: 13px;
}

.lyric-textarea {
  width: 100%;
  height: 110px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.16);
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
  padding: 10px 12px;
  font-size: 12px;
  margin: 6px 0 10px;
  resize: none;
}

.pill-btn {
  height: 38px;
  padding: 0 14px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: rgba(255, 255, 255, 0.1);
  color: #fff;
  font-size: 13px;
  font-weight: 600;
}

.pill-btn.primary {
  background: #ff5a5f;
  border-color: #ff5a5f;
}

.full-btn {
  width: 100%;
}

.setting-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 11px 0;
  border-bottom: 1px solid rgba(255, 255, 255, 0.07);
  font-size: 14px;
}

.setting-row:last-child {
  border-bottom: none;
}

.chip {
  font-size: 11px;
  padding: 3px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.12);
  color: rgba(255, 255, 255, 0.72);
}

.chip.on {
  background: rgba(79, 209, 197, 0.28);
  color: #a3f7ef;
}

.preset-row {
  display: flex;
  gap: 8px;
  margin: 10px 0;
  flex-wrap: wrap;
}

.preset-btn {
  flex: 1;
  min-width: 50px;
  height: 32px;
  border-radius: 10px;
  border: 1px solid rgba(255, 255, 255, 0.14);
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
  font-size: 12px;
}

.preset-btn.active {
  background: rgba(255, 90, 95, 0.35);
  border-color: #ff5a5f;
}

.eq-grid {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 8px;
  margin: 6px 0 12px;
}

.eq-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  background: rgba(255, 255, 255, 0.06);
  border-radius: 10px;
  padding: 6px 4px;
}

.eq-slider {
  width: 100%;
  accent-color: #4fd1c5;
}

.eq-val {
  font-size: 10px;
  color: #9ff7ee;
}

.eq-label {
  font-size: 10px;
  color: rgba(255, 255, 255, 0.65);
}

.param-block {
  margin: 10px 0;
}

.param-label {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.78);
  margin-bottom: 4px;
}

.apple-slider {
  width: 100%;
  accent-color: #ff5a5f;
}

.toast-pill {
  position: fixed;
  left: 50%;
  top: 68px;
  transform: translateX(-50%);
  z-index: 60;
  padding: 8px 16px;
  border-radius: 999px;
  background: rgba(28, 31, 44, 0.94);
  border: 1px solid rgba(255, 255, 255, 0.16);
  font-size: 12px;
  color: #fff;
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.4);
  max-width: 86vw;
  text-align: center;
}

.sheet-up-enter-active,
.sheet-up-leave-active {
  transition: transform 0.28s cubic-bezier(0.22, 1, 0.36, 1), opacity 0.24s ease;
}

.sheet-up-enter-from,
.sheet-up-leave-to {
  transform: translateY(100%);
  opacity: 0.7;
}

.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s ease;
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}
</style>

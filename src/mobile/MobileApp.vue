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
  type NativePlaybackState,
  type NativeTrackMeta,
} from "./androidBridge";

const settings = useSettingsStore();

// 安全区（由 Android WindowInsets 注入）
const safeTop = ref(0);
const safeBottom = ref(0);

// 曲目与播放状态
const title = ref("未加载音频");
const artist = ref("点击下方选择本地音频或输入直链");
const album = ref("");
const coverUrl = ref("");
const formatBadge = ref("");
const errorText = ref("");
const loading = ref(false);

const playerState = ref<"idle" | "playing" | "paused" | "stopped">("idle");
const positionMs = ref(0);
const durationMs = ref(0);
const isSeekingUi = ref(false);
const seekPreviewMs = ref(0);

// 歌词状态
const amllRef = ref<InstanceType<typeof AMLLLyrics> | null>(null);
const lyricLines = shallowRef<LyricLine[]>([]);
const lyricSourceLabel = ref("");
const lyricWordTimed = ref(false);

// 界面视图与弹层
const activeDrawer = ref<"none" | "dsp" | "source" | "lyric">("none");
const urlInput = ref("");
const pasteLyricInput = ref("");
const showTranslation = ref(true);
const showRomanization = ref(true);
const enableLyricBlur = ref(true);
const bgEngine = ref<PlayerBgRenderer>("mesh");

// DSP 状态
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

// FFT 频谱绘制
const spectrumCanvas = ref<HTMLCanvasElement | null>(null);
const smoothLevels = new Float32Array(28);
let latestFft: number[] = [];
let spectrumRaf = 0;

const isPlaying = computed(() => playerState.value === "playing");
const displayPositionMs = computed(() => (isSeekingUi.value ? seekPreviewMs.value : positionMs.value));

const formatTime = (ms: number): string => {
  const totalSec = Math.max(0, Math.floor(ms / 1000));
  const m = Math.floor(totalSec / 60);
  const s = totalSec % 60;
  return `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
};

/** 尝试解析各种歌词格式（TTML / YRC / QRC / KRC / LRC 等），优先保留逐字时间轴 */
const applyRawLyric = (raw: string, label: string, hintedFormat?: string): boolean => {
  const trimmed = raw?.trim();
  if (!trimmed) return false;
  try {
    const detected = (hintedFormat || detectFormat(trimmed) || "lrc") as LyricFormat;
    const parsed = parseLyric({ content: trimmed, format: detected });
    const lines = Array.isArray(parsed?.lines) ? parsed.lines : [];
    if (lines.length === 0) return false;
    lyricLines.value = lines;
    lyricWordTimed.value = hasWordTiming(lines);
    lyricSourceLabel.value = `${label}${lyricWordTimed.value ? " · 逐字" : " · 逐行"}`;
    const nowMs = getCurrentTime();
    amllRef.value?.setCurrentTime(nowMs, true);
    return true;
  } catch (err) {
    console.warn("[mobile-lyric] 解析歌词失败:", err);
    return false;
  }
};

/** 按外置逐字 > 内嵌顺序自动挑选最佳歌词 */
const pickBestTrackLyric = (meta: NativeTrackMeta): void => {
  lyricLines.value = [];
  lyricSourceLabel.value = "";
  lyricWordTimed.value = false;

  const rank = (fmt: string): number => {
    const lower = fmt.toLowerCase();
    if (lower.includes("ttml")) return 5;
    if (lower.includes("yrc")) return 4;
    if (lower.includes("qrc")) return 4;
    if (lower.includes("krc")) return 4;
    if (lower.includes("esrc")) return 4;
    if (lower.includes("lys")) return 3;
    return 1;
  };

  const candidates: Array<{ label: string; format: string; content: string; score: number }> = [];
  if (meta.externalLyrics && meta.externalLyrics.length > 0) {
    for (const item of meta.externalLyrics) {
      if (item.content?.trim()) {
        candidates.push({
          label: item.format.toUpperCase(),
          format: item.format,
          content: item.content,
          score: rank(item.format) + 1,
        });
      }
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
    if (applyRawLyric(c.content, c.label, c.format || undefined)) {
      return;
    }
  }
};

/** 应用原生层推送的曲目元信息 */
const applyTrackMeta = (meta: NativeTrackMeta): void => {
  loading.value = false;
  if (!meta.ok) {
    errorText.value = meta.error || "加载音频失败";
    return;
  }
  errorText.value = "";
  title.value = meta.title?.trim() || "未知曲目";
  album.value = meta.album?.trim() || "";
  artist.value = [meta.artist?.trim(), album.value].filter(Boolean).join(" · ") || "未知歌手";
  coverUrl.value = meta.coverUrl || "";
  durationMs.value = Math.max(0, Math.round((meta.duration || 0) * 1000));
  setDuration(durationMs.value);

  const parts: string[] = [];
  if (meta.codec) parts.push(meta.codec.toUpperCase());
  if (meta.sampleRate) parts.push(`${(meta.sampleRate / 1000).toFixed(meta.sampleRate % 1000 === 0 ? 0 : 1)}kHz`);
  if (meta.bitsPerSample) parts.push(`${meta.bitsPerSample}bit`);
  if (meta.outputSampleRate) parts.push(`AAudio ${meta.outputSampleRate}Hz`);
  formatBadge.value = parts.join(" · ");

  pickBestTrackLyric(meta);
};

/** 应用原生层推送的实时播放状态 */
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
  setPlaying(snap.state === "playing");

  if (Array.isArray(snap.fft)) {
    latestFft = snap.fft;
    setFftFrame(snap.fft, snap.fft);
  }
};

// 交互操作
const handleTogglePlay = (): void => {
  const bridge = getAndroidBridge();
  if (!bridge) return;
  if (isPlaying.value) bridge.pause();
  else bridge.play();
};

const handleStop = (): void => {
  getAndroidBridge()?.stop();
};

const handleSeekStart = (): void => {
  isSeekingUi.value = true;
  seekPreviewMs.value = positionMs.value;
  setSeeking(true);
};

const handleSeekInput = (e: Event): void => {
  const value = Number((e.target as HTMLInputElement).value);
  seekPreviewMs.value = value;
};

const handleSeekEnd = (): void => {
  const targetMs = seekPreviewMs.value;
  isSeekingUi.value = false;
  positionMs.value = targetMs;
  setSeeking(false);
  setCurrentTime(targetMs, { force: true });
  amllRef.value?.setCurrentTime(targetMs, true);
  getAndroidBridge()?.seek(targetMs);
};

const handleLyricSeek = (timeMs: number): void => {
  positionMs.value = timeMs;
  setCurrentTime(timeMs, { force: true });
  amllRef.value?.setCurrentTime(timeMs, true);
  getAndroidBridge()?.seek(timeMs);
};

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
  loading.value = true;
  errorText.value = "";
  activeDrawer.value = "none";
  getAndroidBridge()?.loadUrl(url);
};

const handlePasteLyric = (): void => {
  if (applyRawLyric(pasteLyricInput.value, "手动粘贴")) {
    pasteLyricInput.value = "";
    activeDrawer.value = "none";
  } else {
    errorText.value = "无法识别粘贴的歌词格式";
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

/** 轻量 Canvas 频谱动画循环 */
const drawSpectrum = (): void => {
  const canvas = spectrumCanvas.value;
  if (canvas && !document.hidden) {
    const ctx = canvas.getContext("2d");
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const width = canvas.clientWidth;
    const height = canvas.clientHeight;
    if (width > 0 && height > 0) {
      if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
        canvas.width = Math.round(width * dpr);
        canvas.height = Math.round(height * dpr);
      }
      if (ctx) {
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        ctx.clearRect(0, 0, width, height);
        const count = smoothLevels.length;
        const step = Math.max(1, Math.floor(latestFft.length / count));
        const gap = 3;
        const barW = Math.max(2, (width - gap * (count - 1)) / count);
        const grad = ctx.createLinearGradient(0, height, 0, 0);
        grad.addColorStop(0, "rgba(255, 255, 255, 0.25)");
        grad.addColorStop(1, "rgba(255, 255, 255, 0.85)");
        ctx.fillStyle = grad;

        for (let i = 0; i < count; i++) {
          let target = 0.06;
          if (isPlaying.value && latestFft.length > 0) {
            let sum = 0;
            const start = i * step;
            const end = Math.min(latestFft.length, start + step);
            for (let j = start; j < end; j++) sum += latestFft[j] || 0;
            const avg = end > start ? sum / (end - start) : 0;
            target = Math.min(1, Math.max(0.06, avg * 2.4));
          }
          smoothLevels[i] = smoothLevels[i] * 0.72 + target * 0.28;
          const barH = Math.max(2, smoothLevels[i] * height);
          const x = i * (barW + gap);
          const y = height - barH;
          ctx.beginPath();
          ctx.roundRect(x, y, barW, barH, 2);
          ctx.fill();
        }
      }
    }
  }
  spectrumRaf = requestAnimationFrame(drawSpectrum);
};

onMounted(() => {
  // 注册原生事件回调
  window.__SPLAYER_SAFE_AREA__ = (topPx: number, bottomPx: number) => {
    safeTop.value = Math.max(0, topPx);
    safeBottom.value = Math.max(0, bottomPx);
  };
  window.__SPLAYER_TRACK__ = (payload: NativeTrackMeta) => applyTrackMeta(payload);
  window.__SPLAYER_LYRIC__ = (content: string, fileName: string) => {
    if (!applyRawLyric(content, fileName || "外置歌词")) {
      errorText.value = `无法解析歌词文件: ${fileName}`;
    }
  };
  window.__SPLAYER_ERROR__ = (msg: string) => {
    loading.value = false;
    errorText.value = msg;
  };
  window.__SPLAYER_STATE__ = (payload: NativePlaybackState) => applyPlaybackState(payload);

  // 拉取初始快照
  const rawInit = getAndroidBridge()?.getInitialState();
  if (rawInit) {
    try {
      const parsed = JSON.parse(rawInit) as {
        safeTop?: number;
        safeBottom?: number;
        track?: NativeTrackMeta | null;
        state?: NativePlaybackState | null;
      };
      if (typeof parsed.safeTop === "number") safeTop.value = parsed.safeTop;
      if (typeof parsed.safeBottom === "number") safeBottom.value = parsed.safeBottom;
      if (parsed.track) applyTrackMeta(parsed.track);
      if (parsed.state) applyPlaybackState(parsed.state);
    } catch (err) {
      console.warn("[mobile] 解析初始状态失败:", err);
    }
  }

  spectrumRaf = requestAnimationFrame(drawSpectrum);
});

onUnmounted(() => {
  cancelAnimationFrame(spectrumRaf);
  delete window.__SPLAYER_SAFE_AREA__;
  delete window.__SPLAYER_TRACK__;
  delete window.__SPLAYER_LYRIC__;
  delete window.__SPLAYER_ERROR__;
  delete window.__SPLAYER_STATE__;
});
</script>

<template>
  <div class="mobile-root">
    <!-- 复用原版 AMLL 流体渐变背景 -->
    <div class="bg-layer">
      <BackgroundRender
        :album="coverUrl || undefined"
        :playing="isPlaying"
        :has-lyric="lyricLines.length > 0"
        :render-engine="bgEngine"
        :fps="30"
        :render-scale="0.45"
        :enable-beat="false"
      />
      <div class="bg-scrim" />
    </div>

    <!-- 主界面 -->
    <div
      class="content-layer"
      :style="{
        paddingTop: `${Math.max(12, safeTop)}px`,
        paddingBottom: `${Math.max(14, safeBottom)}px`,
      }"
    >
      <!-- 顶部曲目头（Apple Music 风格紧凑布局） -->
      <header class="track-header">
        <div class="cover-box" @click="activeDrawer = 'source'">
          <img v-if="coverUrl" :src="coverUrl" alt="cover" class="cover-img" />
          <div v-else class="cover-placeholder">♪</div>
        </div>
        <div class="track-meta">
          <div class="track-title">{{ loading ? "正在加载…" : title }}</div>
          <div class="track-artist">{{ artist }}</div>
          <div v-if="formatBadge || lyricSourceLabel" class="track-badges">
            <span v-if="formatBadge" class="badge">{{ formatBadge }}</span>
            <span v-if="lyricSourceLabel" class="badge accent">{{ lyricSourceLabel }}</span>
          </div>
        </div>
        <div class="header-actions">
          <button class="icon-btn" title="歌词" @click="activeDrawer = 'lyric'">词</button>
          <button class="icon-btn" title="音效与设置" @click="activeDrawer = 'dsp'">EQ</button>
        </div>
      </header>

      <!-- 错误提示条 -->
      <div v-if="errorText" class="error-banner" @click="errorText = ''">
        <span>{{ errorText }}</span>
        <span class="error-close">×</span>
      </div>

      <!-- 中央原版 AMLL 逐字歌词舞台 -->
      <main class="lyric-stage">
        <AMLLLyrics
          v-if="lyricLines.length > 0"
          ref="amllRef"
          :lyric-lines="lyricLines"
          :playing="isPlaying"
          :align-position="0.34"
          :enable-blur="enableLyricBlur"
          :show-translation="showTranslation"
          :show-romanization="showRomanization"
          :show-word-romanization="showRomanization"
          :initial-time="positionMs"
          @seek="handleLyricSeek"
        />
        <div v-else class="empty-lyric">
          <div class="empty-icon">♫</div>
          <div class="empty-title">暂无歌词</div>
          <div class="empty-desc">支持内嵌/同目录 LRC、YRC、QRC、KRC、TTML 逐字歌词</div>
          <div class="empty-actions">
            <button class="pill-btn primary" @click="handlePickAudio">选择本地音频</button>
            <button class="pill-btn" @click="handlePickLyric">导入歌词文件</button>
            <button class="pill-btn" @click="activeDrawer = 'source'">输入直链</button>
          </div>
        </div>
      </main>

      <!-- 底部频谱 + 进度 + 控制栏 -->
      <footer class="controls-dock">
        <canvas ref="spectrumCanvas" class="spectrum-canvas" />

        <div class="seek-row">
          <span class="time-text">{{ formatTime(displayPositionMs) }}</span>
          <input
            type="range"
            class="seek-slider"
            min="0"
            :max="Math.max(1, durationMs)"
            :value="displayPositionMs"
            @pointerdown="handleSeekStart"
            @input="handleSeekInput"
            @change="handleSeekEnd"
          />
          <span class="time-text">{{ formatTime(durationMs) }}</span>
        </div>

        <div class="transport-row">
          <button class="sub-ctrl-btn" @click="activeDrawer = 'source'">音源</button>
          <button class="main-play-btn" @click="handleTogglePlay">
            {{ isPlaying ? "❚❚" : "▶" }}
          </button>
          <button class="sub-ctrl-btn" @click="handleStop">停止</button>
        </div>
      </footer>
    </div>

    <!-- 遮罩 -->
    <div v-if="activeDrawer !== 'none'" class="drawer-backdrop" @click="activeDrawer = 'none'" />

    <!-- 音源弹层 -->
    <section
      v-if="activeDrawer === 'source'"
      class="drawer-sheet"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="drawer-handle" />
      <h3 class="drawer-title">加载音源与歌词</h3>
      <div class="drawer-grid">
        <button class="pill-btn primary" @click="handlePickAudio">选择本地音频</button>
        <button class="pill-btn" @click="handlePickLyric">导入歌词文件</button>
      </div>
      <div class="input-group">
        <input
          v-model="urlInput"
          type="url"
          class="text-input"
          placeholder="输入音频直链 (FLAC / MP3 / OGG / WAV)"
          @keyup.enter="handleLoadUrl"
        />
        <button class="pill-btn primary" @click="handleLoadUrl">加载播放</button>
      </div>
    </section>

    <!-- 歌词导入/粘贴弹层 -->
    <section
      v-if="activeDrawer === 'lyric'"
      class="drawer-sheet"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="drawer-handle" />
      <h3 class="drawer-title">歌词管理</h3>
      <div class="drawer-grid">
        <button class="pill-btn primary" @click="handlePickLyric">选择本地歌词文件</button>
        <button class="pill-btn" @click="showTranslation = !showTranslation">
          翻译：{{ showTranslation ? "开" : "关" }}
        </button>
      </div>
      <div class="drawer-grid">
        <button class="pill-btn" @click="showRomanization = !showRomanization">
          音译：{{ showRomanization ? "开" : "关" }}
        </button>
        <button class="pill-btn" @click="enableLyricBlur = !enableLyricBlur">
          模糊：{{ enableLyricBlur ? "开" : "关" }}
        </button>
      </div>
      <textarea
        v-model="pasteLyricInput"
        class="lyric-textarea"
        placeholder="直接粘贴 LRC / YRC / QRC / TTML 歌词文本…"
      />
      <button class="pill-btn primary full-btn" @click="handlePasteLyric">应用粘贴的歌词</button>
    </section>

    <!-- Rust DSP + AMLL 设置弹层 -->
    <section
      v-if="activeDrawer === 'dsp'"
      class="drawer-sheet drawer-scroll"
      :style="{ paddingBottom: `${Math.max(20, safeBottom + 12)}px` }"
    >
      <div class="drawer-handle" />
      <h3 class="drawer-title">Rust DSP 与视觉效果</h3>

      <div class="switch-row" @click="toggleNormalization">
        <span>响度均衡（Normalization）</span>
        <span class="chip" :class="{ on: normalizationEnabled }">
          {{ normalizationEnabled ? "已开启" : "已关闭" }}
        </span>
      </div>
      <div class="switch-row" @click="toggleEq">
        <span>10 段均衡器（EQ）</span>
        <span class="chip" :class="{ on: eqEnabled }">{{ eqEnabled ? "已开启" : "已关闭" }}</span>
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
        <div class="param-label">倍速（Signalsmith Stretch）：{{ speed.toFixed(2) }}x</div>
        <input
          type="range"
          class="seek-slider"
          min="0.5"
          max="2"
          step="0.05"
          :value="speed"
          @input="updateSpeed"
        />
      </div>

      <div class="param-block">
        <div class="param-label">变调：{{ pitch > 0 ? `+${pitch}` : pitch }} 半音</div>
        <input
          type="range"
          class="seek-slider"
          min="-12"
          max="12"
          step="1"
          :value="pitch"
          @input="updatePitch"
        />
      </div>

      <div class="param-block">
        <div class="param-label">流光背景引擎</div>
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

      <div class="switch-row" @click="settings.lyric.useAMSpring = !settings.lyric.useAMSpring">
        <span>AMLL 物理弹簧动效</span>
        <span class="chip" :class="{ on: settings.lyric.useAMSpring }">
          {{ settings.lyric.useAMSpring ? "已开启" : "已关闭" }}
        </span>
      </div>
    </section>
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
  color: #fff;
}
</style>

<style scoped>
.mobile-root {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  --lp-color: #ffffff;
  --lp-sub-font-size: 0.56em;
  --lyric-line-padding-x: 18px;
}

.bg-layer {
  position: absolute;
  inset: 0;
  z-index: 0;
  background: radial-gradient(circle at 20% 20%, #26294a 0%, #10121c 55%, #08090f 100%);
}

.bg-scrim {
  position: absolute;
  inset: 0;
  background: linear-gradient(180deg, rgba(0, 0, 0, 0.25) 0%, rgba(0, 0, 0, 0.14) 45%, rgba(0, 0, 0, 0.55) 100%);
  pointer-events: none;
}

.content-layer {
  position: relative;
  z-index: 1;
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
}

.track-header {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 16px 10px;
}

.cover-box {
  width: 52px;
  height: 52px;
  flex-shrink: 0;
  border-radius: 12px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.12);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.35);
}

.cover-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.cover-placeholder {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 22px;
  color: rgba(255, 255, 255, 0.72);
}

.track-meta {
  flex: 1;
  min-width: 0;
}

.track-title {
  font-size: 16px;
  font-weight: 700;
  line-height: 1.25;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.track-artist {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.72);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  margin-top: 2px;
}

.track-badges {
  display: flex;
  gap: 6px;
  margin-top: 4px;
  flex-wrap: nowrap;
  overflow: hidden;
}

.badge {
  font-size: 10px;
  padding: 1px 6px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.14);
  color: rgba(255, 255, 255, 0.88);
  white-space: nowrap;
}

.badge.accent {
  background: rgba(79, 209, 197, 0.24);
  color: #9ff7ee;
}

.header-actions {
  display: flex;
  gap: 8px;
}

.icon-btn {
  width: 36px;
  height: 36px;
  border: none;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.14);
  color: #fff;
  font-size: 12px;
  font-weight: 700;
  backdrop-filter: blur(12px);
}

.error-banner {
  margin: 0 16px 6px;
  padding: 8px 12px;
  border-radius: 10px;
  background: rgba(239, 68, 68, 0.28);
  border: 1px solid rgba(252, 165, 165, 0.35);
  color: #fee2e2;
  font-size: 12px;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  user-select: text;
}

.error-close {
  font-size: 16px;
  line-height: 1;
  opacity: 0.8;
}

.lyric-stage {
  flex: 1;
  min-height: 0;
  position: relative;
  font-size: 26px;
  font-weight: 700;
  mask-image: linear-gradient(180deg, transparent 0%, #000 7%, #000 90%, transparent 100%);
  -webkit-mask-image: linear-gradient(180deg, transparent 0%, #000 7%, #000 90%, transparent 100%);
}

.empty-lyric {
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 0 28px;
  text-align: center;
  font-weight: 500;
}

.empty-icon {
  font-size: 46px;
  opacity: 0.45;
  margin-bottom: 10px;
}

.empty-title {
  font-size: 18px;
  font-weight: 700;
  margin-bottom: 6px;
}

.empty-desc {
  font-size: 13px;
  color: rgba(255, 255, 255, 0.65);
  line-height: 1.5;
  margin-bottom: 18px;
}

.empty-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 10px;
}

.controls-dock {
  padding: 4px 18px 8px;
}

.spectrum-canvas {
  width: 100%;
  height: 30px;
  display: block;
  margin-bottom: 6px;
}

.seek-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.time-text {
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  color: rgba(255, 255, 255, 0.72);
  width: 38px;
}

.time-text:last-child {
  text-align: right;
}

.seek-slider {
  flex: 1;
  accent-color: #ffffff;
  height: 22px;
}

.transport-row {
  margin-top: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 28px;
}

.main-play-btn {
  width: 62px;
  height: 62px;
  border-radius: 999px;
  border: none;
  background: rgba(255, 255, 255, 0.94);
  color: #11131a;
  font-size: 22px;
  font-weight: 700;
  box-shadow: 0 10px 26px rgba(0, 0, 0, 0.35);
}

.sub-ctrl-btn {
  min-width: 64px;
  height: 38px;
  padding: 0 16px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: rgba(255, 255, 255, 0.1);
  color: #fff;
  font-size: 13px;
  backdrop-filter: blur(12px);
}

.drawer-backdrop {
  position: absolute;
  inset: 0;
  z-index: 20;
  background: rgba(0, 0, 0, 0.45);
}

.drawer-sheet {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 21;
  background: rgba(22, 25, 36, 0.92);
  backdrop-filter: blur(28px);
  border-top-left-radius: 22px;
  border-top-right-radius: 22px;
  border-top: 1px solid rgba(255, 255, 255, 0.14);
  padding: 10px 18px 20px;
}

.drawer-scroll {
  max-height: 76%;
  overflow-y: auto;
}

.drawer-handle {
  width: 40px;
  height: 4px;
  border-radius: 99px;
  background: rgba(255, 255, 255, 0.25);
  margin: 0 auto 12px;
}

.drawer-title {
  margin: 0 0 12px;
  font-size: 16px;
  font-weight: 700;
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
  margin-top: 8px;
}

.text-input {
  flex: 1;
  height: 40px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
  padding: 0 12px;
  font-size: 13px;
}

.lyric-textarea {
  width: 100%;
  height: 110px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
  padding: 10px 12px;
  font-size: 12px;
  margin: 8px 0 10px;
  resize: none;
}

.pill-btn {
  height: 38px;
  padding: 0 14px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.2);
  background: rgba(255, 255, 255, 0.12);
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

.switch-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 0;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  font-size: 14px;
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
  margin: 12px 0;
  flex-wrap: wrap;
}

.preset-btn {
  flex: 1;
  min-width: 52px;
  height: 32px;
  border-radius: 10px;
  border: 1px solid rgba(255, 255, 255, 0.16);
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
  color: rgba(255, 255, 255, 0.8);
  margin-bottom: 2px;
}
</style>

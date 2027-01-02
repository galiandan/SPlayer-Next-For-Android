<script setup lang="ts">
import type { PlayerBgRenderer } from "@/types/settings";
import MobileIcon from "./MobileIcon.vue";
import {
  CACHE_SIZE_LIMIT_OPTIONS,
  CACHE_STRATEGY_OPTIONS,
  formatBytes,
  LYRIC_RETURN_OPTIONS,
  LYRIC_SOURCE_OPTIONS,
  SHORT_AUDIO_OPTIONS,
  type LyricSourcePref,
  type MobilePrefs,
  type PowerMode,
  type SettingsSection,
} from "./mobileSettings";
import type { NativeAppInfo, NativeCacheStats, NativeSongCacheConfig } from "./androidBridge";

const props = defineProps<{
  prefs: MobilePrefs;
  section: SettingsSection;
  fadeEnabled: boolean;
  fadeDurationMs: number;
  normalizationEnabled: boolean;
  eqEnabled: boolean;
  speed: number;
  pitch: number;
  pauseOnDeviceSwitch: boolean;
  rememberLastTrack: boolean;
  duckOnFocusLoss: boolean;
  ncmLoggedIn: boolean;
  ncmNickname: string;
  ncmQualityLabel: string;
  ncmActualQualityText: string;
  ncmAllowFallback: boolean;
  ncmAllowTrial: boolean;
  libraryCount: number;
  songCacheConfig: NativeSongCacheConfig;
  cacheStats: NativeCacheStats;
  appInfo: NativeAppInfo | null;
}>();

const emit = defineEmits<{
  (e: "update:section", value: SettingsSection): void;
  (e: "exit"): void;
  (e: "apply-power-mode", mode: PowerMode): void;
  (e: "toggle-spectrum"): void;
  (e: "patch-pref", key: keyof MobilePrefs, value: MobilePrefs[keyof MobilePrefs]): void;
  (e: "update-fade", enabled: boolean, durationMs: number): void;
  (e: "toggle-normalization"): void;
  (e: "toggle-eq"): void;
  (e: "open-dsp"): void;
  (e: "update-speed", value: number): void;
  (e: "update-pitch", value: number): void;
  (e: "toggle-pause-device"): void;
  (e: "toggle-remember-track"): void;
  (e: "toggle-duck-focus"): void;
  (e: "open-quality"): void;
  (e: "toggle-ncm-fallback"): void;
  (e: "toggle-ncm-trial"): void;
  (e: "open-login"): void;
  (e: "open-cookie"): void;
  (e: "open-lyric-sheet"): void;
  (e: "scan-local"): void;
  (e: "pick-audio"): void;
  (e: "open-url"): void;
  (e: "refresh-cache"): void;
  (e: "refresh-app-info"): void;
  (
    e: "update-song-cache",
    enabled: boolean,
    sizeLimitMb: number,
    strategy: "lru" | "playCount" | "fifo",
  ): void;
  (e: "clear-cache", target: "covers" | "tracks" | "songs" | "lyrics" | "webview" | "all"): void;
  (e: "clear-library-index"): void;
  (e: "export-prefs"): void;
  (e: "import-prefs", rawJson: string): void;
  (e: "reset-prefs"): void;
}>();

const showBackupBox = ref(false);
const backupJsonInput = ref("");

const powerModeLabel = computed(() =>
  props.prefs.powerMode === "eco" ? "省电" : props.prefs.powerMode === "balanced" ? "均衡" : "流畅",
);

const lyricPrefLabel = computed(
  () =>
    LYRIC_SOURCE_OPTIONS.find((item) => item.value === props.prefs.lyricSourcePreference)?.label ??
    "自动",
);

const shortAudioLabel = computed(
  () =>
    SHORT_AUDIO_OPTIONS.find((item) => item.value === props.prefs.minDurationMs)?.label ?? "关闭",
);

const totalCacheText = computed(() => formatBytes(props.cacheStats.totalBytes));

const currentCacheStrategyDesc = computed(
  () =>
    CACHE_STRATEGY_OPTIONS.find((item) => item.value === props.songCacheConfig.strategy)?.desc ??
    "",
);

const currentCacheLimitLabel = computed(
  () =>
    CACHE_SIZE_LIMIT_OPTIONS.find((item) => item.value === props.songCacheConfig.sizeLimitMb)
      ?.label ?? `${props.songCacheConfig.sizeLimitMb} MB`,
);

const navTransition = ref<"am-push" | "am-pop">("am-push");

watch(
  () => props.section,
  (next, prev) => {
    if (next === "home" && prev !== "home") navTransition.value = "am-pop";
    else if (prev === "home" && next !== "home") navTransition.value = "am-push";
  },
);

const onBeforeNavLeave = (el: Element): void => {
  const vp = document.querySelector(".am-viewport") as HTMLElement | null;
  if (vp && vp.scrollTop > 0) {
    (el as HTMLElement).style.top = `${-vp.scrollTop}px`;
    vp.scrollTop = 0;
  }
};

const onAfterNavLeave = (el: Element): void => {
  (el as HTMLElement).style.top = "";
};

const goSection = (next: SettingsSection): void => {
  navTransition.value = "am-push";
  emit("update:section", next);
  if (next === "storage") {
    emit("refresh-cache");
  } else if (next === "about") {
    emit("refresh-app-info");
  }
};

const handleBack = (): void => {
  if (props.section !== "home") {
    navTransition.value = "am-pop";
    emit("update:section", "home");
    return;
  }
  emit("exit");
};

const submitImport = (): void => {
  const raw = backupJsonInput.value.trim();
  if (!raw) return;
  emit("import-prefs", raw);
  backupJsonInput.value = "";
  showBackupBox.value = false;
};
</script>

<template>
  <div class="ms-root">
    <div class="m3-sticky-bar am-nav-bar">
      <div class="nm-settings-nav-left">
        <button class="am-nav-back" title="返回" @click="handleBack">
          <MobileIcon name="back" :size="21" />
        </button>
        <span class="nm-settings-nav-title">{{ section === "home" ? "设置" : "返回设置" }}</span>
      </div>
    </div>

    <div class="am-push-stack">
      <Transition
        :name="navTransition"
        @before-leave="onBeforeNavLeave"
        @after-leave="onAfterNavLeave"
      >
      <!-- ==================== 设置首页（对齐 Namida settings.png） ==================== -->
      <div v-if="section === 'home'" key="home" class="ms-pane">
        <!-- 顶部 Bento 快捷操作网格 -->
        <div class="nm-bento-grid">
          <button class="nm-bento-wide" @click="emit('scan-local')">
            <MobileIcon name="folder-plus" :size="21" class="nm-bento-ico" />
            <span class="nm-bento-text">
              <span class="nm-bento-title">扫描本地音乐</span>
              <span class="nm-bento-sub">已收录 {{ libraryCount }} 首 · FLAC / MP3 / M4A</span>
            </span>
          </button>
          <button class="nm-bento-sq" title="刷新缓存统计" @click="emit('refresh-cache')">
            <MobileIcon name="refresh" :size="20" />
          </button>
          <button class="nm-bento-sq" title="导入音频" @click="emit('pick-audio')">
            <MobileIcon name="plus" :size="21" />
          </button>

          <button class="nm-bento-wide" @click="emit('open-quality')">
            <MobileIcon name="cloud" :size="21" class="nm-bento-ico" />
            <span class="nm-bento-text">
              <span class="nm-bento-title">{{ ncmLoggedIn ? ncmNickname || "NCM 已登录" : "登录 NCM 账号" }}</span>
              <span class="nm-bento-sub">当前音质：{{ ncmQualityLabel }}</span>
            </span>
          </button>
          <button class="nm-bento-sq" title="均衡器与音效" @click="emit('open-dsp')">
            <MobileIcon name="eq" :size="20" />
          </button>
          <button class="nm-bento-sq" title="歌词匹配" @click="emit('open-lyric-sheet')">
            <MobileIcon name="lyrics" :size="20" />
          </button>
        </div>

        <!-- 无框通透设置项列表 -->
        <div class="nm-settings-list">
          <button class="nm-settings-row" @click="goSection('appearance')">
            <MobileIcon name="palette" :size="23" class="nm-row-ico" />
            <span class="nm-row-body">
              <span class="nm-row-title">外观与主题</span>
              <span class="nm-row-sub">动态封面取色 · AMOLED · {{ powerModeLabel }}模式</span>
            </span>
            <MobileIcon name="chevron-right" :size="18" class="am-chevron" />
          </button>

          <button class="nm-settings-row" @click="goSection('player')">
            <MobileIcon name="sliders" :size="23" class="nm-row-ico" />
            <span class="nm-row-body">
              <span class="nm-row-title">播放与音频</span>
              <span class="nm-row-sub">
                {{ fadeEnabled ? `${fadeDurationMs}ms 淡入淡出` : "直切" }} · Rust AAudio 内核
              </span>
            </span>
            <MobileIcon name="chevron-right" :size="18" class="am-chevron" />
          </button>

          <button class="nm-settings-row" @click="goSection('lyric')">
            <MobileIcon name="lyrics" :size="23" class="nm-row-ico" />
            <span class="nm-row-body">
              <span class="nm-row-title">歌词显示与匹配</span>
              <span class="nm-row-sub">景深模糊 · 繁简转换 · 默认源：{{ lyricPrefLabel }}</span>
            </span>
            <MobileIcon name="chevron-right" :size="18" class="am-chevron" />
          </button>

          <button class="nm-settings-row" @click="goSection('platform')">
            <MobileIcon name="cloud" :size="23" class="nm-row-ico" />
            <span class="nm-row-body">
              <span class="nm-row-title">在线平台与音质</span>
              <span class="nm-row-sub">NCM 音质回显、自动降级与试听策略</span>
            </span>
            <MobileIcon name="chevron-right" :size="18" class="am-chevron" />
          </button>

          <button class="nm-settings-row" @click="goSection('storage')">
            <MobileIcon name="database" :size="23" class="nm-row-ico" />
            <span class="nm-row-body">
              <span class="nm-row-title">本地资料库与缓存</span>
              <span class="nm-row-sub">当前占用 {{ totalCacheText }} · 上限与淘汰策略</span>
            </span>
            <MobileIcon name="chevron-right" :size="18" class="am-chevron" />
          </button>

          <button class="nm-settings-row" @click="goSection('about')">
            <MobileIcon name="info" :size="23" class="nm-row-ico" />
            <span class="nm-row-body">
              <span class="nm-row-title">关于 SPlayer Next</span>
              <span class="nm-row-sub">v{{ appInfo?.versionName || "0.3.0-alpha" }} · 引擎与设备信息</span>
            </span>
            <MobileIcon name="chevron-right" :size="18" class="am-chevron" />
          </button>
        </div>
      </div>

      <!-- ==================== 外观与渲染 ==================== -->
      <div v-else-if="section === 'appearance'" key="appearance" class="ms-pane">
        <h1 class="am-large-title sub">外观与主题</h1>
        <div class="am-group-label">渲染与功耗</div>
        <div class="am-inset-group">
          <div class="am-group-pad">
            <div class="am-segmented inside">
              <button
                class="am-seg-item"
                :class="{ active: prefs.powerMode === 'eco' }"
                @click="emit('apply-power-mode', 'eco')"
              >
                省电
              </button>
              <button
                class="am-seg-item"
                :class="{ active: prefs.powerMode === 'balanced' }"
                @click="emit('apply-power-mode', 'balanced')"
              >
                均衡
              </button>
              <button
                class="am-seg-item"
                :class="{ active: prefs.powerMode === 'vivid' }"
                @click="emit('apply-power-mode', 'vivid')"
              >
                流畅
              </button>
            </div>
          </div>
          <div class="am-group-pad border-top">
            <div class="ms-sub-caption">动态背景引擎</div>
            <div class="am-segmented inside">
              <button
                v-for="eng in [
                  { key: 'mesh', label: '流体' },
                  { key: 'isolation', label: '极光' },
                  { key: 'titanium', label: '钛金' },
                ] as Array<{ key: PlayerBgRenderer; label: string }>"
                :key="eng.key"
                class="am-seg-item"
                :class="{ active: prefs.bgEngine === eng.key }"
                @click="emit('patch-pref', 'bgEngine', eng.key)"
              >
                {{ eng.label }}
              </button>
            </div>
          </div>
          <div class="am-table-row" @click="emit('toggle-spectrum')">
            <span class="am-table-label">底部频谱可视化</span>
            <span class="ios-switch" role="switch" :aria-checked="prefs.showSpectrum" :class="{ on: prefs.showSpectrum }" />
          </div>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'reduceMotion', !prefs.reduceMotion)"
          >
            <span class="am-table-label">减少动态效果</span>
            <span class="ios-switch" role="switch" :aria-checked="prefs.reduceMotion" :class="{ on: prefs.reduceMotion }" />
          </div>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'dynamicTheme', !prefs.dynamicTheme)"
          >
            <span class="am-table-label">动态封面主题取色</span>
            <span class="ios-switch" role="switch" :aria-checked="prefs.dynamicTheme" :class="{ on: prefs.dynamicTheme }" />
          </div>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'amoledBlack', !prefs.amoledBlack)"
          >
            <span class="am-table-label">AMOLED 纯黑底色</span>
            <span class="ios-switch" role="switch" :aria-checked="prefs.amoledBlack" :class="{ on: prefs.amoledBlack }" />
          </div>
          <div
            class="am-table-row last"
            @click="emit('patch-pref', 'hapticEnabled', !prefs.hapticEnabled)"
          >
            <span class="am-table-label">触感震动反馈</span>
            <span class="ios-switch" role="switch" :aria-checked="prefs.hapticEnabled" :class="{ on: prefs.hapticEnabled }" />
          </div>
        </div>
        <p class="am-group-footer">
          动态取色跟随当前封面主色低饱和染色，省电模式停用动态背景与 FFT 频谱分析
        </p>

        <div class="am-group-label">布局与显示</div>
        <div class="am-inset-group">
          <div class="am-group-pad">
            <div class="ms-sub-caption">歌曲列表密度</div>
            <div class="am-segmented inside">
              <button
                class="am-seg-item"
                :class="{ active: prefs.songListStyle === 'comfortable' }"
                @click="emit('patch-pref', 'songListStyle', 'comfortable')"
              >
                舒适
              </button>
              <button
                class="am-seg-item"
                :class="{ active: prefs.songListStyle === 'compact' }"
                @click="emit('patch-pref', 'songListStyle', 'compact')"
              >
                紧凑
              </button>
            </div>
          </div>
          <div class="am-group-pad border-top">
            <div class="ms-sub-caption">播放页右侧时间</div>
            <div class="am-segmented inside">
              <button
                class="am-seg-item"
                :class="{ active: prefs.timeFormat === 'remaining' }"
                @click="emit('patch-pref', 'timeFormat', 'remaining')"
              >
                剩余时间
              </button>
              <button
                class="am-seg-item"
                :class="{ active: prefs.timeFormat === 'duration' }"
                @click="emit('patch-pref', 'timeFormat', 'duration')"
              >
                总时长
              </button>
            </div>
          </div>
        </div>
      </div>

      <!-- ==================== 播放与音频 ==================== -->
      <div v-else-if="section === 'player'" key="player" class="ms-pane">
        <h1 class="am-large-title sub">播放与音频</h1>
        <div class="am-group-label">Rust 音频引擎</div>
        <div class="am-inset-group">
          <div
            class="am-table-row"
            :class="{ last: !fadeEnabled }"
            @click="emit('update-fade', !fadeEnabled, fadeDurationMs)"
          >
            <span class="am-table-label">播放 / 暂停淡入淡出</span>
            <span class="ios-switch" :class="{ on: fadeEnabled }" />
          </div>
          <div v-if="fadeEnabled" class="am-slider-row">
            <div class="am-slider-head">
              <span>渐变时长</span>
              <span class="am-slider-val">{{ fadeDurationMs }} ms</span>
            </div>
            <input
              type="range"
              class="ios-range"
              min="20"
              max="600"
              step="20"
              :value="fadeDurationMs"
              @input="emit('update-fade', true, Number(($event.target as HTMLInputElement).value))"
            />
          </div>
          <div class="am-table-row" @click="emit('toggle-normalization')">
            <span class="am-table-label">响度均衡</span>
            <span class="ios-switch" :class="{ on: normalizationEnabled }" />
          </div>
          <div class="am-table-row" @click="emit('toggle-eq')">
            <span class="am-table-label">10 段均衡器</span>
            <span class="ios-switch" :class="{ on: eqEnabled }" />
          </div>
          <button class="am-table-row btn" @click="emit('open-dsp')">
            <span class="am-table-label">精细调节 EQ 频段与预设</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
          <div class="am-slider-row">
            <div class="am-slider-head">
              <span>播放倍速</span>
              <span class="am-slider-val">{{ speed.toFixed(2) }}×</span>
            </div>
            <input
              type="range"
              class="ios-range"
              min="0.5"
              max="2"
              step="0.05"
              :value="speed"
              @input="emit('update-speed', Number(($event.target as HTMLInputElement).value))"
            />
          </div>
          <div class="am-slider-row last">
            <div class="am-slider-head">
              <span>音高变调</span>
              <span class="am-slider-val">{{ pitch > 0 ? `+${pitch}` : pitch }} 半音</span>
            </div>
            <input
              type="range"
              class="ios-range"
              min="-12"
              max="12"
              step="1"
              :value="pitch"
              @input="emit('update-pitch', Number(($event.target as HTMLInputElement).value))"
            />
          </div>
        </div>
        <p class="am-group-footer">关闭淡入淡出或设为 40–80ms 可获得最干脆的暂停与恢复响应</p>

        <div class="am-group-label">播放控制与设备</div>
        <div class="am-inset-group">
          <div class="am-table-row" @click="emit('toggle-remember-track')">
            <span class="am-table-label">记住上次曲目与进度</span>
            <span class="ios-switch" :class="{ on: rememberLastTrack }" />
          </div>
          <div class="am-table-row" @click="emit('toggle-pause-device')">
            <span class="am-table-label">耳机 / 蓝牙断开自动暂停</span>
            <span class="ios-switch" :class="{ on: pauseOnDeviceSwitch }" />
          </div>
          <div class="am-table-row last" @click="emit('toggle-duck-focus')">
            <span class="am-table-label">短暂失焦时降低音量</span>
            <span class="ios-switch" :class="{ on: duckOnFocusLoss }" />
          </div>
        </div>
        <p class="am-group-footer">关闭「短暂失焦时降低音量」后，收到导航等提示音时会直接暂停</p>

        <div class="am-group-label">列表点歌行为</div>
        <div class="am-inset-group">
          <div class="am-group-pad">
            <div class="ms-sub-caption">歌单 / 资料库点击歌曲</div>
            <div class="am-segmented inside">
              <button
                class="am-seg-item"
                :class="{ active: prefs.songListPlayBehavior === 'all' }"
                @click="emit('patch-pref', 'songListPlayBehavior', 'all')"
              >
                替换整个列表
              </button>
              <button
                class="am-seg-item"
                :class="{ active: prefs.songListPlayBehavior === 'current' }"
                @click="emit('patch-pref', 'songListPlayBehavior', 'current')"
              >
                仅播当前曲目
              </button>
            </div>
          </div>
          <div class="am-group-pad border-top">
            <div class="ms-sub-caption">搜索结果点击歌曲</div>
            <div class="am-segmented inside">
              <button
                class="am-seg-item"
                :class="{ active: prefs.searchPlayBehavior === 'current' }"
                @click="emit('patch-pref', 'searchPlayBehavior', 'current')"
              >
                仅播当前曲目
              </button>
              <button
                class="am-seg-item"
                :class="{ active: prefs.searchPlayBehavior === 'all' }"
                @click="emit('patch-pref', 'searchPlayBehavior', 'all')"
              >
                播放全部结果
              </button>
            </div>
          </div>
        </div>
      </div>

      <!-- ==================== 歌词显示与匹配 ==================== -->
      <div v-else-if="section === 'lyric'" key="lyric" class="ms-pane">
        <h1 class="am-large-title sub">歌词显示与匹配</h1>
        <div class="am-group-label">歌词匹配来源</div>
        <div class="am-inset-group">
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'autoMatchLyric', !prefs.autoMatchLyric)"
          >
            <span class="am-table-label">自动在线匹配缺失歌词</span>
            <span class="ios-switch" :class="{ on: prefs.autoMatchLyric }" />
          </div>
          <div class="am-group-pad border-top">
            <div class="ms-sub-caption">首选匹配平台</div>
            <div class="ms-chip-grid">
              <button
                v-for="opt in LYRIC_SOURCE_OPTIONS"
                :key="opt.value"
                class="am-preset-pill"
                :class="{ active: prefs.lyricSourcePreference === opt.value }"
                @click="emit('patch-pref', 'lyricSourcePreference', opt.value as LyricSourcePref)"
              >
                {{ opt.label }}
              </button>
            </div>
          </div>
          <button class="am-table-row btn last" @click="emit('open-lyric-sheet')">
            <span class="am-table-label">当前曲目歌词候选与回滚</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
        </div>

        <div class="am-group-label">多语言与视觉效果</div>
        <div class="am-inset-group">
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'showTranslation', !prefs.showTranslation)"
          >
            <span class="am-table-label">显示译文</span>
            <span class="ios-switch" :class="{ on: prefs.showTranslation }" />
          </div>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'showRomanization', !prefs.showRomanization)"
          >
            <span class="am-table-label">显示音译</span>
            <span class="ios-switch" :class="{ on: prefs.showRomanization }" />
          </div>
          <div class="am-table-row" @click="emit('patch-pref', 'showRuby', !prefs.showRuby)">
            <span class="am-table-label">显示词内注音（Ruby）</span>
            <span class="ios-switch" :class="{ on: prefs.showRuby }" />
          </div>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'enableLyricBlur', !prefs.enableLyricBlur)"
          >
            <span class="am-table-label">歌词景深模糊</span>
            <span class="ios-switch" :class="{ on: prefs.enableLyricBlur }" />
          </div>
          <template v-if="prefs.enableLyricBlur">
            <div class="am-group-pad border-top">
              <div class="ms-sub-caption">模糊预设（推荐「均衡」，5.0 px 为原版）</div>
              <div class="ms-chip-grid">
                <button
                  class="am-preset-pill"
                  :class="{
                    active:
                      Math.abs(prefs.lyricBlurMaxPx - 1.6) < 0.05 &&
                      Math.abs(prefs.lyricBlurCurve - 1.6) < 0.05,
                  }"
                  @click="
                    emit('patch-pref', 'lyricBlurMaxPx', 1.6);
                    emit('patch-pref', 'lyricBlurCurve', 1.6);
                  "
                >
                  轻柔
                </button>
                <button
                  class="am-preset-pill"
                  :class="{
                    active:
                      Math.abs(prefs.lyricBlurMaxPx - 2.0) < 0.05 &&
                      Math.abs(prefs.lyricBlurCurve - 1.2) < 0.05,
                  }"
                  @click="
                    emit('patch-pref', 'lyricBlurMaxPx', 2.0);
                    emit('patch-pref', 'lyricBlurCurve', 1.2);
                  "
                >
                  均衡
                </button>
                <button
                  class="am-preset-pill"
                  :class="{
                    active:
                      Math.abs(prefs.lyricBlurMaxPx - 5.0) < 0.05 &&
                      Math.abs(prefs.lyricBlurCurve - 1.0) < 0.05,
                  }"
                  @click="
                    emit('patch-pref', 'lyricBlurMaxPx', 5.0);
                    emit('patch-pref', 'lyricBlurCurve', 1.0);
                  "
                >
                  原版
                </button>
              </div>
            </div>
            <div class="am-slider-row">
              <div class="am-slider-head">
                <span>最大模糊强度</span>
                <span class="am-slider-val">{{ prefs.lyricBlurMaxPx.toFixed(1) }} px</span>
              </div>
              <input
                type="range"
                class="ios-range"
                min="0"
                max="5"
                step="0.2"
                :value="prefs.lyricBlurMaxPx"
                @input="
                  emit(
                    'patch-pref',
                    'lyricBlurMaxPx',
                    Number(($event.target as HTMLInputElement).value),
                  )
                "
              />
            </div>
            <div class="am-slider-row">
              <div class="am-slider-head">
                <span>距离过渡曲线</span>
                <span class="am-slider-val">{{ prefs.lyricBlurCurve.toFixed(1) }}</span>
              </div>
              <input
                type="range"
                class="ios-range"
                min="0.5"
                max="2.5"
                step="0.1"
                :value="prefs.lyricBlurCurve"
                @input="
                  emit(
                    'patch-pref',
                    'lyricBlurCurve',
                    Number(($event.target as HTMLInputElement).value),
                  )
                "
              />
            </div>
          </template>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'hidePassedLines', !prefs.hidePassedLines)"
          >
            <span class="am-table-label">隐藏已播放行</span>
            <span class="ios-switch" :class="{ on: prefs.hidePassedLines }" />
          </div>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'bgAlwaysBelow', !prefs.bgAlwaysBelow)"
          >
            <span class="am-table-label">背景人声始终置于下方</span>
            <span class="ios-switch" :class="{ on: prefs.bgAlwaysBelow }" />
          </div>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'useAMSpring', !prefs.useAMSpring)"
          >
            <span class="am-table-label">AMLL 弹簧滚动动画</span>
            <span class="ios-switch" :class="{ on: prefs.useAMSpring }" />
          </div>
          <div class="am-group-pad border-top">
            <div class="ms-sub-caption">歌词繁简转换</div>
            <div class="am-segmented inside">
              <button
                v-for="opt in [
                  { value: 'none', label: '原样' },
                  { value: 's2t', label: '简转繁' },
                  { value: 't2s', label: '繁转简' },
                ] as const"
                :key="opt.value"
                class="am-seg-item"
                :class="{ active: prefs.cjkTransform === opt.value }"
                @click="emit('patch-pref', 'cjkTransform', opt.value)"
              >
                {{ opt.label }}
              </button>
            </div>
          </div>
        </div>

        <div class="am-group-label">布局与回弹</div>
        <div class="am-inset-group">
          <div class="am-slider-row">
            <div class="am-slider-head">
              <span>高亮行垂直位置</span>
              <span class="am-slider-val">{{ Math.round(prefs.alignPosition * 100) }}%</span>
            </div>
            <input
              type="range"
              class="ios-range"
              min="0.15"
              max="0.65"
              step="0.02"
              :value="prefs.alignPosition"
              @input="
                emit(
                  'patch-pref',
                  'alignPosition',
                  Number(($event.target as HTMLInputElement).value),
                )
              "
            />
          </div>
          <div class="am-slider-row">
            <div class="am-slider-head">
              <span>逐字渐变宽度</span>
              <span class="am-slider-val">{{ prefs.wordFadeWidth.toFixed(1) }}</span>
            </div>
            <input
              type="range"
              class="ios-range"
              min="0.1"
              max="1"
              step="0.1"
              :value="prefs.wordFadeWidth"
              @input="
                emit(
                  'patch-pref',
                  'wordFadeWidth',
                  Number(($event.target as HTMLInputElement).value),
                )
              "
            />
          </div>
          <div class="am-group-pad border-top">
            <div class="ms-sub-caption">手动滑动后自动回弹</div>
            <div class="ms-chip-grid">
              <button
                v-for="opt in LYRIC_RETURN_OPTIONS"
                :key="opt.value"
                class="am-preset-pill"
                :class="{ active: prefs.lyricReturnDelayMs === opt.value }"
                @click="emit('patch-pref', 'lyricReturnDelayMs', opt.value)"
              >
                {{ opt.label }}
              </button>
            </div>
          </div>
        </div>

        <div class="am-group-label">AMLL 歌词预处理优化</div>
        <div class="am-inset-group">
          <div
            class="am-table-row"
            @click="
              emit(
                'patch-pref',
                'amllCleanUnintentionalOverlaps',
                !prefs.amllCleanUnintentionalOverlaps,
              )
            "
          >
            <span class="am-table-label">清理无意的时间重叠</span>
            <span class="ios-switch" :class="{ on: prefs.amllCleanUnintentionalOverlaps }" />
          </div>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'amllTryAdvanceStartTime', !prefs.amllTryAdvanceStartTime)"
          >
            <span class="am-table-label">尝试提前行开始时间</span>
            <span class="ios-switch" :class="{ on: prefs.amllTryAdvanceStartTime }" />
          </div>
          <div
            class="am-table-row"
            @click="
              emit(
                'patch-pref',
                'amllSyncMainAndBackgroundLines',
                !prefs.amllSyncMainAndBackgroundLines,
              )
            "
          >
            <span class="am-table-label">同步主行与背景行</span>
            <span class="ios-switch" :class="{ on: prefs.amllSyncMainAndBackgroundLines }" />
          </div>
          <div
            class="am-table-row"
            @click="emit('patch-pref', 'amllNormalizeSpaces', !prefs.amllNormalizeSpaces)"
          >
            <span class="am-table-label">规范化多余空格</span>
            <span class="ios-switch" :class="{ on: prefs.amllNormalizeSpaces }" />
          </div>
          <div
            class="am-table-row last"
            @click="emit('patch-pref', 'amllResetLineTimestamps', !prefs.amllResetLineTimestamps)"
          >
            <span class="am-table-label">重置异常行时间戳</span>
            <span class="ios-switch" :class="{ on: prefs.amllResetLineTimestamps }" />
          </div>
        </div>
        <p class="am-group-footer">AMLL 预处理优化在重新加载歌词或切歌后生效</p>
      </div>

      <!-- ==================== 在线平台与音质 ==================== -->
      <div v-else-if="section === 'platform'" key="platform" class="ms-pane">
        <h1 class="am-large-title sub">在线平台与音质</h1>
        <div class="am-group-label">NCM 账号</div>
        <div class="am-inset-group">
          <button
            class="am-table-row btn"
            @click="ncmLoggedIn ? emit('open-cookie') : emit('open-login')"
          >
            <span class="am-table-label">{{ ncmLoggedIn ? "已登录账号" : "登录 NCM 账号" }}</span>
            <span class="am-row-right-val">
              <span>{{ ncmLoggedIn ? ncmNickname || "已连接" : "去登录" }}</span>
              <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
            </span>
          </button>
          <button class="am-table-row btn last" @click="emit('open-cookie')">
            <span class="am-table-label">粘贴 Cookie 登录 / 更新</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
        </div>

        <div class="am-group-label">NCM 音质策略</div>
        <div class="am-inset-group">
          <button class="am-table-row btn" @click="emit('open-quality')">
            <span class="am-table-label">NCM 目标音质</span>
            <span class="am-row-right-val">
              <span>{{ ncmQualityLabel }}</span>
              <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
            </span>
          </button>
          <div v-if="ncmActualQualityText" class="am-table-row">
            <span class="am-table-label muted">当前曲目实际档位</span>
            <span class="ms-right-muted">{{ ncmActualQualityText }}</span>
          </div>
          <div class="am-table-row" @click="emit('toggle-ncm-fallback')">
            <span class="am-table-label">无权限时自动降级</span>
            <span class="ios-switch" :class="{ on: ncmAllowFallback }" />
          </div>
          <div class="am-table-row last" @click="emit('toggle-ncm-trial')">
            <span class="am-table-label">允许播放试听片段</span>
            <span class="ios-switch" :class="{ on: ncmAllowTrial }" />
          </div>
        </div>
        <p class="am-group-footer">
          关闭自动降级或试听片段后，遇到超出账号权益的档位将直接提示原因，不会静默回退
        </p>
      </div>

      <!-- ==================== 本地资料库与缓存 ==================== -->
      <div v-else-if="section === 'storage'" key="storage" class="ms-pane">
        <h1 class="am-large-title sub">本地资料库与缓存</h1>
        <div class="am-group-label">在线歌曲缓存</div>
        <div class="am-inset-group">
          <div class="am-group-pad">
            <div class="am-segmented inside">
              <button
                class="am-seg-item"
                :class="{ active: !songCacheConfig.enabled }"
                @click="
                  emit(
                    'update-song-cache',
                    false,
                    songCacheConfig.sizeLimitMb,
                    songCacheConfig.strategy,
                  )
                "
              >
                不缓存
              </button>
              <button
                class="am-seg-item"
                :class="{ active: songCacheConfig.enabled }"
                @click="
                  emit(
                    'update-song-cache',
                    true,
                    songCacheConfig.sizeLimitMb,
                    songCacheConfig.strategy,
                  )
                "
              >
                缓存
              </button>
            </div>
          </div>

          <template v-if="songCacheConfig.enabled">
            <div class="am-group-pad border-top">
              <div class="ms-sub-caption">最大缓存大小（当前：{{ currentCacheLimitLabel }}）</div>
              <div class="ms-chip-grid">
                <button
                  v-for="opt in CACHE_SIZE_LIMIT_OPTIONS"
                  :key="opt.value"
                  class="am-preset-pill"
                  :class="{ active: songCacheConfig.sizeLimitMb === opt.value }"
                  @click="
                    emit('update-song-cache', true, opt.value, songCacheConfig.strategy)
                  "
                >
                  {{ opt.label }}
                </button>
              </div>
            </div>

            <div class="am-group-pad border-top">
              <div class="ms-sub-caption">缓存挑选方式</div>
              <div class="ms-chip-grid">
                <button
                  v-for="opt in CACHE_STRATEGY_OPTIONS"
                  :key="opt.value"
                  class="am-preset-pill"
                  :class="{ active: songCacheConfig.strategy === opt.value }"
                  @click="
                    emit('update-song-cache', true, songCacheConfig.sizeLimitMb, opt.value)
                  "
                >
                  {{ opt.label }}
                </button>
              </div>
            </div>
          </template>

          <div class="am-table-row last">
            <span class="am-table-label muted">播放历史统计</span>
            <span class="ms-right-muted">
              {{ songCacheConfig.totalPlays }} 次 · {{ songCacheConfig.uniquePlayedTracks }} 首
            </span>
          </div>
        </div>
        <p class="am-group-footer">
          {{
            songCacheConfig.enabled
              ? `${currentCacheStrategyDesc}（试听片段不会写入缓存，调整上限或策略后立即生效）`
              : "关闭后每次播放都会在线拉取音频，不占用手机存储空间"
          }}
        </p>

        <div class="am-group-label">本地曲库</div>
        <div class="am-inset-group">
          <div class="am-group-pad">
            <div class="ms-sub-caption">过滤短音频（当前：{{ shortAudioLabel }}）</div>
            <div class="ms-chip-grid">
              <button
                v-for="opt in SHORT_AUDIO_OPTIONS"
                :key="opt.value"
                class="am-preset-pill"
                :class="{ active: prefs.minDurationMs === opt.value }"
                @click="emit('patch-pref', 'minDurationMs', opt.value)"
              >
                {{ opt.label }}
              </button>
            </div>
          </div>
          <button class="am-table-row btn" @click="emit('scan-local')">
            <span class="am-table-label red">重新扫描本地音乐</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
          <button class="am-table-row btn" @click="emit('pick-audio')">
            <span class="am-table-label">导入单个音频文件</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
          <button class="am-table-row btn last" @click="emit('open-url')">
            <span class="am-table-label">播放网络直链</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
        </div>

        <div class="am-group-label">缓存管理</div>
        <div class="am-inset-group">
          <div class="am-table-row">
            <div class="ms-cache-text">
              <span class="am-table-label">在线歌曲缓存</span>
              <span class="ms-cache-sub">
                {{ formatBytes(cacheStats.songBytes) }} · {{ cacheStats.songFiles }} 首歌曲
              </span>
            </div>
            <button class="ms-mini-action" @click="emit('clear-cache', 'songs')">清理</button>
          </div>
          <div class="am-table-row">
            <div class="ms-cache-text">
              <span class="am-table-label">歌词离线缓存</span>
              <span class="ms-cache-sub">
                {{ formatBytes(songCacheConfig.lyricBytes || 0) }} ·
                {{ songCacheConfig.lyricCount || 0 }} 首
              </span>
            </div>
            <button class="ms-mini-action" @click="emit('clear-cache', 'lyrics')">清理</button>
          </div>
          <div class="am-table-row">
            <div class="ms-cache-text">
              <span class="am-table-label">封面缩略图缓存</span>
              <span class="ms-cache-sub">
                {{ formatBytes(cacheStats.coverBytes) }} · {{ cacheStats.coverFiles }} 个文件
              </span>
            </div>
            <button class="ms-mini-action" @click="emit('clear-cache', 'covers')">清理</button>
          </div>
          <div class="am-table-row">
            <div class="ms-cache-text">
              <span class="am-table-label">临时导入音频缓存</span>
              <span class="ms-cache-sub">
                {{ formatBytes(cacheStats.trackBytes) }} · {{ cacheStats.trackFiles }} 个文件
              </span>
            </div>
            <button class="ms-mini-action" @click="emit('clear-cache', 'tracks')">清理</button>
          </div>
          <div class="am-table-row">
            <div class="ms-cache-text">
              <span class="am-table-label">WebView 资源缓存</span>
              <span class="ms-cache-sub">
                {{ formatBytes(cacheStats.webBytes) }} · {{ cacheStats.webFiles }} 个文件
              </span>
            </div>
            <button class="ms-mini-action" @click="emit('clear-cache', 'webview')">清理</button>
          </div>
          <div class="am-table-row">
            <div class="ms-cache-text">
              <span class="am-table-label">本地曲库索引</span>
              <span class="ms-cache-sub">{{ libraryCount }} 首已记录曲目</span>
            </div>
            <button class="ms-mini-action" @click="emit('clear-library-index')">清除</button>
          </div>
          <button class="am-table-row btn last" @click="emit('clear-cache', 'all')">
            <span class="am-table-label red">清理全部缓存（{{ totalCacheText }}）</span>
          </button>
        </div>

        <div class="am-group-label">备份与重置</div>
        <div class="am-inset-group">
          <button class="am-table-row btn" @click="emit('export-prefs')">
            <span class="am-table-label">复制导出设置 JSON</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
          <button class="am-table-row btn" @click="showBackupBox = !showBackupBox">
            <span class="am-table-label">粘贴 JSON 恢复设置</span>
            <MobileIcon name="chevron-right" :size="16" class="am-chevron" />
          </button>
          <div v-if="showBackupBox" class="am-group-pad border-top">
            <textarea
              v-model="backupJsonInput"
              class="am-textarea compact"
              placeholder="在此粘贴导出的设置 JSON…"
            />
            <button class="am-primary-btn full" @click="submitImport">确认导入</button>
          </div>
          <button class="am-table-row btn last" @click="emit('reset-prefs')">
            <span class="am-table-label red">恢复默认设置</span>
          </button>
        </div>
        <p class="am-group-footer">
          在线歌曲缓存、歌词缓存与 play_history 播放次数均存储于 SQLite
        </p>
      </div>

      <!-- ==================== 关于 ==================== -->
      <div v-else key="about" class="ms-pane">
        <h1 class="am-large-title sub">关于 SPlayer Next</h1>
        <div class="ms-about-hero">
          <div class="ms-about-logo">
            <svg viewBox="0 0 1024 1024" width="48" height="48" aria-hidden="true">
              <path d="M511.764091 131.708086a446.145957 446.145957 0 1 0 446.145957 446.145957 446.145957 446.145957 0 0 0-446.145957-446.145957z m0 519.76004A71.829499 71.829499 0 1 1 583.59359 580.530919 72.275645 72.275645 0 0 1 511.764091 651.468126z" fill="#F55E55" />
              <path d="M802.205109 0.541175l-168.197026 37.030114a67.814185 67.814185 0 0 0-53.091369 66.029602V223.614153l3.569168 349.778431h114.213365V223.614153h108.859613a26.322611 26.322611 0 0 0 26.768758-26.322611V26.863786a26.768757 26.768757 0 0 0-32.122509-26.322611z" fill="#F9BBB8" />
              <path d="M511.764091 386.457428a186.935156 186.935156 0 1 0 186.935156 186.48901A186.935156 186.935156 0 0 0 511.764091 386.457428z m0 264.564552a71.383353 71.383353 0 1 1 71.383353-71.383353 71.383353 71.383353 0 0 1-71.383353 71.383353z" fill="#F9BBB8" />
            </svg>
          </div>
          <div class="ms-about-name">SPlayer Next</div>
          <div class="ms-about-ver">
            Android 移植版 v{{ appInfo?.versionName || "0.3.0-alpha" }} （Build
            {{ appInfo?.versionCode ?? 5 }}）
          </div>
        </div>

        <div class="am-group-label">运行环境</div>
        <div class="am-inset-group">
          <div class="am-table-row">
            <span class="am-table-label">Rust 音频引擎</span>
            <span class="ms-right-muted" :class="{ ok: appInfo?.rustEngineLoaded }">
              {{ appInfo?.rustEngineLoaded ? "已加载" : "未加载" }}
            </span>
          </div>
          <div v-if="appInfo?.outputSampleRate" class="am-table-row">
            <span class="am-table-label">当前输出规格</span>
            <span class="ms-right-muted">
              {{
                (appInfo.outputSampleRate / 1000).toFixed(
                  appInfo.outputSampleRate % 1000 === 0 ? 0 : 1,
                )
              }}
              kHz / {{ appInfo.outputChannels || 2 }} ch
            </span>
          </div>
          <div class="am-table-row">
            <span class="am-table-label">设备型号</span>
            <span class="ms-right-muted">{{ appInfo?.deviceModel || "Android" }}</span>
          </div>
          <div class="am-table-row last">
            <span class="am-table-label">系统版本</span>
            <span class="ms-right-muted">
              Android {{ appInfo?.androidVersion || "-" }}（API {{ appInfo?.sdkInt || "-" }}）
            </span>
          </div>
        </div>
        <p class="am-group-footer">
          播放核心复用 SPlayer-Next 原版 Rust audio-engine（AAudio），歌词界面复用 Vue 3 与 AMLL
        </p>
      </div>
      </Transition>
    </div>
  </div>
</template>

<style scoped>
.ms-root {
  display: flex;
  flex-direction: column;
  padding-bottom: 108px;
}

.ms-pane {
  display: flex;
  flex-direction: column;
}

.am-nav-bar {
  height: 50px;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.nm-settings-nav-left {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.am-nav-back {
  width: 38px;
  height: 38px;
  border: none;
  border-radius: 12px;
  background: transparent;
  color: var(--nm-icon);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.nm-settings-nav-title {
  font-size: 20px;
  font-weight: 600;
  letter-spacing: -0.01em;
  color: var(--md-on-surface);
}

/* ==================== Namida settings.png Bento 快捷网格 ==================== */
.nm-bento-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 48px 48px;
  gap: 8px;
  margin: 8px 0 18px;
}

.nm-bento-wide {
  min-height: 56px;
  padding: 10px 12px;
  border-radius: 13px;
  border: 1px solid var(--nm-border-soft);
  background: var(--md-surface-low);
  box-shadow: 0 3px 12px rgba(0, 0, 0, 0.16);
  display: flex;
  align-items: center;
  gap: 11px;
  text-align: left;
  min-width: 0;
}

.nm-bento-ico {
  color: var(--nm-icon);
  flex-shrink: 0;
}

.nm-bento-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.nm-bento-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--md-on-surface);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.nm-bento-sub {
  margin-top: 2px;
  font-size: 11px;
  color: var(--md-on-surface-variant);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.nm-bento-sq {
  width: 48px;
  height: 100%;
  min-height: 56px;
  border-radius: 13px;
  border: 1px solid var(--nm-border-soft);
  background: var(--md-surface-low);
  box-shadow: 0 3px 12px rgba(0, 0, 0, 0.16);
  color: var(--nm-icon);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

/* ==================== 无框通透设置项列表 ==================== */
.nm-settings-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.nm-settings-row {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 14px 4px;
  border: none;
  border-radius: 14px;
  background: transparent;
  text-align: left;
}

.nm-settings-row:active {
  background: rgba(255, 255, 255, 0.05);
}

.nm-row-ico {
  color: var(--nm-icon);
  flex-shrink: 0;
}

.nm-row-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.nm-row-title {
  font-size: 16px;
  font-weight: 500;
  color: var(--md-on-surface);
}

.nm-row-sub {
  font-size: 12.5px;
  color: var(--md-on-surface-variant);
  line-height: 1.35;
}

/* ==================== 二级设置页 ==================== */
.am-large-title {
  margin: 4px 0 10px;
  font-size: 24px;
  font-weight: 600;
  letter-spacing: -0.015em;
  line-height: 1.2;
  color: var(--md-on-surface);
}

.am-large-title.sub {
  margin-top: 6px;
}

.am-group-label {
  margin: 20px 0 6px 2px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--md-primary);
  letter-spacing: 0.02em;
}

.am-group-footer {
  margin: 8px 4px 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--md-on-surface-muted);
}

.am-inset-group {
  display: flex;
  flex-direction: column;
  border-radius: 14px;
  border: 1px solid var(--nm-border-soft);
  background: var(--md-surface-low);
  overflow: hidden;
}

.am-group-pad {
  padding: 12px 14px;
  border-bottom: 1px solid var(--nm-border-soft);
}

.am-group-pad:last-child {
  border-bottom: none;
}

.border-top {
  border-top: none;
}

.am-table-row {
  width: 100%;
  min-height: 50px;
  padding: 10px 14px;
  border: none;
  border-bottom: 1px solid var(--nm-border-soft);
  background: transparent;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  text-align: left;
  position: relative;
}

.am-table-row.last,
.am-table-row:last-child {
  border-bottom: none;
}

.am-table-row.btn:active {
  background: rgba(255, 255, 255, 0.06);
}

.am-table-label {
  font-size: 14.5px;
  font-weight: 500;
  color: var(--md-on-surface);
}

.am-table-label.red {
  color: var(--md-primary);
}

.am-table-label.muted {
  color: var(--md-on-surface-variant);
}

.am-row-right-val {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 13.5px;
  color: var(--md-on-surface-variant);
  flex-shrink: 0;
}

.am-chevron {
  color: var(--md-on-surface-muted);
  flex-shrink: 0;
}

.am-segmented {
  display: flex;
  padding: 3px;
  gap: 3px;
  border-radius: 11px;
  border: 1px solid var(--nm-border-soft);
  background: rgba(0, 0, 0, 0.2);
}

.am-seg-item {
  flex: 1;
  height: 32px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--md-on-surface-variant);
  font-size: 12.5px;
  font-weight: 500;
}

.am-seg-item.active {
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
  font-weight: 600;
}

/* Namida 风格克制小巧胶囊开关 */
.ios-switch {
  width: 44px;
  height: 24px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.14);
  border: 1px solid rgba(255, 255, 255, 0.14);
  position: relative;
  transition: background 180ms ease, border-color 180ms ease;
  flex-shrink: 0;
}

.ios-switch::after {
  content: "";
  position: absolute;
  top: 3px;
  left: 3px;
  width: 16px;
  height: 16px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.72);
  transition:
    transform 210ms var(--ease-expressive, cubic-bezier(0.22, 1, 0.36, 1)),
    background 180ms ease;
}

.ios-switch.on {
  background: var(--md-primary-container);
  border-color: var(--md-primary);
}

.ios-switch.on::after {
  background: var(--md-primary);
  transform: translateX(20px);
}

.am-preset-pill {
  min-width: 52px;
  height: 31px;
  padding: 0 12px;
  border: 1px solid var(--nm-border-soft);
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.04);
  color: var(--md-on-surface-variant);
  font-size: 12.5px;
  font-weight: 500;
  white-space: nowrap;
}

.am-slider-row {
  padding: 12px 14px;
  border-bottom: 1px solid var(--nm-border-soft);
}

.am-slider-row.last,
.am-slider-row:last-child {
  border-bottom: none;
}

.am-slider-head {
  display: flex;
  justify-content: space-between;
  font-size: 14px;
  color: var(--md-on-surface);
  margin-bottom: 8px;
}

.am-slider-val {
  color: var(--md-primary);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.ios-range {
  width: 100%;
  accent-color: var(--md-primary);
}

.am-textarea {
  width: 100%;
  box-sizing: border-box;
  border-radius: 12px;
  border: 1px solid var(--nm-border-soft);
  background: rgba(0, 0, 0, 0.24);
  color: var(--md-on-surface);
  font-size: 13px;
  padding: 10px 12px;
  resize: none;
  outline: none;
}

.am-textarea.compact {
  min-height: 78px;
  margin-bottom: 10px;
}

.am-primary-btn {
  height: 40px;
  border: 1px solid var(--md-primary);
  border-radius: 12px;
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
  font-size: 14px;
  font-weight: 600;
}

.am-primary-btn.full {
  width: 100%;
}

.ms-sub-caption {
  font-size: 12.5px;
  color: var(--md-on-surface-variant);
  margin-bottom: 8px;
}

.ms-chip-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
}

.ms-chip-grid .am-preset-pill.active {
  background: var(--md-primary-container);
  border-color: var(--md-primary);
  color: var(--md-on-primary-container);
}

.ms-cache-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.ms-cache-sub {
  font-size: 11.5px;
  color: var(--md-on-surface-variant);
  font-variant-numeric: tabular-nums;
}

.ms-mini-action {
  padding: 5px 12px;
  border-radius: 10px;
  border: 1px solid var(--nm-border-soft);
  background: rgba(255, 255, 255, 0.05);
  color: var(--md-primary);
  font-size: 12px;
  font-weight: 600;
  flex-shrink: 0;
}

.ms-right-muted {
  font-size: 13px;
  color: var(--md-on-surface-variant);
  text-align: right;
}

.ms-right-muted.ok {
  color: #9be4b0;
}

.ms-about-hero {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 24px 16px 20px;
  border-radius: 16px;
  border: 1px solid var(--nm-border-soft);
  background: var(--md-surface-low);
  gap: 6px;
  margin-top: 6px;
}

.ms-about-logo {
  width: 68px;
  height: 68px;
  border-radius: 18px;
  background: #ffffff;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 10px 26px rgba(0, 0, 0, 0.32);
  margin-bottom: 6px;
}

.ms-about-name {
  font-size: 20px;
  font-weight: 600;
  color: var(--md-on-surface);
}

.ms-about-ver {
  font-size: 12.5px;
  color: var(--md-on-surface-variant);
}

.stage-fade-enter-active,
.stage-fade-leave-active {
  transition: opacity 0.16s ease, transform 0.16s ease;
}

.stage-fade-enter-from,
.stage-fade-leave-to {
  opacity: 0;
  transform: translateY(4px);
}

.nm-bento-wide,
.nm-bento-sq,
.nm-settings-row,
.am-nav-back,
.am-table-row.btn,
.am-seg-item,
.am-preset-pill,
.ms-mini-action,
.am-primary-btn {
  transition:
    transform 150ms var(--ease-expressive, cubic-bezier(0.22, 1, 0.36, 1)),
    background 140ms ease;
}

.nm-bento-wide:active,
.nm-bento-sq:active,
.am-seg-item:active,
.am-preset-pill:active,
.ms-mini-action:active,
.am-primary-btn:active {
  transform: scale(0.95);
}

.nm-settings-row:active,
.am-table-row.btn:active {
  transform: scale(0.99);
}
</style>

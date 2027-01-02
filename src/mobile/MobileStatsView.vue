<script setup lang="ts">
import MobileIcon from "./MobileIcon.vue";
import type { MobileQueueItem, NativePlayStatsPage } from "./androidBridge";

const props = defineProps<{
  data: NativePlayStatsPage;
  initialTab?: "recent" | "top";
}>();

const emit = defineEmits<{
  (e: "back"): void;
  (e: "refresh"): void;
  (e: "play", list: MobileQueueItem[], index: number): void;
}>();

const tab = ref<"recent" | "top">(props.initialTab ?? "recent");

watch(
  () => props.initialTab,
  (next) => {
    if (next) tab.value = next;
  },
);

const formatMinutes = (ms: number): string => {
  if (!ms || ms <= 0) return "0 分钟";
  const mins = Math.round(ms / 60000);
  if (mins < 60) return `${Math.max(1, mins)} 分钟`;
  return `${(mins / 60).toFixed(1)} 小时`;
};

const formatAgo = (ts: number): string => {
  const diff = Math.max(0, Date.now() - ts);
  const mins = Math.floor(diff / 60000);
  if (mins < 1) return "刚刚";
  if (mins < 60) return `${mins} 分钟前`;
  const hours = Math.floor(mins / 60);
  if (hours < 24) return `${hours} 小时前`;
  const days = Math.floor(hours / 24);
  return `${days} 天前`;
};

const recentTracks = computed(() => props.data.recent.map((r) => r.track));
const topTracks = computed(() => props.data.topTracks.map((r) => r.track));
</script>

<template>
  <div class="mp-root">
    <div class="m3-sticky-bar">
      <div class="mp-nav-left">
        <button class="mp-back" title="返回" @click="emit('back')">
          <MobileIcon name="back" :size="21" />
        </button>
        <span class="mp-nav-title">听歌统计</span>
      </div>
      <button class="mp-action" title="刷新" @click="emit('refresh')">
        <MobileIcon name="refresh" :size="19" />
      </button>
    </div>

    <div class="mp-kpi-grid">
      <div class="mp-kpi-card">
        <span class="mp-kpi-lbl">今日听歌</span>
        <span class="mp-kpi-val">{{ formatMinutes(data.summary.todayListenedMs) }}</span>
      </div>
      <div class="mp-kpi-card">
        <span class="mp-kpi-lbl">本周听歌</span>
        <span class="mp-kpi-val">{{ formatMinutes(data.summary.weekListenedMs) }}</span>
      </div>
      <div class="mp-kpi-card">
        <span class="mp-kpi-lbl">累计播放</span>
        <span class="mp-kpi-val">{{ data.summary.totalPlayCount }} 次</span>
      </div>
      <div class="mp-kpi-card">
        <span class="mp-kpi-lbl">连续听歌</span>
        <span class="mp-kpi-val">{{ data.summary.streakDays }} 天</span>
      </div>
    </div>

    <div class="mp-tabs">
      <button class="mp-tab" :class="{ active: tab === 'recent' }" @click="tab = 'recent'">
        最近播放 · {{ data.recent.length }}
      </button>
      <button class="mp-tab" :class="{ active: tab === 'top' }" @click="tab = 'top'">
        最常播放 · {{ data.topTracks.length }}
      </button>
    </div>

    <div v-if="tab === 'recent'" class="mp-list">
      <div v-if="data.recent.length === 0" class="mp-empty">还没有播放记录，先去听首歌吧</div>
      <button
        v-for="(entry, idx) in data.recent"
        :key="`r-${entry.track.id}-${idx}`"
        class="mp-row"
        @click="emit('play', recentTracks, idx)"
      >
        <div class="mp-art">
          <img v-if="entry.track.coverUrl" :src="entry.track.coverUrl" loading="lazy" alt="" />
          <MobileIcon v-else name="music" :size="17" class="mp-art-ph" />
        </div>
        <div class="mp-meta">
          <div class="mp-name">{{ entry.track.title }}</div>
          <div class="mp-sub">{{ entry.track.artist }} · {{ formatAgo(entry.lastPlayedAt) }}</div>
        </div>
        <span class="mp-badge">{{ entry.playCount }} 次</span>
      </button>
    </div>

    <div v-else class="mp-list">
      <div v-if="data.topTracks.length === 0" class="mp-empty">暂无统计数据</div>
      <button
        v-for="(entry, idx) in data.topTracks"
        :key="`t-${entry.track.id}-${idx}`"
        class="mp-row"
        @click="emit('play', topTracks, idx)"
      >
        <span class="mp-rank" :class="{ hot: idx < 3 }">{{ idx + 1 }}</span>
        <div class="mp-art">
          <img v-if="entry.track.coverUrl" :src="entry.track.coverUrl" loading="lazy" alt="" />
          <MobileIcon v-else name="music" :size="17" class="mp-art-ph" />
        </div>
        <div class="mp-meta">
          <div class="mp-name">{{ entry.track.title }}</div>
          <div class="mp-sub">{{ entry.track.artist }}</div>
        </div>
        <span class="mp-badge hot">{{ entry.playCount }} 次</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.mp-root {
  display: flex;
  flex-direction: column;
  padding-bottom: 96px;
}

.mp-nav-left {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.mp-back,
.mp-action {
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

.mp-nav-title {
  font-size: 19px;
  font-weight: 600;
  letter-spacing: -0.01em;
  color: var(--md-on-surface);
}

.mp-kpi-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin: 8px 0 16px;
}

.mp-kpi-card {
  border-radius: 12px;
  padding: 12px 14px;
  border: 1px solid var(--nm-border-soft);
  background: var(--md-surface-low);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.mp-kpi-lbl {
  font-size: 12.5px;
  color: var(--md-on-surface-variant);
}

.mp-kpi-val {
  font-size: 14px;
  font-weight: 600;
  color: var(--md-on-surface);
  font-variant-numeric: tabular-nums;
}

.mp-tabs {
  display: flex;
  border-bottom: 1px solid var(--nm-border-soft);
  margin-bottom: 10px;
}

.mp-tab {
  flex: 1;
  height: 38px;
  border: none;
  background: transparent;
  color: var(--md-on-surface-muted);
  font-size: 13.5px;
  font-weight: 500;
  position: relative;
}

.mp-tab.active {
  color: var(--md-on-surface);
  font-weight: 600;
}

.mp-tab.active::after {
  content: "";
  position: absolute;
  left: 22%;
  right: 22%;
  bottom: -1px;
  height: 2px;
  border-radius: 999px;
  background: var(--md-primary);
}

.mp-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.mp-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 10px;
  border-radius: 12px;
  border: 1px solid transparent;
  background: transparent;
  text-align: left;
  width: 100%;
}

.mp-row:active {
  background: var(--md-surface-low);
  border-color: var(--nm-border-soft);
}

.mp-rank {
  width: 22px;
  text-align: center;
  font-size: 13px;
  font-weight: 600;
  color: var(--md-on-surface-muted);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

.mp-rank.hot {
  color: var(--md-primary);
}

.mp-art {
  width: 44px;
  height: 44px;
  border-radius: 9px;
  overflow: hidden;
  background: var(--md-surface);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.mp-art img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.mp-art-ph {
  color: var(--md-on-surface-muted);
}

.mp-meta {
  flex: 1;
  min-width: 0;
}

.mp-name {
  font-size: 14.5px;
  font-weight: 500;
  color: var(--md-on-surface);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mp-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--md-on-surface-variant);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mp-badge {
  font-size: 11.5px;
  color: var(--md-on-surface-muted);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

.mp-badge.hot {
  color: var(--md-primary);
  font-weight: 600;
}

.mp-empty {
  padding: 44px 16px;
  text-align: center;
  font-size: 13.5px;
  color: var(--md-on-surface-muted);
}
</style>

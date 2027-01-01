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
    <div class="mp-nav">
      <button class="mp-back" @click="emit('back')">
        <MobileIcon name="back" :size="20" />
        <span>我的</span>
      </button>
      <button class="mp-action" title="刷新" @click="emit('refresh')">
        <MobileIcon name="refresh" :size="19" />
      </button>
    </div>

    <h1 class="mp-title">听歌统计与历史</h1>

    <div class="mp-kpi-grid">
      <div class="mp-kpi-card">
        <div class="mp-kpi-val">{{ formatMinutes(data.summary.todayListenedMs) }}</div>
        <div class="mp-kpi-lbl">今日听歌</div>
      </div>
      <div class="mp-kpi-card">
        <div class="mp-kpi-val">{{ formatMinutes(data.summary.weekListenedMs) }}</div>
        <div class="mp-kpi-lbl">本周听歌</div>
      </div>
      <div class="mp-kpi-card">
        <div class="mp-kpi-val">{{ data.summary.totalPlayCount }} 次</div>
        <div class="mp-kpi-lbl">累计播放</div>
      </div>
      <div class="mp-kpi-card">
        <div class="mp-kpi-val">{{ data.summary.streakDays }} 天</div>
        <div class="mp-kpi-lbl">连续听歌</div>
      </div>
    </div>

    <div class="mp-seg">
      <button class="mp-seg-item" :class="{ active: tab === 'recent' }" @click="tab = 'recent'">
        最近播放（{{ data.recent.length }}）
      </button>
      <button class="mp-seg-item" :class="{ active: tab === 'top' }" @click="tab = 'top'">
        最常播放（{{ data.topTracks.length }}）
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
          <MobileIcon v-else name="music" :size="18" class="mp-art-ph" />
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
          <MobileIcon v-else name="music" :size="18" class="mp-art-ph" />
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
  padding-bottom: 18px;
}

.mp-nav {
  height: 44px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-left: -8px;
}

.mp-back {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  border: none;
  background: transparent;
  color: #fa2d48;
  font-size: 17px;
  padding: 6px 4px;
}

.mp-action {
  width: 34px;
  height: 34px;
  border: none;
  background: transparent;
  color: #fa2d48;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.mp-title {
  margin: 2px 0 14px;
  font-size: 30px;
  font-weight: 700;
  letter-spacing: -0.025em;
  color: #ffffff;
}

.mp-kpi-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 16px;
}

.mp-kpi-card {
  border-radius: 14px;
  padding: 14px 16px;
  background: #1c1c1e;
}

.mp-kpi-val {
  font-size: 20px;
  font-weight: 700;
  color: #ffffff;
  font-variant-numeric: tabular-nums;
}

.mp-kpi-lbl {
  margin-top: 4px;
  font-size: 12px;
  color: rgba(235, 235, 245, 0.58);
}

.mp-seg {
  display: flex;
  padding: 2px;
  border-radius: 9px;
  background: #1c1c1e;
  margin-bottom: 12px;
}

.mp-seg-item {
  flex: 1;
  height: 32px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: rgba(235, 235, 245, 0.65);
  font-size: 13px;
  font-weight: 500;
}

.mp-seg-item.active {
  background: #636366;
  color: #ffffff;
  font-weight: 600;
}

.mp-list {
  display: flex;
  flex-direction: column;
}

.mp-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 9px 0;
  border: none;
  border-bottom: 0.5px solid rgba(255, 255, 255, 0.1);
  background: transparent;
  text-align: left;
  width: 100%;
}

.mp-rank {
  width: 20px;
  text-align: center;
  font-size: 14px;
  font-weight: 700;
  color: rgba(235, 235, 245, 0.45);
  font-variant-numeric: tabular-nums;
}

.mp-rank.hot {
  color: #fa2d48;
}

.mp-art {
  width: 44px;
  height: 44px;
  border-radius: 8px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.08);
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
  color: rgba(255, 255, 255, 0.35);
}

.mp-meta {
  flex: 1;
  min-width: 0;
}

.mp-name {
  font-size: 15px;
  color: #ffffff;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mp-sub {
  margin-top: 2px;
  font-size: 12px;
  color: rgba(235, 235, 245, 0.55);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mp-badge {
  font-size: 12px;
  color: rgba(235, 235, 245, 0.6);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

.mp-badge.hot {
  color: #ff6b80;
  font-weight: 600;
}

.mp-empty {
  padding: 36px 16px;
  text-align: center;
  font-size: 14px;
  color: rgba(235, 235, 245, 0.5);
}

.mp-back,
.mp-action,
.mp-seg-item,
.mp-kpi-card,
.mp-row {
  transition:
    transform var(--dur-press-out, 180ms) var(--ease-spring-out, cubic-bezier(0.22, 1, 0.36, 1)),
    background 140ms ease,
    opacity 140ms ease;
}

.mp-back:active,
.mp-action:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.9);
  opacity: 0.78;
}

.mp-seg-item:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.96);
}

.mp-kpi-card:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.97);
}

.mp-row:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.99);
  background: rgba(255, 255, 255, 0.06);
}
</style>

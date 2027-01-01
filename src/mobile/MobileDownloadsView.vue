<script setup lang="ts">
import MobileIcon from "./MobileIcon.vue";
import { formatBytes } from "./mobileSettings";
import type { MobileQueueItem, NativeDownloadItem } from "./androidBridge";

const props = defineProps<{
  items: NativeDownloadItem[];
}>();

const emit = defineEmits<{
  (e: "back"): void;
  (e: "play", item: MobileQueueItem): void;
  (e: "retry", item: MobileQueueItem): void;
  (e: "cancel", taskId: string): void;
  (e: "delete", taskId: string): void;
}>();

const doneCount = computed(() => props.items.filter((i) => i.status === "done").length);
const totalDoneBytes = computed(() =>
  props.items
    .filter((i) => i.status === "done")
    .reduce((sum, i) => sum + (i.totalBytes || i.downloadedBytes || 0), 0),
);

const progressPct = (item: NativeDownloadItem): number => {
  if (item.status === "done") return 100;
  if (!item.totalBytes || item.totalBytes <= 0) return 0;
  return Math.min(100, Math.round((item.downloadedBytes / item.totalBytes) * 100));
};

const statusText = (item: NativeDownloadItem): string => {
  if (item.status === "done") return `${formatBytes(item.totalBytes || item.downloadedBytes)} · 已下载`;
  if (item.status === "downloading") {
    const pct = progressPct(item);
    return item.totalBytes > 0
      ? `${pct}% · ${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)}`
      : `下载中 · ${formatBytes(item.downloadedBytes)}`;
  }
  if (item.status === "queued") return "排队中…";
  if (item.status === "canceled") return "已取消";
  return `失败：${item.error || "未知原因"}`;
};
</script>

<template>
  <div class="md-root">
    <div class="md-nav">
      <button class="md-back" @click="emit('back')">
        <MobileIcon name="back" :size="20" />
        <span>我的</span>
      </button>
    </div>

    <h1 class="md-title">离线下载</h1>
    <p class="md-summary">
      已完成 {{ doneCount }} 首 · 共 {{ formatBytes(totalDoneBytes) }}（不受缓存上限淘汰影响）
    </p>

    <div v-if="items.length === 0" class="md-empty">
      暂无离线下载歌曲，可在播放页右上角「···」点击「下载到本地」
    </div>

    <div v-else class="md-list">
      <div
        v-for="item in items"
        :key="item.taskId"
        class="md-row"
        @click="item.status === 'done' && item.track ? emit('play', item.track) : undefined"
      >
        <div class="md-art">
          <img v-if="item.coverUrl" :src="item.coverUrl" loading="lazy" alt="" />
          <MobileIcon v-else name="music" :size="18" class="md-art-ph" />
        </div>
        <div class="md-meta">
          <div class="md-name">{{ item.title }}</div>
          <div class="md-sub">{{ item.artist }} · {{ statusText(item) }}</div>
          <div v-if="item.status === 'downloading'" class="md-bar">
            <div class="md-bar-fill" :style="{ width: `${progressPct(item)}%` }" />
          </div>
        </div>
        <div class="md-ops" @click.stop>
          <button
            v-if="item.status === 'downloading' || item.status === 'queued'"
            class="md-pill"
            @click="emit('cancel', item.taskId)"
          >
            取消
          </button>
          <button
            v-else-if="(item.status === 'failed' || item.status === 'canceled') && item.track"
            class="md-pill retry"
            @click="emit('retry', item.track)"
          >
            重试
          </button>
          <button class="md-del" title="删除" @click="emit('delete', item.taskId)">
            <MobileIcon name="trash" :size="16" />
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.md-root {
  display: flex;
  flex-direction: column;
  padding-bottom: 18px;
}

.md-nav {
  height: 44px;
  display: flex;
  align-items: center;
  margin-left: -8px;
}

.md-back {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  border: none;
  background: transparent;
  color: #fa2d48;
  font-size: 17px;
  padding: 6px 4px;
}

.md-title {
  margin: 2px 0 6px;
  font-size: 30px;
  font-weight: 700;
  letter-spacing: -0.025em;
  color: #ffffff;
}

.md-summary {
  margin: 0 0 14px;
  font-size: 13px;
  color: rgba(235, 235, 245, 0.58);
}

.md-empty {
  padding: 40px 16px;
  text-align: center;
  font-size: 14px;
  line-height: 1.5;
  color: rgba(235, 235, 245, 0.5);
}

.md-list {
  display: flex;
  flex-direction: column;
}

.md-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 0.5px solid rgba(255, 255, 255, 0.1);
}

.md-art {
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

.md-art img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.md-art-ph {
  color: rgba(255, 255, 255, 0.35);
}

.md-meta {
  flex: 1;
  min-width: 0;
}

.md-name {
  font-size: 15px;
  color: #ffffff;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.md-sub {
  margin-top: 2px;
  font-size: 12px;
  color: rgba(235, 235, 245, 0.56);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.md-bar {
  margin-top: 6px;
  height: 3px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.14);
  overflow: hidden;
}

.md-bar-fill {
  height: 100%;
  background: #fa2d48;
  border-radius: 999px;
  transition: width 0.2s linear;
}

.md-ops {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.md-pill {
  padding: 5px 10px;
  border: none;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.12);
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
}

.md-pill.retry {
  background: rgba(250, 45, 72, 0.22);
  color: #ff8e9e;
}

.md-del {
  width: 30px;
  height: 30px;
  border: none;
  background: transparent;
  color: rgba(235, 235, 245, 0.5);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.md-back,
.md-row,
.md-pill,
.md-del {
  transition:
    transform var(--dur-press-out, 180ms) var(--ease-spring-out, cubic-bezier(0.22, 1, 0.36, 1)),
    background 140ms ease,
    opacity 140ms ease;
}

.md-back:active,
.md-del:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.88);
  opacity: 0.78;
}

.md-pill:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.92);
}

.md-row:active {
  transition-duration: var(--dur-press-in, 75ms);
  transform: scale(0.99);
  background: rgba(255, 255, 255, 0.06);
}
</style>

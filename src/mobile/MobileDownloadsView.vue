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
    <div class="m3-sticky-bar">
      <div class="md-nav-left">
        <button class="md-back" title="返回" @click="emit('back')">
          <MobileIcon name="back" :size="21" />
        </button>
        <span class="md-nav-title">离线下载</span>
      </div>
    </div>

    <div class="md-summary-strip">
      <span>已完成 <strong>{{ doneCount }}</strong> 首</span>
      <span class="md-dot">·</span>
      <span>占用 <strong>{{ formatBytes(totalDoneBytes) }}</strong></span>
      <span class="md-note">不受缓存上限淘汰</span>
    </div>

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
          <MobileIcon v-else name="music" :size="17" class="md-art-ph" />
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
            class="nm-outline-btn md-pill"
            @click="emit('cancel', item.taskId)"
          >
            取消
          </button>
          <button
            v-else-if="(item.status === 'failed' || item.status === 'canceled') && item.track"
            class="nm-outline-btn md-pill retry"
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
  padding-bottom: 96px;
}

.md-nav-left {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.md-back {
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

.md-nav-title {
  font-size: 19px;
  font-weight: 600;
  color: var(--md-on-surface);
}

.md-summary-strip {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  padding: 11px 14px;
  border-radius: 12px;
  border: 1px solid var(--nm-border-soft);
  background: var(--md-surface-low);
  margin: 8px 0 14px;
  font-size: 12.5px;
  color: var(--md-on-surface-variant);
  font-variant-numeric: tabular-nums;
}

.md-summary-strip strong {
  color: var(--md-on-surface);
  font-weight: 600;
}

.md-note {
  margin-left: auto;
  font-size: 11.5px;
  color: var(--md-on-surface-muted);
}

.md-empty {
  padding: 44px 18px;
  text-align: center;
  font-size: 13.5px;
  line-height: 1.55;
  color: var(--md-on-surface-muted);
}

.md-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.md-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 10px;
  border-radius: 12px;
  border: 1px solid transparent;
}

.md-row:active {
  background: var(--md-surface-low);
  border-color: var(--nm-border-soft);
}

.md-art {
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

.md-art img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.md-art-ph {
  color: var(--md-on-surface-muted);
}

.md-meta {
  flex: 1;
  min-width: 0;
}

.md-name {
  font-size: 14.5px;
  font-weight: 500;
  color: var(--md-on-surface);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.md-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--md-on-surface-variant);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.md-bar {
  margin-top: 6px;
  height: 3px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.12);
  overflow: hidden;
}

.md-bar-fill {
  height: 100%;
  background: var(--md-primary);
  border-radius: 999px;
  transition: width 0.2s linear;
}

.md-ops {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.md-pill {
  height: 28px;
  padding: 0 10px;
  font-size: 11.5px;
}

.md-pill.retry {
  border-color: var(--md-primary);
  color: var(--md-primary);
}

.md-del {
  width: 32px;
  height: 32px;
  border: none;
  border-radius: 10px;
  background: transparent;
  color: var(--md-on-surface-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}
</style>

<script setup lang="ts">
export type MobileIconName =
  | "library"
  | "discover"
  | "home"
  | "search"
  | "settings"
  | "play"
  | "pause"
  | "prev"
  | "next"
  | "shuffle"
  | "repeat"
  | "repeat-one"
  | "queue"
  | "lyrics"
  | "eq"
  | "chevron-down"
  | "chevron-right"
  | "back"
  | "more"
  | "more-v"
  | "folder"
  | "disc"
  | "user"
  | "music"
  | "refresh"
  | "plus"
  | "close"
  | "trash"
  | "heart"
  | "undo"
  | "palette"
  | "sliders"
  | "cloud"
  | "database"
  | "info"
  | "heart-outline"
  | "download"
  | "chart"
  | "history"
  | "folder-plus"
  | "grid"
  | "playlist"
  | "menu"
  | "sun"
  | "moon"
  | "sparkles";

withDefaults(
  defineProps<{
    name: MobileIconName;
    size?: number;
  }>(),
  { size: 22 },
);
</script>

<template>
  <!-- 原创圆角断笔描边图标集（1.55px 轻量线条，呼应 Namida 通透视觉语言） -->
  <svg
    :width="size"
    :height="size"
    viewBox="0 0 24 24"
    fill="none"
    xmlns="http://www.w3.org/2000/svg"
    aria-hidden="true"
  >
    <template v-if="name === 'play'">
      <path
        d="M7.2 5.4C7.2 4.55 8.12 4.04 8.85 4.48L18.8 10.6C19.5 11.03 19.5 12.05 18.8 12.48L8.85 18.6C8.12 19.04 7.2 18.53 7.2 17.68V5.4Z"
        fill="currentColor"
      />
    </template>
    <template v-else-if="name === 'pause'">
      <rect x="6.5" y="4.8" width="4" height="14.4" rx="1.7" fill="currentColor" />
      <rect x="13.5" y="4.8" width="4" height="14.4" rx="1.7" fill="currentColor" />
    </template>
    <template v-else-if="name === 'next'">
      <path
        d="M5 6.8C5 6.08 5.8 5.65 6.4 6.05L14.2 11.25C14.74 11.61 14.74 12.39 14.2 12.75L6.4 17.95C5.8 18.35 5 17.92 5 17.2V6.8Z"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linejoin="round"
      />
      <path d="M18.2 6.5V17.5" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'prev'">
      <path
        d="M19 6.8C19 6.08 18.2 5.65 17.6 6.05L9.8 11.25C9.26 11.61 9.26 12.39 9.8 12.75L17.6 17.95C18.2 18.35 19 17.92 19 17.2V6.8Z"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linejoin="round"
      />
      <path d="M5.8 6.5V17.5" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'shuffle'">
      <path
        d="M17.5 4.8L20.3 7.6L17.5 10.4M17.5 13.6L20.3 16.4L17.5 19.2"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path
        d="M3.7 7.6H6.8C8.3 7.6 9.6 8.3 10.5 9.5L13.5 14.5C14.4 15.7 15.7 16.4 17.2 16.4H20"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
      />
      <path
        d="M3.7 16.4H6.8C8.3 16.4 9.6 15.7 10.5 14.5M13.5 9.5C14.4 8.3 15.7 7.6 17.2 7.6H20"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'repeat' || name === 'repeat-one'">
      <path
        d="M17.5 3.8L20.3 6.6L17.5 9.4M4.2 11.4V10C4.2 8.12 5.72 6.6 7.6 6.6H20M6.5 20.2L3.7 17.4L6.5 14.6M19.8 12.6V14C19.8 15.88 18.28 17.4 16.4 17.4H4"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <text
        v-if="name === 'repeat-one'"
        x="12"
        y="14.9"
        text-anchor="middle"
        font-size="8.2"
        font-weight="700"
        fill="currentColor"
      >
        1
      </text>
    </template>
    <template v-else-if="name === 'queue'">
      <circle cx="5" cy="7.2" r="1.2" fill="currentColor" />
      <path d="M9 7.2H20" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" />
      <circle cx="5" cy="12" r="1.2" fill="currentColor" />
      <path d="M9 12H17" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" />
      <circle cx="5" cy="16.8" r="1.2" fill="currentColor" />
      <path d="M9 16.8H19" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'lyrics'">
      <path
        d="M19.5 11.5V14.2C19.5 15.9 18.1 17.3 16.4 17.3H10.8L6.8 20.3C6.25 20.7 5.5 20.32 5.5 19.65V17.3C4.1 17.1 3 15.8 3 14.2V7.2C3 5.5 4.4 4.1 6.1 4.1H16.4C18.1 4.1 19.5 5.5 19.5 7.2"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path
        d="M9.4 9.5C9.4 11.2 8.6 12.2 7.3 12.8M14.4 9.5C14.4 11.2 13.6 12.2 12.3 12.8"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
      />
      <circle cx="8.9" cy="9.1" r="1.05" fill="currentColor" />
      <circle cx="13.9" cy="9.1" r="1.05" fill="currentColor" />
    </template>
    <template v-else-if="name === 'eq'">
      <path
        d="M5.5 10.5V13.5M10 6.8V17.2M14.5 9V15M19 7.8V16.2"
        stroke="currentColor"
        stroke-width="1.75"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'chevron-down'">
      <path
        d="M6.8 9.6L12 14.8L17.2 9.6"
        stroke="currentColor"
        stroke-width="1.7"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'chevron-right'">
      <path
        d="M9.6 6.8L14.8 12L9.6 17.2"
        stroke="currentColor"
        stroke-width="1.65"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'back'">
      <path
        d="M14.8 6L8.8 12L14.8 18"
        stroke="currentColor"
        stroke-width="1.75"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'more'">
      <circle cx="6.2" cy="12" r="1.45" fill="currentColor" />
      <circle cx="12" cy="12" r="1.45" fill="currentColor" />
      <circle cx="17.8" cy="12" r="1.45" fill="currentColor" />
    </template>
    <template v-else-if="name === 'more-v'">
      <circle cx="12" cy="6.2" r="1.35" fill="currentColor" />
      <circle cx="12" cy="12" r="1.35" fill="currentColor" />
      <circle cx="12" cy="17.8" r="1.35" fill="currentColor" />
    </template>
    <template v-else-if="name === 'home' || name === 'discover'">
      <path
        d="M3.8 11.4V17.4C3.8 19.2 5.2 20.6 7 20.6H17C18.8 20.6 20.2 19.2 20.2 17.4V11.4C20.2 10.2 19.6 9.1 18.7 8.4L13.7 4.4C12.7 3.6 11.3 3.6 10.3 4.4L5.3 8.4"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path d="M12 17.6V14.6" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'library'">
      <path
        d="M8.8 17.8V7.2C8.8 6.1 9.5 5.1 10.6 4.8L16.2 3.3C17.5 2.9 18.8 3.9 18.8 5.2V15.5"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <circle cx="6.5" cy="17.8" r="2.6" stroke="currentColor" stroke-width="1.6" />
      <circle cx="16.2" cy="15.5" r="2.6" stroke="currentColor" stroke-width="1.6" />
      <path d="M8.8 9.2L18.8 6.7" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'playlist'">
      <path d="M4 6.5H15M4 11.5H12.5M4 16.5H10" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
      <path d="M15.8 16.5V8.6L20 7.5V15" stroke="currentColor" stroke-width="1.55" stroke-linecap="round" stroke-linejoin="round" />
      <circle cx="14.1" cy="16.8" r="1.8" stroke="currentColor" stroke-width="1.55" />
      <circle cx="18.3" cy="15.2" r="1.8" stroke="currentColor" stroke-width="1.55" />
    </template>
    <template v-else-if="name === 'search'">
      <path
        d="M11.1 4.1C7.24 4.1 4.1 7.24 4.1 11.1C4.1 14.96 7.24 18.1 11.1 18.1C14.96 18.1 18.1 14.96 18.1 11.1C18.1 9.5 17.56 8.03 16.66 6.85"
        stroke="currentColor"
        stroke-width="1.65"
        stroke-linecap="round"
      />
      <path d="M17.2 17.2L20.1 20.1" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'settings'">
      <path
        d="M4.2 7.2H8.8M13.6 7.2H19.8M4.2 12H14M18.8 12H19.8M4.2 16.8H6.8M11.6 16.8H19.8"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
      />
      <circle cx="11.2" cy="7.2" r="2.1" stroke="currentColor" stroke-width="1.6" />
      <circle cx="16.4" cy="12" r="2.1" stroke="currentColor" stroke-width="1.6" />
      <circle cx="9.2" cy="16.8" r="2.1" stroke="currentColor" stroke-width="1.6" />
    </template>
    <template v-else-if="name === 'folder'">
      <path
        d="M20.4 13.6V16.8C20.4 18.7 18.9 20.2 17 20.2H7C5.1 20.2 3.6 18.7 3.6 16.8V7.2C3.6 5.4 5 4 6.8 4H9.4L11.6 6.6H17C18.9 6.6 20.4 8.1 20.4 10"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'disc'">
      <path
        d="M12 3.6C7.36 3.6 3.6 7.36 3.6 12C3.6 16.64 7.36 20.4 12 20.4C16.64 20.4 20.4 16.64 20.4 12C20.4 10.2 19.82 8.53 18.85 7.16"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linecap="round"
      />
      <circle cx="12" cy="12" r="2.6" stroke="currentColor" stroke-width="1.55" />
    </template>
    <template v-else-if="name === 'user'">
      <circle cx="12" cy="8.2" r="3.6" stroke="currentColor" stroke-width="1.55" />
      <path
        d="M5.1 19.6C5.9 16.2 8.65 14.3 12 14.3C14.2 14.3 16.2 15.1 17.5 16.5"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'music'">
      <path
        d="M9.4 17.2V6.8L19.2 4.6V14.8"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <circle cx="7.1" cy="17.5" r="2.4" stroke="currentColor" stroke-width="1.55" />
      <circle cx="16.9" cy="15.1" r="2.4" stroke="currentColor" stroke-width="1.55" />
    </template>
    <template v-else-if="name === 'refresh'">
      <path
        d="M19.8 11.2A7.9 7.9 0 0 0 6.2 5.7L4.2 8.1M4.2 4.2V8.1H8.1M4.2 12.8A7.9 7.9 0 0 0 17.8 18.3L19.8 15.9M19.8 19.8V15.9H15.9"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'plus'">
      <path d="M12 5.5V18.5M5.5 12H18.5" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'close'">
      <path d="M6.8 6.8L17.2 17.2M17.2 6.8L6.8 17.2" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'trash'">
      <path
        d="M4.8 7H19.2M9 7V5H15V7M8 7L8.9 18.6C9 19.4 9.7 20 10.5 20H13.5C14.3 20 15 19.4 15.1 18.6L16 7"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'heart'">
      <path
        d="M12 20C12 20 4.3 15 4.3 9.4C4.3 6.8 6.3 4.8 8.8 4.8C10.3 4.8 11.4 5.6 12 6.8C12.6 5.6 13.7 4.8 15.2 4.8C17.7 4.8 19.7 6.8 19.7 9.4C19.7 15 12 20 12 20Z"
        fill="currentColor"
      />
    </template>
    <template v-else-if="name === 'heart-outline'">
      <path
        d="M12 19.6C12 19.6 4.4 14.8 4.4 9.3C4.4 6.8 6.4 4.9 8.8 4.9C10.3 4.9 11.4 5.7 12 6.9C12.6 5.7 13.7 4.9 15.2 4.9C17.6 4.9 19.6 6.8 19.6 9.3C19.6 14.8 12 19.6 12 19.6Z"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'undo'">
      <path
        d="M8.5 7.2L4.2 11.5L8.5 15.8"
        stroke="currentColor"
        stroke-width="1.7"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path
        d="M4.6 11.5H14C17.2 11.5 19.8 14 19.8 17.2V18"
        stroke="currentColor"
        stroke-width="1.7"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'palette'">
      <path
        d="M12 3.8C7.47 3.8 3.8 7.3 3.8 11.6C3.8 15.9 7.47 19.4 12 19.4H13.3C14.5 19.4 15.4 18.5 15.4 17.3C15.4 16.7 15.2 16.2 14.8 15.8C14.4 15.4 14.2 14.9 14.2 14.4C14.2 13.2 15.2 12.3 16.4 12.3H18C19.4 12.3 20.2 11.2 20.2 9.8C20.2 6.5 16.5 3.8 12 3.8Z"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linejoin="round"
      />
      <circle cx="8.2" cy="11.5" r="1" fill="currentColor" />
      <circle cx="10.4" cy="8" r="1" fill="currentColor" />
      <circle cx="14.4" cy="8" r="1" fill="currentColor" />
    </template>
    <template v-else-if="name === 'sliders'">
      <path d="M4.5 7H19.5M4.5 12H19.5M4.5 17H19.5" stroke="currentColor" stroke-width="1.55" stroke-linecap="round" />
      <circle cx="9" cy="7" r="2" fill="var(--md-surface-solid, #151112)" stroke="currentColor" stroke-width="1.55" />
      <circle cx="15" cy="12" r="2" fill="var(--md-surface-solid, #151112)" stroke="currentColor" stroke-width="1.55" />
      <circle cx="10.5" cy="17" r="2" fill="var(--md-surface-solid, #151112)" stroke="currentColor" stroke-width="1.55" />
    </template>
    <template v-else-if="name === 'cloud'">
      <path
        d="M7.2 18.2H17.1C19.3 18.2 20.8 16.7 20.8 14.7C20.8 12.9 19.5 11.4 17.8 11.1C17.3 8.1 14.7 6 11.6 6C8.3 6 5.7 8.5 5.6 11.8C4 12.3 3.2 13.6 3.2 15.1C3.2 16.9 4.9 18.2 7.2 18.2Z"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'database'">
      <ellipse cx="12" cy="6.4" rx="7" ry="2.6" stroke="currentColor" stroke-width="1.55" />
      <path
        d="M5 6.4V17.6C5 19 8.1 20.2 12 20.2C15.9 20.2 19 19 19 17.6V6.4"
        stroke="currentColor"
        stroke-width="1.55"
      />
      <path
        d="M5 12C5 13.4 8.1 14.6 12 14.6C15.9 14.6 19 13.4 19 12"
        stroke="currentColor"
        stroke-width="1.55"
      />
    </template>
    <template v-else-if="name === 'info'">
      <path
        d="M12 3.8C7.47 3.8 3.8 7.47 3.8 12C3.8 16.53 7.47 20.2 12 20.2C16.53 20.2 20.2 16.53 20.2 12C20.2 10.3 19.68 8.72 18.8 7.4"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linecap="round"
      />
      <path d="M12 11V16" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" />
      <circle cx="12" cy="8" r="1.05" fill="currentColor" />
    </template>
    <template v-else-if="name === 'download'">
      <path
        d="M12 4.6V14.4M8.2 10.9L12 14.7L15.8 10.9"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path d="M5 18.5H19" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'chart'">
      <path d="M6.2 18.8V12.2M12 18.8V5.6M17.8 18.8V9.2" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'history'">
      <path
        d="M4.8 12A7.2 7.2 0 1 1 7.1 17.2M4.8 12V7.8M4.8 12H8.8"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path d="M12 8.2V12.2L14.6 13.8" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'folder-plus'">
      <path
        d="M20.2 13.6V17C20.2 18.6 18.9 19.9 17.3 19.9H6.7C5.1 19.9 3.8 18.6 3.8 17V7.2C3.8 5.6 5.1 4.3 6.7 4.3H9.4L11.4 6.6H17.3C18.9 6.6 20.2 7.9 20.2 9.5"
        stroke="currentColor"
        stroke-width="1.55"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path d="M12 11V16M9.5 13.5H14.5" stroke="currentColor" stroke-width="1.55" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'grid'">
      <rect x="4" y="4" width="6.5" height="6.5" rx="2" stroke="currentColor" stroke-width="1.55" />
      <rect x="13.5" y="4" width="6.5" height="6.5" rx="2" stroke="currentColor" stroke-width="1.55" />
      <rect x="4" y="13.5" width="6.5" height="6.5" rx="2" stroke="currentColor" stroke-width="1.55" />
      <rect x="13.5" y="13.5" width="6.5" height="6.5" rx="2" stroke="currentColor" stroke-width="1.55" />
    </template>
    <template v-else-if="name === 'menu'">
      <path d="M4.5 7H19.5M4.5 12H15.5M4.5 17H19.5" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'sun'">
      <circle cx="12" cy="12" r="4" stroke="currentColor" stroke-width="1.6" />
      <path d="M12 3.5V5.2M12 18.8V20.5M3.5 12H5.2M18.8 12H20.5M6 6L7.2 7.2M16.8 16.8L18 18M18 6L16.8 7.2M7.2 16.8L6 18" stroke="currentColor" stroke-width="1.55" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'moon'">
      <path d="M19.2 14.3A7.5 7.5 0 0 1 9.7 4.8A7.6 7.6 0 1 0 19.2 14.3Z" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" />
    </template>
    <template v-else-if="name === 'sparkles'">
      <path d="M12 4L13.6 9.4L19 11L13.6 12.6L12 18L10.4 12.6L5 11L10.4 9.4L12 4Z" stroke="currentColor" stroke-width="1.55" stroke-linejoin="round" />
    </template>
  </svg>
</template>

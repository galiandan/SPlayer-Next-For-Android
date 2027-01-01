<script setup lang="ts">
export type MobileIconName =
  | "library"
  | "discover"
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
  | "folder-plus";

withDefaults(
  defineProps<{
    name: MobileIconName;
    size?: number;
  }>(),
  { size: 22 },
);
</script>

<template>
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
        d="M6.8 5.2C6.8 4.4 7.7 3.9 8.4 4.3L19.1 11.1C19.8 11.5 19.8 12.5 19.1 12.9L8.4 19.7C7.7 20.1 6.8 19.6 6.8 18.8V5.2Z"
        fill="currentColor"
      />
    </template>
    <template v-else-if="name === 'pause'">
      <rect x="6" y="4.5" width="4.4" height="15" rx="1.6" fill="currentColor" />
      <rect x="13.6" y="4.5" width="4.4" height="15" rx="1.6" fill="currentColor" />
    </template>
    <template v-else-if="name === 'next'">
      <path
        d="M3.6 7.4C3.6 6.6 4.5 6.1 5.1 6.5L11.7 11.1C12.2 11.5 12.2 12.5 11.7 12.9L5.1 17.5C4.5 17.9 3.6 17.4 3.6 16.6V7.4Z"
        fill="currentColor"
      />
      <path
        d="M12.3 7.4C12.3 6.6 13.2 6.1 13.8 6.5L20.4 11.1C20.9 11.5 20.9 12.5 20.4 12.9L13.8 17.5C13.2 17.9 12.3 17.4 12.3 16.6V7.4Z"
        fill="currentColor"
      />
    </template>
    <template v-else-if="name === 'prev'">
      <path
        d="M20.4 7.4C20.4 6.6 19.5 6.1 18.9 6.5L12.3 11.1C11.8 11.5 11.8 12.5 12.3 12.9L18.9 17.5C19.5 17.9 20.4 17.4 20.4 16.6V7.4Z"
        fill="currentColor"
      />
      <path
        d="M11.7 7.4C11.7 6.6 10.8 6.1 10.2 6.5L3.6 11.1C3.1 11.5 3.1 12.5 3.6 12.9L10.2 17.5C10.8 17.9 11.7 17.4 11.7 16.6V7.4Z"
        fill="currentColor"
      />
    </template>
    <template v-else-if="name === 'shuffle'">
      <path
        d="M17.5 4.5L20.5 7.5L17.5 10.5M17.5 13.5L20.5 16.5L17.5 19.5"
        stroke="currentColor"
        stroke-width="1.9"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path
        d="M3.5 7.5H6.8C8.3 7.5 9.6 8.2 10.5 9.4L13.5 14.6C14.4 15.8 15.7 16.5 17.2 16.5H20"
        stroke="currentColor"
        stroke-width="1.9"
        stroke-linecap="round"
      />
      <path
        d="M3.5 16.5H6.8C8.3 16.5 9.6 15.8 10.5 14.6M13.5 9.4C14.4 8.2 15.7 7.5 17.2 7.5H20"
        stroke="currentColor"
        stroke-width="1.9"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'repeat' || name === 'repeat-one'">
      <path
        d="M17.5 3.5L20.5 6.5L17.5 9.5M4 11.5V10C4 8.07 5.57 6.5 7.5 6.5H20M6.5 20.5L3.5 17.5L6.5 14.5M20 12.5V14C20 15.93 18.43 17.5 16.5 17.5H4"
        stroke="currentColor"
        stroke-width="1.9"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <text
        v-if="name === 'repeat-one'"
        x="12"
        y="15"
        text-anchor="middle"
        font-size="8.5"
        font-weight="800"
        fill="currentColor"
      >
        1
      </text>
    </template>
    <template v-else-if="name === 'queue'">
      <circle cx="5" cy="7" r="1.3" fill="currentColor" />
      <path d="M9 7H20" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
      <circle cx="5" cy="12" r="1.3" fill="currentColor" />
      <path d="M9 12H20" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
      <circle cx="5" cy="17" r="1.3" fill="currentColor" />
      <path d="M9 17H20" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'lyrics'">
      <!-- Apple Music 风格引号气泡歌词图标 -->
      <path
        d="M5.5 4H18.5C20.16 4 21.5 5.34 21.5 7V15C21.5 16.66 20.16 18 18.5 18H10.6L6.6 21.1C6.06 21.52 5.3 21.13 5.3 20.45V18H5.5C3.84 18 2.5 16.66 2.5 15V7C2.5 5.34 3.84 4 5.5 4Z"
        stroke="currentColor"
        stroke-width="1.85"
        stroke-linejoin="round"
      />
      <path
        d="M9.7 9.6C9.7 11.4 8.9 12.6 7.4 13.3M14.7 9.6C14.7 11.4 13.9 12.6 12.4 13.3"
        stroke="currentColor"
        stroke-width="1.9"
        stroke-linecap="round"
      />
      <circle cx="9.1" cy="9.2" r="1.15" fill="currentColor" />
      <circle cx="14.1" cy="9.2" r="1.15" fill="currentColor" />
    </template>
    <template v-else-if="name === 'eq'">
      <path
        d="M5.5 10.5V13.5M10 6.5V17.5M14.5 9V15M19 7.5V16.5"
        stroke="currentColor"
        stroke-width="2.1"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'chevron-down'">
      <path
        d="M6.5 9.5L12 15L17.5 9.5"
        stroke="currentColor"
        stroke-width="2.2"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'chevron-right'">
      <path
        d="M9.5 6.5L15 12L9.5 17.5"
        stroke="currentColor"
        stroke-width="2.2"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'back'">
      <path
        d="M15 5.5L8.5 12L15 18.5"
        stroke="currentColor"
        stroke-width="2.2"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'more'">
      <circle cx="6.2" cy="12" r="1.75" fill="currentColor" />
      <circle cx="12" cy="12" r="1.75" fill="currentColor" />
      <circle cx="17.8" cy="12" r="1.75" fill="currentColor" />
    </template>
    <template v-else-if="name === 'library'">
      <!-- Apple Music 风格叠层唱片库图标 -->
      <path d="M6.5 3.5H17.5" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
      <path d="M4.8 6.8H19.2" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
      <rect x="3" y="10" width="18" height="11" rx="2.6" stroke="currentColor" stroke-width="1.85" />
      <path d="M10.5 13.1V17.9L14.8 15.5L10.5 13.1Z" fill="currentColor" />
    </template>
    <template v-else-if="name === 'discover'">
      <!-- Apple Music 风格主页/现在就听圆标播放图标 -->
      <circle cx="12" cy="12" r="9" stroke="currentColor" stroke-width="1.9" />
      <path
        d="M10.2 8.7C10.2 8.2 10.8 7.9 11.2 8.15L16.3 11.45C16.7 11.7 16.7 12.3 16.3 12.55L11.2 15.85C10.8 16.1 10.2 15.8 10.2 15.3V8.7Z"
        fill="currentColor"
      />
    </template>
    <template v-else-if="name === 'search'">
      <circle cx="10.8" cy="10.8" r="6.8" stroke="currentColor" stroke-width="2" />
      <path d="M16 16L20.5 20.5" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'settings'">
      <path
        d="M4 7H9M13.5 7H20M4 12H14.5M19 12H20M4 17H6.5M11 17H20"
        stroke="currentColor"
        stroke-width="1.9"
        stroke-linecap="round"
      />
      <circle cx="11.2" cy="7" r="2.1" stroke="currentColor" stroke-width="1.9" />
      <circle cx="16.8" cy="12" r="2.1" stroke="currentColor" stroke-width="1.9" />
      <circle cx="8.8" cy="17" r="2.1" stroke="currentColor" stroke-width="1.9" />
    </template>
    <template v-else-if="name === 'folder'">
      <path
        d="M3 7.2C3 6 3.9 5 5.1 5H9.2L11.3 7.2H18.9C20.1 7.2 21 8.1 21 9.3V17.2C21 18.4 20.1 19.3 18.9 19.3H5.1C3.9 19.3 3 18.4 3 17.2V7.2Z"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'disc'">
      <circle cx="12" cy="12" r="8.6" stroke="currentColor" stroke-width="1.8" />
      <circle cx="12" cy="12" r="2.5" stroke="currentColor" stroke-width="1.8" />
    </template>
    <template v-else-if="name === 'user'">
      <circle cx="12" cy="8.4" r="3.6" stroke="currentColor" stroke-width="1.8" />
      <path
        d="M4.8 19.6C5.8 16.1 8.6 14.3 12 14.3C15.4 14.3 18.2 16.1 19.2 19.6"
        stroke="currentColor"
        stroke-width="1.85"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'music'">
      <path
        d="M9.5 17V6.6L19.5 4.4V14.8"
        stroke="currentColor"
        stroke-width="1.85"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <circle cx="7.2" cy="17.5" r="2.3" fill="currentColor" />
      <circle cx="17.2" cy="15.3" r="2.3" fill="currentColor" />
    </template>
    <template v-else-if="name === 'refresh'">
      <path
        d="M20 11A8 8 0 0 0 6.3 5.3L4 8M4 4V8H8M4 13A8 8 0 0 0 17.7 18.7L20 16M20 20V16H16"
        stroke="currentColor"
        stroke-width="1.9"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'plus'">
      <path d="M12 5V19M5 12H19" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'close'">
      <path d="M6.5 6.5L17.5 17.5M17.5 6.5L6.5 17.5" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'trash'">
      <path
        d="M5 7H19M9 7V5H15V7M8 7L9 19H15L16 7"
        stroke="currentColor"
        stroke-width="1.85"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'heart'">
      <path
        d="M12 20.2C12 20.2 4.2 15.1 4.2 9.4C4.2 6.8 6.2 4.8 8.7 4.8C10.2 4.8 11.4 5.6 12 6.8C12.6 5.6 13.8 4.8 15.3 4.8C17.8 4.8 19.8 6.8 19.8 9.4C19.8 15.1 12 20.2 12 20.2Z"
        fill="currentColor"
      />
    </template>
    <template v-else-if="name === 'undo'">
      <path
        d="M8.5 7L4 11.5L8.5 16"
        stroke="currentColor"
        stroke-width="2"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path
        d="M4.5 11.5H14C17.3 11.5 20 14 20 17.2V18"
        stroke="currentColor"
        stroke-width="2"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'palette'">
      <path
        d="M12 3.5C7.3 3.5 3.5 7.1 3.5 11.6C3.5 16.1 7.3 19.7 12 19.7H13.4C14.7 19.7 15.6 18.7 15.6 17.5C15.6 16.9 15.4 16.4 15 16C14.6 15.6 14.4 15 14.4 14.5C14.4 13.3 15.4 12.4 16.6 12.4H18.1C19.6 12.4 20.5 11.2 20.5 9.8C20.5 6.3 16.7 3.5 12 3.5Z"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linejoin="round"
      />
      <circle cx="8" cy="11.5" r="1.2" fill="currentColor" />
      <circle cx="10.2" cy="7.8" r="1.2" fill="currentColor" />
      <circle cx="14.5" cy="7.8" r="1.2" fill="currentColor" />
    </template>
    <template v-else-if="name === 'sliders'">
      <path d="M5 7H19M5 12H19M5 17H19" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
      <circle cx="9" cy="7" r="2.1" fill="currentColor" />
      <circle cx="15" cy="12" r="2.1" fill="currentColor" />
      <circle cx="10.5" cy="17" r="2.1" fill="currentColor" />
    </template>
    <template v-else-if="name === 'cloud'">
      <path
        d="M7.2 18.2H17.3C19.5 18.2 21 16.6 21 14.6C21 12.7 19.7 11.2 17.9 11C17.4 7.9 14.8 5.8 11.7 5.8C8.3 5.8 5.6 8.4 5.5 11.7C3.9 12.2 3 13.5 3 15.1C3 16.9 4.8 18.2 7.2 18.2Z"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'database'">
      <ellipse cx="12" cy="6.2" rx="7.2" ry="2.7" stroke="currentColor" stroke-width="1.8" />
      <path
        d="M4.8 6.2V17.8C4.8 19.3 8 20.5 12 20.5C16 20.5 19.2 19.3 19.2 17.8V6.2"
        stroke="currentColor"
        stroke-width="1.8"
      />
      <path
        d="M4.8 12C4.8 13.5 8 14.7 12 14.7C16 14.7 19.2 13.5 19.2 12"
        stroke="currentColor"
        stroke-width="1.8"
      />
    </template>
    <template v-else-if="name === 'info'">
      <circle cx="12" cy="12" r="8.8" stroke="currentColor" stroke-width="1.8" />
      <path d="M12 11V16.2" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
      <circle cx="12" cy="7.9" r="1.2" fill="currentColor" />
    </template>
    <template v-else-if="name === 'heart-outline'">
      <path
        d="M12 19.6C12 19.6 4.4 14.7 4.4 9.2C4.4 6.7 6.3 4.9 8.7 4.9C10.2 4.9 11.4 5.7 12 6.9C12.6 5.7 13.8 4.9 15.3 4.9C17.7 4.9 19.6 6.7 19.6 9.2C19.6 14.7 12 19.6 12 19.6Z"
        stroke="currentColor"
        stroke-width="1.85"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'download'">
      <path d="M12 4.5V14.5M8 10.8L12 14.8L16 10.8" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" />
      <path d="M5 18.5H19" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'chart'">
      <path d="M6 19V12M12 19V5.5M18 19V9" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'history'">
      <path
        d="M5 12A7 7 0 1 1 7.2 17.1M5 12V7.8M5 12H9"
        stroke="currentColor"
        stroke-width="1.85"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <path d="M12 8.2V12.2L14.8 14" stroke="currentColor" stroke-width="1.85" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'folder-plus'">
      <path
        d="M3.5 7.5C3.5 6.4 4.4 5.5 5.5 5.5H9.4L11.2 7.5H18.5C19.6 7.5 20.5 8.4 20.5 9.5V17.5C20.5 18.6 19.6 19.5 18.5 19.5H5.5C4.4 19.5 3.5 18.6 3.5 17.5V7.5Z"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linejoin="round"
      />
      <path d="M12 11V16M9.5 13.5H14.5" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
    </template>
  </svg>
</template>

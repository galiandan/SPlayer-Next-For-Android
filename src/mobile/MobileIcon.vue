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
  | "back"
  | "more"
  | "folder"
  | "disc"
  | "user"
  | "music"
  | "refresh"
  | "plus"
  | "close"
  | "trash";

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
      <path d="M7.5 5.2L19 12L7.5 18.8V5.2Z" fill="currentColor" />
    </template>
    <template v-else-if="name === 'pause'">
      <rect x="6.5" y="5" width="4" height="14" rx="1.4" fill="currentColor" />
      <rect x="13.5" y="5" width="4" height="14" rx="1.4" fill="currentColor" />
    </template>
    <template v-else-if="name === 'next'">
      <path d="M5.5 6.2L14.5 12L5.5 17.8V6.2Z" fill="currentColor" />
      <rect x="16.2" y="6" width="2.5" height="12" rx="1.1" fill="currentColor" />
    </template>
    <template v-else-if="name === 'prev'">
      <path d="M18.5 6.2L9.5 12L18.5 17.8V6.2Z" fill="currentColor" />
      <rect x="5.3" y="6" width="2.5" height="12" rx="1.1" fill="currentColor" />
    </template>
    <template v-else-if="name === 'shuffle'">
      <path
        d="M16 4H20V8M4 20L20 4M20 16V20H16M15 15L20 20M4 4L9 9"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'repeat' || name === 'repeat-one'">
      <path
        d="M17 2L21 6L17 10M3 11V10C3 7.79 4.79 6 7 6H21M7 22L3 18L7 14M21 13V14C21 16.21 19.21 18 17 18H3"
        stroke="currentColor"
        stroke-width="1.8"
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
      <path
        d="M4 7H20M4 12H15M4 17H11M16 14V20M19 16L16 14M16 20A1.5 1.5 0 1 1 14.5 18.5"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'lyrics'">
      <rect
        x="4"
        y="4"
        width="16"
        height="16"
        rx="4"
        stroke="currentColor"
        stroke-width="1.7"
      />
      <path
        d="M8 9H16M8 12.5H14M8 16H11.5"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'eq'">
      <path
        d="M5 10V14M9.5 6V18M14.5 9V15M19 7V17"
        stroke="currentColor"
        stroke-width="2"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'chevron-down'">
      <path
        d="M6 9L12 15L18 9"
        stroke="currentColor"
        stroke-width="2"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'back'">
      <path
        d="M15 6L9 12L15 18"
        stroke="currentColor"
        stroke-width="2"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'more'">
      <circle cx="6" cy="12" r="1.6" fill="currentColor" />
      <circle cx="12" cy="12" r="1.6" fill="currentColor" />
      <circle cx="18" cy="12" r="1.6" fill="currentColor" />
    </template>
    <template v-else-if="name === 'library'">
      <path
        d="M4 6V19C4 20.1 4.9 21 6 21H19M9 17V6L19 4V15"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <circle cx="7.5" cy="17" r="1.8" fill="currentColor" />
      <circle cx="17.5" cy="15" r="1.8" fill="currentColor" />
    </template>
    <template v-else-if="name === 'discover'">
      <circle cx="12" cy="12" r="8.5" stroke="currentColor" stroke-width="1.8" />
      <path
        d="M15.6 8.4L13.5 13.5L8.4 15.6L10.5 10.5L15.6 8.4Z"
        stroke="currentColor"
        stroke-width="1.6"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'search'">
      <circle cx="11" cy="11" r="6.5" stroke="currentColor" stroke-width="1.9" />
      <path d="M16 16L20 20" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'settings'">
      <path
        d="M4 7H10M14 7H20M4 12H15M19 12H20M4 17H7M11 17H20"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
      />
      <circle cx="12" cy="7" r="2" stroke="currentColor" stroke-width="1.8" />
      <circle cx="17" cy="12" r="2" stroke="currentColor" stroke-width="1.8" />
      <circle cx="9" cy="17" r="2" stroke="currentColor" stroke-width="1.8" />
    </template>
    <template v-else-if="name === 'folder'">
      <path
        d="M3 7C3 5.9 3.9 5 5 5H9L11 7H19C20.1 7 21 7.9 21 9V17C21 18.1 20.1 19 19 19H5C3.9 19 3 18.1 3 17V7Z"
        stroke="currentColor"
        stroke-width="1.7"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'disc'">
      <circle cx="12" cy="12" r="8.5" stroke="currentColor" stroke-width="1.8" />
      <circle cx="12" cy="12" r="2.5" stroke="currentColor" stroke-width="1.7" />
    </template>
    <template v-else-if="name === 'user'">
      <circle cx="12" cy="8.5" r="3.5" stroke="currentColor" stroke-width="1.8" />
      <path
        d="M5 19.5C5.9 16.2 8.7 14.5 12 14.5C15.3 14.5 18.1 16.2 19 19.5"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
      />
    </template>
    <template v-else-if="name === 'music'">
      <path
        d="M9 17V6L19 4V15"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
      <circle cx="7" cy="17.5" r="2.2" fill="currentColor" />
      <circle cx="17" cy="15.5" r="2.2" fill="currentColor" />
    </template>
    <template v-else-if="name === 'refresh'">
      <path
        d="M20 11A8 8 0 0 0 6.3 5.3L4 8M4 4V8H8M4 13A8 8 0 0 0 17.7 18.7L20 16M20 20V16H16"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
    <template v-else-if="name === 'plus'">
      <path d="M12 5V19M5 12H19" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'close'">
      <path d="M6 6L18 18M18 6L6 18" stroke="currentColor" stroke-width="2" stroke-linecap="round" />
    </template>
    <template v-else-if="name === 'trash'">
      <path
        d="M5 7H19M9 7V5H15V7M8 7L9 19H15L16 7"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </template>
  </svg>
</template>

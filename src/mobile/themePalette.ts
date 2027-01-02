/**
 * Namida 风格动态封面色板引擎
 * 参考 Namida 深色模式：暖灰炭底色 + 低饱和封面色调染色 + 45% 混色图标
 */

export interface MobilePalette {
  id: string;
  hue: number;
  bg: string;
  surfaceSolid: string;
  surfaceLowest: string;
  surfaceLow: string;
  surface: string;
  surfaceHigh: string;
  surfaceHighest: string;
  primary: string;
  primaryStrong: string;
  primaryContainer: string;
  onPrimary: string;
  onPrimaryContainer: string;
  secondary: string;
  secondaryContainer: string;
  onSurface: string;
  onSurfaceVariant: string;
  onSurfaceMuted: string;
  iconTint: string;
  outline: string;
  outlineSoft: string;
  glow1: string;
  glow2: string;
  miniBg: string;
  miniPlayBg: string;
  tabBg: string;
}

/** Namida 默认暖灰粉棕主色相 */
const DEFAULT_HUE = 352;

/** 精选低饱和耐看色相池（远程封面 CORS 受限时按曲目稳定映射） */
const CURATED_HUES = [352, 22, 196, 224, 158, 286, 40, 174];

const MAX_CACHE_SIZE = 48;
const hueCache = new Map<string, number>();

const clamp = (n: number, min: number, max: number): number => Math.min(max, Math.max(min, n));

const rgbToHsl = (r: number, g: number, b: number): [number, number, number] => {
  const rn = r / 255;
  const gn = g / 255;
  const bn = b / 255;
  const max = Math.max(rn, gn, bn);
  const min = Math.min(rn, gn, bn);
  const l = (max + min) / 2;
  if (max === min) return [0, 0, l];
  const d = max - min;
  const s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
  let h = 0;
  if (max === rn) h = (gn - bn) / d + (gn < bn ? 6 : 0);
  else if (max === gn) h = (bn - rn) / d + 2;
  else h = (rn - gn) / d + 4;
  return [h * 60, s, l];
};

const hashSeed = (input: string): number => {
  let h = 2166136261;
  for (let i = 0; i < input.length; i += 1) {
    h ^= input.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return Math.abs(h);
};

const setCachedHue = (key: string, hue: number): void => {
  if (hueCache.has(key)) hueCache.delete(key);
  hueCache.set(key, hue);
  if (hueCache.size > MAX_CACHE_SIZE) {
    const oldest = hueCache.keys().next().value;
    if (oldest !== undefined) hueCache.delete(oldest);
  }
};

/**
 * 基于色相生成 Namida 暖炭低饱和深色色板
 * @param hue - 主色相角（0–360）
 * @param amoled - 是否启用 AMOLED 纯黑底色
 * @returns 可直接映射为 CSS 变量的色板对象
 */
export const buildPaletteFromHue = (hue: number, amoled = false): MobilePalette => {
  const h = ((Math.round(hue) % 360) + 360) % 360;
  const h2 = (h + 24) % 360;

  if (amoled) {
    return {
      id: `amoled-${h}`,
      hue: h,
      bg: "#000000",
      surfaceSolid: "#000000",
      surfaceLowest: "#040404",
      surfaceLow: `hsla(${h} 14% 9% / 0.96)`,
      surface: `hsla(${h} 14% 12% / 0.96)`,
      surfaceHigh: `hsla(${h} 16% 16% / 0.96)`,
      surfaceHighest: `hsla(${h} 16% 21% / 0.96)`,
      primary: `hsl(${h} 48% 78%)`,
      primaryStrong: `hsl(${h} 44% 66%)`,
      primaryContainer: `hsla(${h} 32% 38% / 0.34)`,
      onPrimary: `hsl(${h} 30% 10%)`,
      onPrimaryContainer: `hsl(${h} 42% 88%)`,
      secondary: `hsl(${h2} 28% 76%)`,
      secondaryContainer: `hsla(${h2} 22% 28% / 0.36)`,
      onSurface: "#f0ecec",
      onSurfaceVariant: `hsla(${h} 12% 86% / 0.68)`,
      onSurfaceMuted: `hsla(${h} 10% 80% / 0.45)`,
      iconTint: `hsl(${h} 24% 82%)`,
      outline: `rgba(255, 255, 255, 0.1)`,
      outlineSoft: `rgba(255, 255, 255, 0.06)`,
      glow1: `hsla(${h} 40% 42% / 0.18)`,
      glow2: `hsla(${h2} 30% 34% / 0.1)`,
      miniBg: `hsla(${h} 18% 11% / 0.92)`,
      miniPlayBg: `hsla(${h} 36% 62% / 0.24)`,
      tabBg: "rgba(5, 5, 5, 0.96)",
    };
  }

  return {
    id: `namida-${h}`,
    hue: h,
    // Namida 标志性深暖灰炭底色（#141112 附近，仅极微弱染上封面色相）
    bg: `hsl(${h} 12% 7.2%)`,
    surfaceSolid: `hsl(${h} 12% 7.2%)`,
    surfaceLowest: `hsl(${h} 13% 5.5%)`,
    surfaceLow: `hsla(${h} 14% 14% / 0.72)`,
    surface: `hsl(${h} 13% 11.8%)`,
    surfaceHigh: `hsla(${h} 14% 20% / 0.72)`,
    surfaceHighest: `hsl(${h} 14% 22%)`,
    primary: `hsl(${h} 46% 77%)`,
    primaryStrong: `hsl(${h} 42% 65%)`,
    primaryContainer: `hsla(${h} 34% 48% / 0.26)`,
    onPrimary: `hsl(${h} 30% 10%)`,
    onPrimaryContainer: `hsl(${h} 46% 90%)`,
    secondary: `hsl(${h2} 26% 76%)`,
    secondaryContainer: `hsla(${h2} 22% 38% / 0.28)`,
    onSurface: `hsl(${h} 12% 93%)`,
    onSurfaceVariant: `hsla(${h} 10% 84% / 0.66)`,
    onSurfaceMuted: `hsla(${h} 9% 78% / 0.44)`,
    // 对齐 Namida defaultIcon：主色约 45% 混入前景色，柔和耐看
    iconTint: `hsl(${h} 24% 81%)`,
    outline: `rgba(255, 255, 255, 0.1)`,
    outlineSoft: `rgba(255, 255, 255, 0.06)`,
    glow1: `hsla(${h} 36% 42% / 0.2)`,
    glow2: `hsla(${h2} 26% 32% / 0.11)`,
    miniBg: `hsla(${h} 18% 15% / 0.88)`,
    miniPlayBg: `hsla(${h} 36% 64% / 0.26)`,
    tabBg: `hsla(${h} 14% 7.8% / 0.94)`,
  };
};

/** 默认未播放时的 Namida 暖棕灰玫瑰深色色板 */
export const getDefaultPalette = (amoled = false): MobilePalette =>
  buildPaletteFromHue(DEFAULT_HUE, amoled);

export const getFallbackHue = (seed: string): number => {
  if (!seed.trim()) return DEFAULT_HUE;
  return CURATED_HUES[hashSeed(seed) % CURATED_HUES.length];
};

export const paletteToCssVars = (palette: MobilePalette): Record<string, string> => ({
  "--md-bg": palette.bg,
  "--md-surface-solid": palette.surfaceSolid,
  "--md-surface-lowest": palette.surfaceLowest,
  "--md-surface-low": palette.surfaceLow,
  "--md-surface": palette.surface,
  "--md-surface-high": palette.surfaceHigh,
  "--md-surface-highest": palette.surfaceHighest,
  "--md-primary": palette.primary,
  "--md-primary-strong": palette.primaryStrong,
  "--md-primary-container": palette.primaryContainer,
  "--md-on-primary": palette.onPrimary,
  "--md-on-primary-container": palette.onPrimaryContainer,
  "--md-secondary": palette.secondary,
  "--md-secondary-container": palette.secondaryContainer,
  "--md-on-surface": palette.onSurface,
  "--md-on-surface-variant": palette.onSurfaceVariant,
  "--md-on-surface-muted": palette.onSurfaceMuted,
  "--nm-icon": palette.iconTint,
  "--md-outline": palette.outline,
  "--nm-border-soft": palette.outlineSoft,
  "--nm-glow-1": palette.glow1,
  "--nm-glow-2": palette.glow2,
  "--nm-mini-bg": palette.miniBg,
  "--nm-mini-play-bg": palette.miniPlayBg,
  "--nm-tab-bg": palette.tabBg,
  "--am-bg": palette.surfaceSolid,
  "--am-surface": palette.surface,
  "--am-surface-2": palette.surfaceHighest,
  "--am-red": palette.primary,
  "--am-red-tint": palette.primaryContainer,
  "--am-sep": palette.outlineSoft,
  "--am-label": palette.onSurface,
  "--am-label-2": palette.onSurfaceVariant,
  "--am-label-3": palette.onSurfaceMuted,
});

/**
 * 通过 28×28 离屏 canvas 提取封面主导色相，CORS 受限时自动回退到稳定色相
 * @param coverUrl - 封面图片地址
 * @param fallbackSeed - 无法读像素时的哈希种子
 * @returns 提取出的色相角（0–360）
 */
export const extractCoverHue = async (coverUrl: string, fallbackSeed: string): Promise<number> => {
  const url = coverUrl.trim();
  if (!url) return getFallbackHue(fallbackSeed);
  const cached = hueCache.get(url);
  if (cached !== undefined) return cached;

  const fallback = getFallbackHue(fallbackSeed || url);

  try {
    const img = new Image();
    img.crossOrigin = "anonymous";
    img.decoding = "async";

    await new Promise<void>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("timeout")), 3000);
      img.onload = () => {
        clearTimeout(timer);
        resolve();
      };
      img.onerror = () => {
        clearTimeout(timer);
        reject(new Error("load-error"));
      };
      img.src = url;
    });

    const size = 28;
    const canvas = document.createElement("canvas");
    canvas.width = size;
    canvas.height = size;
    const ctx = canvas.getContext("2d", { willReadFrequently: true });
    if (!ctx) return fallback;

    ctx.drawImage(img, 0, 0, size, size);
    const data = ctx.getImageData(0, 0, size, size).data;

    const bins = new Float32Array(24);
    for (let i = 0; i < data.length; i += 4) {
      const a = data[i + 3];
      if (a < 180) continue;
      const [h, s, l] = rgbToHsl(data[i], data[i + 1], data[i + 2]);
      if (l < 0.08 || l > 0.92 || s < 0.14) continue;
      const weight = s * (1 - Math.abs(l - 0.5) * 1.45);
      const bin = clamp(Math.floor(h / 15), 0, 23);
      bins[bin] += weight;
    }

    let bestBin = -1;
    let bestScore = 0;
    for (let b = 0; b < 24; b += 1) {
      if (bins[b] > bestScore) {
        bestScore = bins[b];
        bestBin = b;
      }
    }

    if (bestBin === -1 || bestScore < 0.5) {
      setCachedHue(url, fallback);
      return fallback;
    }

    const hue = bestBin * 15 + 7.5;
    setCachedHue(url, hue);
    return hue;
  } catch {
    setCachedHue(url, fallback);
    return fallback;
  }
};

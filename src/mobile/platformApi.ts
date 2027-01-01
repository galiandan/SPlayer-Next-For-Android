import { getAndroidBridge, nativeHttp, type MobileQueueItem } from "./androidBridge";

export type OnlinePlatform = "ncm" | "qm" | "kg";

export interface OnlinePlaylist {
  id: string;
  platform: OnlinePlatform;
  name: string;
  coverUrl: string;
  playCount: number;
  trackCount: number;
}

export interface OnlineLyricResult {
  format: string;
  label: string;
  content: string;
  trans?: string;
  roma?: string;
}

export interface NcmProfile {
  userId: number;
  nickname: string;
  avatarUrl: string;
  vipType: number;
}

export interface NcmUserPlaylist extends OnlinePlaylist {
  creatorId: number;
  subscribed: boolean;
}

export interface LyricCandidate {
  id: string;
  source: OnlinePlatform;
  title: string;
  artist: string;
  album: string;
  duration: number;
  item: MobileQueueItem;
}

const secureUrl = (url?: string): string => (url ? url.replace(/^http:\/\//i, "https://") : "");

const decodeHtml = (str?: string): string => {
  if (!str) return "";
  return str
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#0?39;/g, "'");
};

const safeJson = <T>(raw?: string): T | null => {
  if (!raw) return null;
  try {
    return JSON.parse(raw) as T;
  } catch {
    return null;
  }
};

/** NCM 推荐歌单（免登录） */
export const fetchNcmPlaylists = async (limit = 18): Promise<OnlinePlaylist[]> => {
  const res = await nativeHttp(
    `https://music.163.com/api/personalized/playlist?limit=${limit}`,
    {
      headers: {
        Referer: "https://music.163.com/",
      },
    },
  );
  const data = safeJson<{
    result?: Array<{
      id: number;
      name: string;
      picUrl?: string;
      playCount?: number;
      trackCount?: number;
    }>;
  }>(res.body);
  return (data?.result ?? []).map((p) => ({
    id: String(p.id),
    platform: "ncm",
    name: p.name,
    coverUrl: secureUrl(p.picUrl ? `${p.picUrl}?param=300y300` : ""),
    playCount: p.playCount ?? 0,
    trackCount: p.trackCount ?? 0,
  }));
};

interface RawNcmSong {
  id: number;
  name?: string;
  dt?: number;
  duration?: number;
  ar?: Array<{ name?: string }>;
  artists?: Array<{ name?: string }>;
  al?: { name?: string; picUrl?: string };
  album?: { name?: string; picUrl?: string };
}

/** 统一映射 NCM 单曲字段，兼容新版（ar/al/dt）与旧版（artists/album/duration）响应 */
const mapNcmSong = (t: RawNcmSong): MobileQueueItem => {
  const artistList = t.ar ?? t.artists ?? [];
  const albumObj = t.al ?? t.album;
  const durationMs = t.dt ?? t.duration ?? 0;
  return {
    id: `ncm:${t.id}`,
    source: "ncm",
    title: t.name?.trim() || "未知曲目",
    artist: artistList
      .map((a) => a.name)
      .filter(Boolean)
      .join(" / "),
    album: albumObj?.name ?? "",
    duration: durationMs / 1000,
    path: "",
    coverUrl: secureUrl(albumObj?.picUrl ? `${albumObj.picUrl}?param=400y400` : ""),
    songId: String(t.id),
  };
};

/** NCM 歌单详情 */
export const fetchNcmPlaylistTracks = async (playlistId: string): Promise<MobileQueueItem[]> => {
  const res = await nativeHttp(
    `https://music.163.com/api/v6/playlist/detail?id=${encodeURIComponent(playlistId)}&n=100`,
    {
      headers: {
        Referer: "https://music.163.com/",
      },
    },
  );
  const data = safeJson<{
    playlist?: {
      tracks?: RawNcmSong[];
    };
  }>(res.body);

  return (data?.playlist?.tracks ?? []).map(mapNcmSong);
};

/** NCM 单曲搜索 */
export const searchNcm = async (keyword: string, limit = 25): Promise<MobileQueueItem[]> => {
  const url = `https://music.163.com/api/cloudsearch/pc?s=${encodeURIComponent(keyword)}&type=1&limit=${limit}&offset=0`;
  const res = await nativeHttp(url, {
    headers: { Referer: "https://music.163.com/" },
  });
  const data = safeJson<{
    result?: {
      songs?: RawNcmSong[];
    };
  }>(res.body);
  return (data?.result?.songs ?? []).map(mapNcmSong);
};

/** QM 单曲搜索（复用移动端免签名 SearchCgiService 接口） */
export const searchQm = async (keyword: string, limit = 25): Promise<MobileQueueItem[]> => {
  const group = BigInt(Math.floor(Math.random() * 20) + 1);
  const random = BigInt(Math.floor(Math.random() * 4194305));
  const todayMs = BigInt(Date.now() % 86400000);
  const searchId = String(group * 18014398509481984n + random * 4294967296n + todayMs);

  const body = JSON.stringify({
    comm: {
      tmeAppID: "qqmusiclight",
      cv: "1003006",
      v: "1003006",
      format: "json",
    },
    req_0: {
      module: "music.search.SearchCgiService",
      method: "DoSearchForQQMusicLite",
      param: {
        search_id: searchId,
        remoteplace: "search.android.keyboard",
        query: keyword,
        page_num: 1,
        num_per_page: limit,
        search_type: 0,
        highlight: 0,
        nqc_flag: 0,
        page_id: 1,
        grp: 1,
      },
    },
  });

  const res = await nativeHttp("https://u.y.qq.com/cgi-bin/musicu.fcg", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Referer: "https://y.qq.com/",
      Origin: "https://y.qq.com",
    },
    body,
  });

  const data = safeJson<{
    req_0?: {
      data?: {
        body?: {
          item_song?: Array<{
            id?: number;
            mid?: string;
            name?: string;
            interval?: number;
            singer?: Array<{ name?: string }>;
            album?: { name?: string; mid?: string };
          }>;
        };
      };
    };
  }>(res.body);

  return (data?.req_0?.data?.body?.item_song ?? [])
    .filter((s) => !!s.mid)
    .map((s) => ({
      id: `qm:${s.mid}`,
      source: "qm",
      title: s.name || "未知曲目",
      artist: (s.singer ?? [])
        .map((a) => a.name)
        .filter(Boolean)
        .join(" / "),
      album: s.album?.name ?? "",
      duration: s.interval ?? 0,
      path: "",
      coverUrl: s.album?.mid
        ? `https://y.gtimg.cn/music/photo_new/T002R300x300M000${s.album.mid}.jpg`
        : "",
      songId: String(s.id ?? ""),
      songMid: s.mid ?? "",
    }));
};

/** KG 单曲搜索（复用 mobilecdn 免签名接口） */
export const searchKg = async (keyword: string, limit = 25): Promise<MobileQueueItem[]> => {
  const url = `http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=${encodeURIComponent(keyword)}&page=1&pagesize=${limit}&showtype=1`;
  const res = await nativeHttp(url);
  const data = safeJson<{
    data?: {
      info?: Array<{
        hash?: string;
        songname?: string;
        singername?: string;
        album_name?: string;
        duration?: number;
        trans_param?: { union_cover?: string };
      }>;
    };
  }>(res.body);

  return (data?.data?.info ?? [])
    .filter((s) => !!s.hash)
    .map((s) => ({
      id: `kg:${s.hash}`,
      source: "kg",
      title: decodeHtml(s.songname) || "未知曲目",
      artist: decodeHtml(s.singername) || "未知歌手",
      album: decodeHtml(s.album_name),
      duration: s.duration ?? 0,
      path: "",
      coverUrl: secureUrl((s.trans_param?.union_cover ?? "").replace(/\{size\}/g, "300")),
      songHash: s.hash ?? "",
    }));
};

/** 统一搜索入口 */
export const searchOnline = async (
  keyword: string,
  platform: "all" | OnlinePlatform,
): Promise<MobileQueueItem[]> => {
  const kw = keyword.trim();
  if (!kw) return [];
  if (platform === "ncm") return searchNcm(kw);
  if (platform === "qm") return searchQm(kw);
  if (platform === "kg") return searchKg(kw);
  const [ncm, qm, kg] = await Promise.all([
    searchNcm(kw, 12).catch(() => []),
    searchQm(kw, 12).catch(() => []),
    searchKg(kw, 12).catch(() => []),
  ]);
  // 交错合并三平台结果，避免单个平台刷屏
  const merged: MobileQueueItem[] = [];
  const maxLen = Math.max(ncm.length, qm.length, kg.length);
  for (let i = 0; i < maxLen; i++) {
    if (ncm[i]) merged.push(ncm[i]);
    if (qm[i]) merged.push(qm[i]);
    if (kg[i]) merged.push(kg[i]);
  }
  return merged;
};

/** 获取 NCM 逐字歌词（YRC 优先，回退 LRC） */
const fetchNcmLyric = async (songId: string): Promise<OnlineLyricResult | null> => {
  if (!songId) return null;
  const url = `https://music.163.com/api/song/lyric/v1?id=${encodeURIComponent(songId)}&cp=false&tv=0&lv=0&rv=0&kv=0&yv=0&ytv=0&yrv=0`;
  const res = await nativeHttp(url, { headers: { Referer: "https://music.163.com/" } });
  const data = safeJson<{
    yrc?: { lyric?: string };
    lrc?: { lyric?: string };
    tlyric?: { lyric?: string };
    romalrc?: { lyric?: string };
  }>(res.body);
  if (!data) return null;
  if (data.yrc?.lyric?.trim()) {
    return {
      format: "yrc",
      label: "NCM YRC",
      content: data.yrc.lyric,
      trans: data.tlyric?.lyric,
      roma: data.romalrc?.lyric,
    };
  }
  if (data.lrc?.lyric?.trim()) {
    return {
      format: "lrc",
      label: "NCM LRC",
      content: data.lrc.lyric,
      trans: data.tlyric?.lyric,
      roma: data.romalrc?.lyric,
    };
  }
  return null;
};

const toBase64Utf8 = (text: string): string => {
  const bytes = new TextEncoder().encode(text);
  let binary = "";
  for (const b of bytes) binary += String.fromCharCode(b);
  return btoa(binary);
};

/** 获取 QM 逐字歌词（QRC 优先，回退 LRC） */
const fetchQmLyric = async (item: MobileQueueItem): Promise<OnlineLyricResult | null> => {
  const bridge = getAndroidBridge();
  const idNum = Number(item.songId);
  if (!bridge || !Number.isFinite(idNum) || idNum <= 0) return null;

  const body = JSON.stringify({
    comm: { ct: 19, cv: 2111, format: "json" },
    req_0: {
      module: "music.musichallSong.PlayLyricInfo",
      method: "GetPlayLyricInfo",
      param: {
        albumName: toBase64Utf8(item.album || ""),
        crypt: 1,
        ct: 19,
        cv: 2111,
        interval: Math.round(item.duration || 0),
        lrc_t: 0,
        qrc: 1,
        qrc_t: 0,
        roma: 1,
        roma_t: 0,
        singerName: toBase64Utf8(item.artist || ""),
        songID: idNum,
        songName: toBase64Utf8(item.title || ""),
        trans: 1,
        trans_t: 0,
        type: 0,
      },
    },
  });

  const res = await nativeHttp("https://u.y.qq.com/cgi-bin/musicu.fcg", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Referer: "https://y.qq.com/",
      Origin: "https://y.qq.com",
    },
    body,
  });
  const data = safeJson<{
    req_0?: { data?: { lyric?: string; qrc_t?: number; trans?: string; roma?: string } };
  }>(res.body)?.req_0?.data;
  if (!data?.lyric) return null;

  const main = bridge.decryptQrc(data.lyric);
  if (!main) return null;
  const trans = data.trans ? bridge.decryptQrc(data.trans) : undefined;
  const roma = data.roma ? bridge.decryptQrc(data.roma) : undefined;
  const isQrc = (data.qrc_t ?? 0) !== 0 && main.includes("<Lyric_1");
  return {
    format: isQrc ? "qrc" : "lrc",
    label: isQrc ? "QM QRC" : "QM LRC",
    content: main,
    trans,
    roma,
  };
};

/** 获取 KG 逐字歌词（KRC 优先，回退 LRC） */
const fetchKgLyric = async (item: MobileQueueItem): Promise<OnlineLyricResult | null> => {
  const bridge = getAndroidBridge();
  if (!item.songHash || !bridge) return null;
  const headers = {
    "KG-RC": "1",
    "KG-THash": "expand_search_manager.cpp:852736169:451",
    "User-Agent": "KuGou2012-9020-ExpandSearchManager",
  };
  const durationMs = Math.round((item.duration || 0) * 1000);
  const searchUrl =
    `http://lyrics.kugou.com/search?ver=1&man=yes&client=pc&lrctxt=1` +
    `&keyword=${encodeURIComponent(item.title || "")}` +
    `&hash=${encodeURIComponent(item.songHash)}` +
    `&timelength=${durationMs}`;
  const sRes = await nativeHttp(searchUrl, { headers });
  const sData = safeJson<{
    candidates?: Array<{ id: string; accesskey: string; krctype?: number; contenttype?: number }>;
  }>(sRes.body);
  const cand = sData?.candidates?.[0];
  if (!cand) return null;

  const fmt = cand.krctype === 1 && cand.contenttype !== 1 ? "krc" : "lrc";
  const dlUrl =
    `http://lyrics.kugou.com/download?ver=1&client=pc&charset=utf8` +
    `&id=${encodeURIComponent(cand.id)}&accesskey=${encodeURIComponent(cand.accesskey)}&fmt=${fmt}`;
  const dRes = await nativeHttp(dlUrl, { headers });
  const dData = safeJson<{ fmt?: string; content?: string }>(dRes.body);
  if (!dData?.content) return null;

  if (dData.fmt === "krc") {
    const content = bridge.decryptKrc(dData.content);
    if (content) return { format: "krc", label: "KG KRC", content };
  }
  try {
    const bin = atob(dData.content);
    const bytes = Uint8Array.from(bin, (c) => c.charCodeAt(0));
    const text = new TextDecoder("utf-8").decode(bytes);
    if (text.trim()) return { format: "lrc", label: "KG LRC", content: text };
  } catch {
    // 忽略解码失败
  }
  return null;
};

/** 根据当前队列项拉取对应平台的在线逐字歌词 */
export const fetchOnlineLyric = async (item: MobileQueueItem): Promise<OnlineLyricResult | null> => {
  if (item.source === "ncm") return fetchNcmLyric(item.songId || "");
  if (item.source === "qm") return fetchQmLyric(item);
  if (item.source === "kg") return fetchKgLyric(item);
  return null;
};

/**
 * 为本地/任意曲目自动在线匹配最佳逐字歌词（支持按偏好平台过滤或自动择优）
 */
export const matchBestOnlineLyric = async (
  title: string,
  artist: string,
  _durationSec: number,
  preference: "auto" | OnlinePlatform | "self" = "auto",
): Promise<OnlineLyricResult | null> => {
  if (preference === "self") return null;
  const kw = [title, artist === "未知歌手" ? "" : artist].filter(Boolean).join(" ").trim();
  if (!kw) return null;

  const platforms: OnlinePlatform[] =
    preference === "auto" ? ["ncm", "qm", "kg"] : [preference];
  const tasks = platforms.map(async (plat) => {
    if (plat === "ncm") {
      const list = await searchNcm(kw, 3).catch(() => []);
      return list[0] ? fetchNcmLyric(list[0].songId || "").catch(() => null) : null;
    }
    if (plat === "qm") {
      const list = await searchQm(kw, 3).catch(() => []);
      return list[0] ? fetchQmLyric(list[0]).catch(() => null) : null;
    }
    const list = await searchKg(kw, 3).catch(() => []);
    return list[0] ? fetchKgLyric(list[0]).catch(() => null) : null;
  });

  const results = (await Promise.all(tasks)).filter((r): r is OnlineLyricResult => !!r);
  if (results.length === 0) return null;

  const score = (r: OnlineLyricResult) =>
    r.format === "yrc" || r.format === "qrc" || r.format === "krc" ? 2 : 1;
  results.sort((a, b) => score(b) - score(a));
  return results[0];
};

/** 检索三平台歌词候选列表（供用户手动选择与回滚） */
export const searchLyricCandidates = async (keyword: string): Promise<LyricCandidate[]> => {
  const kw = keyword.trim();
  if (!kw) return [];
  const [ncm, qm, kg] = await Promise.all([
    searchNcm(kw, 5).catch(() => []),
    searchQm(kw, 5).catch(() => []),
    searchKg(kw, 5).catch(() => []),
  ]);
  const toCand = (item: MobileQueueItem, source: OnlinePlatform): LyricCandidate => ({
    id: item.id,
    source,
    title: item.title,
    artist: item.artist,
    album: item.album,
    duration: item.duration,
    item,
  });
  const merged: LyricCandidate[] = [];
  const maxLen = Math.max(ncm.length, qm.length, kg.length);
  for (let i = 0; i < maxLen; i++) {
    if (ncm[i]) merged.push(toCand(ncm[i], "ncm"));
    if (qm[i]) merged.push(toCand(qm[i], "qm"));
    if (kg[i]) merged.push(toCand(kg[i], "kg"));
  }
  return merged;
};

/** 获取当前已登录的 NCM 账号信息 */
export const fetchNcmAccount = async (): Promise<NcmProfile | null> => {
  const res = await nativeHttp("https://music.163.com/api/nuser/account/get", {
    headers: { Referer: "https://music.163.com/" },
  });
  const data = safeJson<{
    code?: number;
    account?: { id?: number; vipType?: number } | null;
    profile?: { userId?: number; nickname?: string; avatarUrl?: string; vipType?: number } | null;
  }>(res.body);
  const profile = data?.profile;
  if (!profile?.userId) return null;
  return {
    userId: profile.userId,
    nickname: profile.nickname || "NCM 用户",
    avatarUrl: secureUrl(profile.avatarUrl ? `${profile.avatarUrl}?param=200y200` : ""),
    vipType: profile.vipType ?? data?.account?.vipType ?? 0,
  };
};

/** 获取 NCM 用户歌单（含我喜欢的音乐、自建与收藏歌单） */
export const fetchNcmUserPlaylists = async (uid: number): Promise<NcmUserPlaylist[]> => {
  if (!uid) return [];
  const res = await nativeHttp(
    `https://music.163.com/api/user/playlist?uid=${uid}&limit=50&offset=0`,
    { headers: { Referer: "https://music.163.com/" } },
  );
  const data = safeJson<{
    playlist?: Array<{
      id: number;
      name: string;
      coverImgUrl?: string;
      playCount?: number;
      trackCount?: number;
      userId?: number;
      subscribed?: boolean;
      creator?: { userId?: number };
    }>;
  }>(res.body);
  return (data?.playlist ?? []).map((p) => ({
    id: String(p.id),
    platform: "ncm",
    name: p.name,
    coverUrl: secureUrl(p.coverImgUrl ? `${p.coverImgUrl}?param=300y300` : ""),
    playCount: p.playCount ?? 0,
    trackCount: p.trackCount ?? 0,
    creatorId: p.creator?.userId ?? p.userId ?? 0,
    subscribed: Boolean(p.subscribed),
  }));
};

/** 获取 NCM 每日推荐歌曲（需登录） */
export const fetchNcmDailySongs = async (): Promise<MobileQueueItem[]> => {
  const res = await nativeHttp("https://music.163.com/api/v3/discovery/recommend/songs", {
    headers: { Referer: "https://music.163.com/" },
  });
  const data = safeJson<{
    data?: {
      dailySongs?: RawNcmSong[];
    };
  }>(res.body);
  return (data?.data?.dailySongs ?? []).map(mapNcmSong);
};

/** 获取 NCM 用户喜欢的歌曲 ID 集合（需登录） */
export const fetchNcmLikeIds = async (uid: number): Promise<Set<string>> => {
  if (!uid) return new Set();
  const res = await nativeHttp(`https://music.163.com/api/likelist?uid=${uid}`, {
    headers: { Referer: "https://music.163.com/" },
  });
  const data = safeJson<{ code?: number; ids?: Array<number | string> }>(res.body);
  return new Set((data?.ids ?? []).map((id) => String(id)));
};

/** 设置 NCM 歌曲红心喜欢 / 取消喜欢（需登录） */
export const setNcmLike = async (songId: string, like: boolean): Promise<boolean> => {
  if (!songId) return false;
  const res = await nativeHttp(
    `https://music.163.com/api/like?id=${encodeURIComponent(songId)}&like=${like ? "true" : "false"}`,
    { method: "POST", headers: { Referer: "https://music.163.com/" } },
  );
  const data = safeJson<{ code?: number }>(res.body);
  return data?.code === 200;
};

/** 向 NCM 自建歌单添加或移除歌曲（需登录） */
export const updateNcmPlaylistTrack = async (
  playlistId: string,
  songId: string,
  op: "add" | "del",
): Promise<boolean> => {
  if (!playlistId || !songId) return false;
  const url =
    `https://music.163.com/api/playlist/tracks?op=${op}` +
    `&pid=${encodeURIComponent(playlistId)}` +
    `&tracks=${encodeURIComponent(`[${songId}]`)}`;
  const res = await nativeHttp(url, {
    method: "POST",
    headers: { Referer: "https://music.163.com/" },
  });
  const data = safeJson<{ code?: number; body?: { code?: number } }>(res.body);
  return data?.code === 200 || data?.body?.code === 200;
};


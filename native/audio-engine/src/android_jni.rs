//! Android JNI 绑定层，直接复用 `InnerPlayer`、`decoder`、`dsp` 与 `output` 核心模块

use std::ffi::{c_char, c_int, CString};
use std::io;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Once};

use ffmpeg_audio::HttpCancelHandle;
use jni::errors::LogErrorAndDefault;
use jni::objects::{JClass, JFloatArray, JObject, JString};
use jni::sys::{jboolean, jdouble, jfloat, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::EnvUnowned;
use parking_lot::Mutex;
use serde_json::json;
use tracing::{error, info, warn};
use tracing_subscriber::filter::LevelFilter;
use tracing_subscriber::fmt::{self, MakeWriter};
use tracing_subscriber::prelude::*;

use crate::output::playback::PlaybackHandle;
use crate::player::{InnerPlayer, LoadedPlayback, PlayerEvent, PlayerState, SeekTake};
use crate::scanner::{scan_directories, ScanEvent};
use crate::{decoder, output};

static ANDROID_CTX_INIT: Once = Once::new();
static LOG_INIT: Once = Once::new();

const ANDROID_LOG_INFO: c_int = 4;
const ANDROID_LOG_WARN: c_int = 5;
const ANDROID_LOG_ERROR: c_int = 6;
const LOG_TAG: &[u8] = b"SPlayerRust\0";

extern "C" {
    fn __android_log_write(prio: c_int, tag: *const c_char, text: *const c_char) -> c_int;
}

fn logcat_write(prio: c_int, message: &str) {
    let sanitized = message.replace('\0', " ");
    if let Ok(text) = CString::new(sanitized) {
        unsafe {
            __android_log_write(prio, LOG_TAG.as_ptr().cast(), text.as_ptr());
        }
    }
}

struct LogcatWriter;

impl io::Write for LogcatWriter {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let text = String::from_utf8_lossy(buf);
        let trimmed = text.trim();
        if !trimmed.is_empty() {
            let prio = if trimmed.contains("ERROR") {
                ANDROID_LOG_ERROR
            } else if trimmed.contains("WARN") {
                ANDROID_LOG_WARN
            } else {
                ANDROID_LOG_INFO
            };
            logcat_write(prio, trimmed);
        }
        Ok(buf.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

impl<'a> MakeWriter<'a> for LogcatWriter {
    type Writer = LogcatWriter;

    fn make_writer(&'a self) -> Self::Writer {
        LogcatWriter
    }
}

fn init_android_logger() {
    LOG_INIT.call_once(|| {
        let layer = fmt::layer()
            .with_ansi(false)
            .without_time()
            .with_writer(LogcatWriter)
            .with_filter(LevelFilter::INFO);
        let _ = tracing_subscriber::registry().with(layer).try_init();
    });
}

/// 持有 Arc<InnerPlayer> 并在 JNI 调用期间安全递增引用计数，防止与 nativeDestroy 并发引发 UAF
struct AndroidPlayer {
    inner: Arc<Mutex<InnerPlayer>>,
    ended: Arc<AtomicBool>,
}

/// 以不转移所有权的方式从原始指针借用 Arc<AndroidPlayer>
unsafe fn retain_handle(handle: jlong) -> Option<Arc<AndroidPlayer>> {
    if handle == 0 {
        return None;
    }
    let ptr = handle as *const AndroidPlayer;
    Arc::increment_strong_count(ptr);
    Some(Arc::from_raw(ptr))
}

fn state_to_str(state: PlayerState) -> &'static str {
    match state {
        PlayerState::Idle => "idle",
        PlayerState::Playing => "playing",
        PlayerState::Paused => "paused",
        PlayerState::Stopped => "stopped",
    }
}

fn format_error_chain(err: &anyhow::Error) -> String {
    format!("{err:#}")
}

/// 按音源期望采样率打开输出流，失败时回退到系统默认配置（如 48kHz），提升各 Android 机型兼容性
fn open_output_with_fallback(
    device_id: Option<&str>,
    source_rate: u32,
    source_bits: u32,
    output_generation: u64,
    failure_callback: output::OutputFailureCallback,
    fft: Arc<crate::dsp::fft::FftAnalyzer>,
) -> anyhow::Result<(
    output::AudioOutput,
    Arc<crate::decoder::buffer::Shared>,
    Arc<PlaybackHandle>,
)> {
    let try_open = |rate: Option<u32>| -> anyhow::Result<_> {
        let out = output::AudioOutput::new(
            device_id,
            rate,
            Some(source_bits),
            output_generation,
            Arc::clone(&failure_callback),
            None,
        )?;
        PlaybackHandle::prepare_with_buffer(out, Arc::clone(&fft), None)
    };

    match try_open(Some(source_rate)) {
        Ok(res) => Ok(res),
        Err(first_err) => {
            warn!(
                source_rate,
                error = %format_error_chain(&first_err),
                "按音源采样率打开 AAudio 输出失败，尝试回退到系统默认配置"
            );
            try_open(None).map_err(|fallback_err| {
                anyhow::anyhow!(
                    "打开音频输出失败（原采样率 {}Hz: {}；默认配置回退: {}）",
                    source_rate,
                    format_error_chain(&first_err),
                    format_error_chain(&fallback_err)
                )
            })
        }
    }
}

fn load_source_blocking(
    inner: &Arc<Mutex<InnerPlayer>>,
    source: &str,
    auto_play: bool,
    start_position: Option<f64>,
) -> anyhow::Result<serde_json::Value> {
    info!(
        source_len = source.len(),
        remote = source.starts_with("http"),
        auto_play,
        start_position,
        "开始加载音频源"
    );
    let handle = HttpCancelHandle::new();
    let (
        old_threads,
        token,
        load_token,
        cover_dir,
        normalization_enabled,
        device_id,
        output_generation,
        failure_callback,
        fft,
        equalizer,
        tempo,
        pause_revision,
    ) = {
        let mut player = inner.lock();
        let (old_threads, token) = player.take_for_async_load(handle.clone());
        let output_generation = player.reserve_output_generation();
        let failure_callback = player.make_failure_callback(output_generation);
        (
            old_threads,
            token,
            player.load_token_handle(),
            player.cover_cache_dir().map(String::from),
            player.is_normalization_enabled(),
            player.selected_device().map(String::from),
            output_generation,
            failure_callback,
            player.fft_handle(),
            player.equalizer_handle(),
            player.tempo_handle(),
            player.pause_revision(),
        )
    };

    if let Some(h) = old_threads.join_aux() {
        let _ = h.join();
    }

    let result = (|| {
        let mut prepared = decoder::prepare_decode(source, cover_dir.as_deref(), handle)?;
        if load_token.load(std::sync::atomic::Ordering::Acquire) != token {
            anyhow::bail!("load superseded");
        }
        let rate = prepared.original_sample_rate();
        let bits = prepared.bits_per_sample();
        let (output, shared, playback) = open_output_with_fallback(
            device_id.as_deref(),
            rate,
            bits,
            output_generation,
            failure_callback,
            fft,
        )?;
        info!(
            output_rate = output.sample_rate(),
            output_channels = output.channels(),
            output_bits = output.bits(),
            device = %output.device_name(),
            "AAudio 输出流已打开"
        );
        shared.set_normalization_enabled(normalization_enabled);
        if let Some(pos) = start_position {
            prepared.seek_start(pos)?;
        }
        equalizer
            .lock()
            .set_output_format(output.sample_rate(), output.channels());
        equalizer.lock().reset_state();
        tempo
            .lock()
            .set_output_format(output.sample_rate(), output.channels());
        tempo.lock().reset();
        let (metadata, decode_handle, cancel) = decoder::start_prepared_decode(
            prepared,
            Arc::clone(&shared),
            Arc::clone(&equalizer),
            Arc::clone(&tempo),
        )?;
        Ok::<_, anyhow::Error>((
            metadata,
            decode_handle,
            shared,
            output,
            playback,
            cancel,
            equalizer,
            tempo,
        ))
    })();

    let (metadata, decode_handle, shared, output, playback, cancel, equalizer, tempo) = match result
    {
        Ok(value) => value,
        Err(error) => {
            error!(error = %format_error_chain(&error), "加载音频失败");
            let mut player = inner.lock();
            if player.is_load_token_current(token) {
                player.clear_pending_load(token);
                player.enter_paused_for_recovery();
            }
            return Err(error);
        }
    };

    let output_rate = output.sample_rate();
    let output_channels = output.channels();
    let returned_meta = {
        let mut player = inner.lock();
        if player.is_load_token_current(token) {
            player.replace_dsp(equalizer, tempo);
        }
        let effective_auto_play = auto_play && pause_revision == player.pause_revision();
        player.commit_loaded(
            token,
            source,
            effective_auto_play,
            LoadedPlayback {
                start_position: start_position.unwrap_or(0.0),
                metadata,
                decode_handle,
                shared,
                output,
                playback,
                cancel,
            },
        )?
    };

    match returned_meta {
        Some(meta) => {
            let external_lyrics: Vec<serde_json::Value> = meta
                .external_lyrics
                .iter()
                .filter_map(|item| {
                    let content = std::fs::read_to_string(&item.path).ok()?;
                    if content.len() > 512 * 1024 {
                        return None;
                    }
                    Some(json!({
                        "format": item.format,
                        "path": item.path,
                        "content": content,
                    }))
                })
                .collect();
            let cover_file_name = meta
                .cover
                .as_deref()
                .and_then(|p| std::path::Path::new(p).file_name())
                .and_then(|n| n.to_str());
            Ok(json!({
                "ok": true,
                "title": meta.title,
                "artist": meta.artist,
                "album": meta.album,
                "duration": meta.duration_secs,
                "sampleRate": meta.original_sample_rate,
                "bitsPerSample": meta.bits_per_sample,
                "channels": meta.channels,
                "bitrate": meta.bit_rate,
                "codec": meta.codec,
                "coverPath": meta.cover,
                "coverFileName": cover_file_name,
                "outputSampleRate": output_rate,
                "outputChannels": output_channels,
                "embeddedLyric": meta.embedded_lyric,
                "externalLyrics": external_lyrics,
            }))
        }
        None => anyhow::bail!("load superseded"),
    }
}

/// 初始化 Android 运行时上下文（供 cpal AAudio 与 rustls-platform-verifier 使用）及 logcat 日志
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeInit<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _class: JClass<'local>,
    context: JObject<'local>,
) {
    init_android_logger();
    unowned_env
        .with_env(|env| -> jni::errors::Result<()> {
            ANDROID_CTX_INIT.call_once(|| {
                if let Ok(vm) = env.get_java_vm() {
                    if let Ok(global_ctx) = env.new_global_ref(&context) {
                        let vm_ptr = vm.get_raw().cast();
                        let ctx_ptr = global_ctx.as_raw().cast();
                        unsafe {
                            ndk_context::initialize_android_context(vm_ptr, ctx_ptr);
                        }
                        // Global 引用需在进程生命周期内保持有效，供后台线程随时通过 ndk_context 访问
                        std::mem::forget(global_ctx);
                        info!("ndk_context 已初始化");
                    }
                }
                match rustls_platform_verifier::android::init_with_env(env, context) {
                    Ok(()) => info!("rustls-platform-verifier 已初始化"),
                    Err(err) => error!(error = %err, "初始化 rustls-platform-verifier 失败"),
                }
            });
            Ok(())
        })
        .resolve::<LogErrorAndDefault>();
}

/// 创建播放器实例并返回 Arc 句柄指针
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeCreate(
    _unowned_env: EnvUnowned,
    _class: JClass,
) -> jlong {
    init_android_logger();
    match InnerPlayer::new() {
        Ok(mut inner) => {
            let ended = Arc::new(AtomicBool::new(false));
            let ended_cb = Arc::clone(&ended);
            // 注册轻量事件回调，确保播放结束定时器正常启动并在 EOF 时自动暂停 AAudio 流
            inner.set_event_callback(Arc::new(move |event, _generation| match event {
                PlayerEvent::Position { .. } | PlayerEvent::FftData { .. } => {}
                PlayerEvent::Ended => {
                    ended_cb.store(true, Ordering::Release);
                    info!("曲目播放结束");
                }
                PlayerEvent::SourceError { reason, position } => {
                    warn!(position, %reason, "播放期间输入异常")
                }
                PlayerEvent::OutputFailed => warn!("AAudio 输出流失败"),
                PlayerEvent::OutputStalled => warn!("音频输出停滞"),
                PlayerEvent::StateChanged { state } => info!(?state, "播放状态切换"),
                other => info!(?other, "播放器事件"),
            }));
            // 默认关闭 FFT 以节省功耗，前端开启频谱可视化时再按需启用
            inner.set_fft_enabled(false);
            // 缩短淡入淡出时长以提升手机端播放/暂停瞬时响应感，同时避免爆音
            inner.set_fade_duration(60);
            let player = Arc::new(AndroidPlayer {
                inner: Arc::new(Mutex::new(inner)),
                ended,
            });
            info!("AndroidPlayer 已创建");
            Arc::into_raw(player) as jlong
        }
        Err(err) => {
            error!(error = %format_error_chain(&err), "创建 InnerPlayer 失败");
            0
        }
    }
}

/// 释放播放器句柄并停止播放
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeDestroy(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        let player = unsafe { Arc::from_raw(handle as *const AndroidPlayer) };
        player.inner.lock().stop();
        info!("AndroidPlayer 已释放");
    }
}

/// 阻塞加载音频源，返回 JSON 格式的元信息或完整错误链
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeLoad<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    source: JString<'local>,
    auto_play: jboolean,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> jni::errors::Result<JString<'local>> {
            let Some(player) = (unsafe { retain_handle(handle) }) else {
                return env.new_string(json!({ "ok": false, "error": "invalid handle" }).to_string());
            };
            player.ended.store(false, Ordering::Release);
            let source_str = String::from(source.mutf8_chars(env)?);
            let payload =
                match load_source_blocking(&player.inner, &source_str, auto_play == JNI_TRUE, None) {
                    Ok(value) => value,
                    Err(err) => json!({ "ok": false, "error": format_error_chain(&err) }),
                };
            env.new_string(payload.to_string())
        })
        .resolve::<LogErrorAndDefault>()
}

/// 恢复播放，若处于停止状态则自动按当前位置重载
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativePlay(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    let Some(player) = (unsafe { retain_handle(handle) }) else {
        return JNI_FALSE;
    };
    player.ended.store(false, Ordering::Release);
    let (revival_source, position) = {
        let mut inner = player.inner.lock();
        let pos = inner.position();
        match inner.play() {
            Ok(src) => (src, pos),
            Err(err) => {
                error!(error = %format_error_chain(&err), "恢复播放失败");
                return JNI_FALSE;
            }
        }
    };
    if let Some(source) = revival_source {
        return if load_source_blocking(&player.inner, &source, true, Some(position)).is_ok() {
            JNI_TRUE
        } else {
            JNI_FALSE
        };
    }
    JNI_TRUE
}

/// 暂停播放
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativePause(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
) {
    if let Some(player) = unsafe { retain_handle(handle) } {
        player.inner.lock().pause();
    }
}

/// 停止播放
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeStop(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
) {
    if let Some(player) = unsafe { retain_handle(handle) } {
        player.inner.lock().stop();
    }
}

/// 跳转到指定播放位置（秒）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSeek(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
    position: jdouble,
) -> jboolean {
    let Some(player) = (unsafe { retain_handle(handle) }) else {
        return JNI_FALSE;
    };
    player.ended.store(false, Ordering::Release);
    let take = player.inner.lock().take_for_async_seek();
    let Some(SeekTake {
        old_threads,
        normalization_enabled,
        normalization_gain,
        current_source,
        was_playing,
        output,
        fft,
        token,
        equalizer,
        tempo,
        ..
    }) = take
    else {
        return JNI_FALSE;
    };

    let fallback_load = |inner: &Arc<Mutex<InnerPlayer>>| -> jboolean {
        let Some(source) = current_source.as_deref() else {
            return JNI_FALSE;
        };
        if load_source_blocking(inner, source, was_playing, Some(position)).is_ok() {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    };

    let decoder_data = old_threads.join_aux().and_then(|h| h.join().ok());
    let Some(mut decoder_data) = decoder_data else {
        return fallback_load(&player.inner);
    };

    if decoder_data.seek(position).is_err() {
        return fallback_load(&player.inner);
    }

    let previous_format = (output.sample_rate(), output.channels());
    let Ok((output, shared, playback)) = PlaybackHandle::prepare(output, fft) else {
        return fallback_load(&player.inner);
    };
    let output_sample_rate = output.sample_rate();
    let output_channels = output.channels();
    if previous_format != (output_sample_rate, output_channels)
        && decoder_data
            .reconfigure_player_output(output_sample_rate, output_channels)
            .is_err()
    {
        return fallback_load(&player.inner);
    }
    shared.set_normalization_enabled(normalization_enabled);
    shared.set_normalization_gain(normalization_gain);
    equalizer
        .lock()
        .set_output_format(output_sample_rate, output_channels);
    equalizer.lock().reset_state();
    tempo
        .lock()
        .set_output_format(output_sample_rate, output_channels);
    tempo.lock().reset();

    let Ok(decode_handle) =
        decoder::resume_decode(decoder_data, Arc::clone(&shared), equalizer, tempo)
    else {
        return fallback_load(&player.inner);
    };

    let committed = player
        .inner
        .lock()
        .commit_seeked(token, position, shared, decode_handle, output, playback);
    match committed {
        Ok(true) => JNI_TRUE,
        _ => JNI_FALSE,
    }
}

/// 设置音量（0.0 ~ 1.0）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetVolume(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
    volume: jfloat,
) {
    if let Some(player) = unsafe { retain_handle(handle) } {
        player.inner.lock().set_volume(volume);
    }
}

/// 设置封面缓存目录
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetCoverCacheDir<
    'local,
>(
    mut unowned_env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    dir: JString<'local>,
) {
    unowned_env
        .with_env(|env| -> jni::errors::Result<()> {
            if let Some(player) = unsafe { retain_handle(handle) } {
                let dir_str = String::from(dir.mutf8_chars(env)?);
                player.inner.lock().set_cover_cache_dir(dir_str);
            }
            Ok(())
        })
        .resolve::<LogErrorAndDefault>();
}

/// 获取播放状态快照（JSON）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeGetStatus<
    'local,
>(
    mut unowned_env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> jni::errors::Result<JString<'local>> {
            let Some(player) = (unsafe { retain_handle(handle) }) else {
                return env.new_string(
                    json!({
                        "state": "idle",
                        "position": 0.0,
                        "duration": 0.0,
                        "volume": 1.0,
                        "isFinished": false,
                    })
                    .to_string(),
                );
            };
            let inner = player.inner.lock();
            let is_finished = inner.is_finished() || player.ended.load(Ordering::Acquire);
            let payload = json!({
                "state": state_to_str(inner.state()),
                "position": inner.position(),
                "duration": inner.duration(),
                "volume": inner.volume(),
                "isFinished": is_finished,
                "speed": inner.speed(),
                "pitch": inner.pitch(),
                "equalizerEnabled": inner.equalizer_enabled(),
                "normalizationEnabled": inner.normalization_enabled(),
                "fadeDuration": inner.fade_duration(),
            });
            env.new_string(payload.to_string())
        })
        .resolve::<LogErrorAndDefault>()
}

/// 启用或禁用 10 段均衡器
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetEqualizerEnabled(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
) {
    if let Some(player) = unsafe { retain_handle(handle) } {
        player
            .inner
            .lock()
            .set_equalizer_enabled(enabled == JNI_TRUE);
    }
}

/// 设置 10 段均衡器增益（dB）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetEqualizerBands<
    'local,
>(
    mut unowned_env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    bands: JFloatArray<'local>,
) {
    unowned_env
        .with_env(|env| -> jni::errors::Result<()> {
            let Some(player) = (unsafe { retain_handle(handle) }) else {
                return Ok(());
            };
            let len = bands.len(env)?;
            if len == 0 {
                return Ok(());
            }
            let mut buf = vec![0.0_f32; len];
            bands.get_region(env, 0, &mut buf)?;
            player.inner.lock().set_equalizer_bands(&buf);
            Ok(())
        })
        .resolve::<LogErrorAndDefault>();
}

/// 设置倍速（0.5 ~ 2.0）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetSpeed(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
    speed: jfloat,
) {
    if let Some(player) = unsafe { retain_handle(handle) } {
        player.inner.lock().set_speed(speed);
    }
}

/// 设置升降调半音数
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetPitch(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
    semitones: jint,
) {
    if let Some(player) = unsafe { retain_handle(handle) } {
        player.inner.lock().set_pitch(semitones.clamp(-12, 12) as i8);
    }
}

/// 启用或禁用响度均衡
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetNormalizationEnabled(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
) {
    if let Some(player) = unsafe { retain_handle(handle) } {
        player
            .inner
            .lock()
            .set_normalization_enabled(enabled == JNI_TRUE);
    }
}

/// 设置淡入淡出时长（毫秒，0 表示关闭渐变）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetFadeDuration(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
    duration_ms: jlong,
) {
    if let Some(player) = unsafe { retain_handle(handle) } {
        player
            .inner
            .lock()
            .set_fade_duration(duration_ms.clamp(0, 2000) as u64);
    }
}

/// 启用或禁用 FFT 频谱分析（后台时关闭以节省 CPU 与电量）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetFftEnabled(
    _unowned_env: EnvUnowned,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
) {
    if let Some(player) = unsafe { retain_handle(handle) } {
        player.inner.lock().set_fft_enabled(enabled == JNI_TRUE);
    }
}

/// 读取当前 FFT 频谱幅值（左声道与右声道平均值）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeGetFft<
    'local,
>(
    mut unowned_env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> JFloatArray<'local> {
    unowned_env
        .with_env(|env| -> jni::errors::Result<JFloatArray<'local>> {
            let Some(player) = (unsafe { retain_handle(handle) }) else {
                return env.new_float_array(0);
            };
            let (left, right) = player.inner.lock().fft_data();
            let len = left.len().min(right.len());
            let mut merged = Vec::with_capacity(len);
            for i in 0..len {
                merged.push((left[i] + right[i]) * 0.5);
            }
            let array = env.new_float_array(merged.len())?;
            array.set_region(env, 0, &merged)?;
            Ok(array)
        })
        .resolve::<LogErrorAndDefault>()
}

/// 复用 Rust `scanner.rs` 批量扫描本地音频目录并提取元信息与封面缩略图
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeScanDirectories<
    'local,
>(
    mut unowned_env: EnvUnowned<'local>,
    _class: JClass<'local>,
    dirs_json: JString<'local>,
    cover_cache_dir: JString<'local>,
) -> JString<'local> {
    init_android_logger();
    unowned_env
        .with_env(|env| -> jni::errors::Result<JString<'local>> {
            let dirs_str = String::from(dirs_json.mutf8_chars(env)?);
            let cover_dir_str = String::from(cover_cache_dir.mutf8_chars(env)?);
            let dirs: Vec<String> = serde_json::from_str(&dirs_str).unwrap_or_default();
            let cover_opt = (!cover_dir_str.is_empty()).then_some(cover_dir_str.as_str());
            let cancel = AtomicBool::new(false);
            let tracks = std::cell::RefCell::new(Vec::<serde_json::Value>::new());

            scan_directories(&dirs, cover_opt, None, &cancel, &|event| {
                if let ScanEvent::Progress {
                    tracks: batch, ..
                } = event
                {
                    let mut out = tracks.borrow_mut();
                    for t in batch {
                        let cover_file_name = t
                            .cover
                            .as_deref()
                            .and_then(|p| std::path::Path::new(p).file_name())
                            .and_then(|n| n.to_str());
                        let folder = std::path::Path::new(&t.path)
                            .parent()
                            .and_then(|p| p.to_str())
                            .unwrap_or("");
                        let file_name = std::path::Path::new(&t.path)
                            .file_stem()
                            .and_then(|n| n.to_str())
                            .unwrap_or("");
                        out.push(json!({
                            "path": t.path,
                            "folder": folder,
                            "title": t.title.unwrap_or_else(|| file_name.to_string()),
                            "artist": t.artist.unwrap_or_else(|| "未知歌手".to_string()),
                            "album": t.album.unwrap_or_else(|| "未知专辑".to_string()),
                            "track": t.track.unwrap_or(0),
                            "duration": t.duration,
                            "codec": t.codec,
                            "sampleRate": t.sample_rate,
                            "bitRate": t.bit_rate,
                            "channels": t.channels,
                            "bitsPerSample": t.bits_per_sample,
                            "coverFileName": cover_file_name,
                            "fileSize": t.file_size,
                            "mtime": t.mtime,
                        }));
                    }
                }
            });

            let payload = json!({
                "ok": true,
                "tracks": tracks.into_inner(),
            });
            env.new_string(payload.to_string())
        })
        .resolve::<LogErrorAndDefault>()
}

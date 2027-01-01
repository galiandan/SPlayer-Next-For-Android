//! Android JNI 绑定层，直接复用 `InnerPlayer`、`decoder`、`dsp` 与 `output` 核心模块

use std::sync::Arc;

use ffmpeg_audio::HttpCancelHandle;
use jni::objects::{JClass, JFloatArray, JString};
use jni::sys::{jboolean, jdouble, jfloat, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use parking_lot::Mutex;
use serde_json::json;

use crate::output::playback::PlaybackHandle;
use crate::player::{InnerPlayer, LoadedPlayback, PlayerState, SeekTake};
use crate::{decoder, output};

struct AndroidPlayer {
    inner: Arc<Mutex<InnerPlayer>>,
}

fn state_to_str(state: PlayerState) -> &'static str {
    match state {
        PlayerState::Idle => "idle",
        PlayerState::Playing => "playing",
        PlayerState::Paused => "paused",
        PlayerState::Stopped => "stopped",
    }
}

unsafe fn from_handle<'a>(handle: jlong) -> Option<&'a AndroidPlayer> {
    if handle == 0 {
        None
    } else {
        Some(&*(handle as *const AndroidPlayer))
    }
}

fn to_jstring(env: &JNIEnv, value: String) -> jstring {
    env.new_string(value)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn load_source_blocking(
    inner: &Arc<Mutex<InnerPlayer>>,
    source: &str,
    auto_play: bool,
    start_position: Option<f64>,
) -> anyhow::Result<serde_json::Value> {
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
        let output = output::AudioOutput::new(
            device_id.as_deref(),
            Some(rate),
            Some(bits),
            output_generation,
            failure_callback,
            None,
        )?;
        let (output, shared, playback) = PlaybackHandle::prepare_with_buffer(output, fft, None)?;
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
            let mut player = inner.lock();
            if player.is_load_token_current(token) {
                player.clear_pending_load(token);
                player.enter_paused_for_recovery();
            }
            return Err(error);
        }
    };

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
        Some(meta) => Ok(json!({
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
        })),
        None => anyhow::bail!("load superseded"),
    }
}

/// 创建播放器实例并返回原生句柄指针
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeCreate(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    match InnerPlayer::new() {
        Ok(inner) => Box::into_raw(Box::new(AndroidPlayer {
            inner: Arc::new(Mutex::new(inner)),
        })) as jlong,
        Err(_) => 0,
    }
}

/// 销毁播放器实例并释放资源
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            let player = Box::from_raw(handle as *mut AndroidPlayer);
            player.inner.lock().stop();
        }
    }
}

/// 阻塞加载音频源，返回 JSON 格式的元信息或错误
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeLoad(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    source: JString,
    auto_play: jboolean,
) -> jstring {
    let Some(player) = (unsafe { from_handle(handle) }) else {
        return to_jstring(&env, json!({ "ok": false, "error": "invalid handle" }).to_string());
    };
    let source: String = match env.get_string(&source) {
        Ok(s) => s.into(),
        Err(err) => {
            return to_jstring(
                &env,
                json!({ "ok": false, "error": err.to_string() }).to_string(),
            );
        }
    };
    let payload = match load_source_blocking(&player.inner, &source, auto_play == JNI_TRUE, None) {
        Ok(value) => value,
        Err(err) => json!({ "ok": false, "error": err.to_string() }),
    };
    to_jstring(&env, payload.to_string())
}

/// 恢复播放，若处于停止状态则自动按当前位置重载
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativePlay(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    let Some(player) = (unsafe { from_handle(handle) }) else {
        return JNI_FALSE;
    };
    let (revival_source, position) = {
        let mut inner = player.inner.lock();
        let pos = inner.position();
        match inner.play() {
            Ok(src) => (src, pos),
            Err(_) => return JNI_FALSE,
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
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(player) = unsafe { from_handle(handle) } {
        player.inner.lock().pause();
    }
}

/// 停止播放
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeStop(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(player) = unsafe { from_handle(handle) } {
        player.inner.lock().stop();
    }
}

/// 跳转到指定播放位置（秒）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSeek(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    position: jdouble,
) -> jboolean {
    let Some(player) = (unsafe { from_handle(handle) }) else {
        return JNI_FALSE;
    };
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
        return JNI_FALSE;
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
        return JNI_FALSE;
    };

    match player
        .inner
        .lock()
        .commit_seeked(token, position, shared, decode_handle, output, playback)
    {
        Ok(true) => JNI_TRUE,
        _ => JNI_FALSE,
    }
}

/// 设置音量（0.0 ~ 1.0）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetVolume(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    volume: jfloat,
) {
    if let Some(player) = unsafe { from_handle(handle) } {
        player.inner.lock().set_volume(volume);
    }
}

/// 设置封面缓存目录
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetCoverCacheDir(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    dir: JString,
) {
    if let Some(player) = unsafe { from_handle(handle) } {
        if let Ok(path) = env.get_string(&dir) {
            player.inner.lock().set_cover_cache_dir(path.into());
        }
    }
}

/// 获取播放状态快照（JSON）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeGetStatus(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let Some(player) = (unsafe { from_handle(handle) }) else {
        return to_jstring(
            &env,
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
    let payload = json!({
        "state": state_to_str(inner.state()),
        "position": inner.position(),
        "duration": inner.duration(),
        "volume": inner.volume(),
        "isFinished": inner.is_finished(),
        "speed": inner.speed(),
        "pitch": inner.pitch(),
        "equalizerEnabled": inner.equalizer_enabled(),
        "normalizationEnabled": inner.normalization_enabled(),
    });
    to_jstring(&env, payload.to_string())
}

/// 启用或禁用 10 段均衡器
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetEqualizerEnabled(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
) {
    if let Some(player) = unsafe { from_handle(handle) } {
        player
            .inner
            .lock()
            .set_equalizer_enabled(enabled == JNI_TRUE);
    }
}

/// 设置 10 段均衡器增益（dB）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetEqualizerBands(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    bands: JFloatArray,
) {
    let Some(player) = (unsafe { from_handle(handle) }) else {
        return;
    };
    let Ok(len) = env.get_array_length(&bands) else {
        return;
    };
    if len <= 0 {
        return;
    }
    let mut buf = vec![0.0_f32; len as usize];
    if env.get_float_array_region(&bands, 0, &mut buf).is_ok() {
        player.inner.lock().set_equalizer_bands(&buf);
    }
}

/// 设置倍速（0.5 ~ 2.0）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetSpeed(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    speed: jfloat,
) {
    if let Some(player) = unsafe { from_handle(handle) } {
        player.inner.lock().set_speed(speed);
    }
}

/// 设置升降调半音数
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetPitch(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    semitones: jint,
) {
    if let Some(player) = unsafe { from_handle(handle) } {
        player.inner.lock().set_pitch(semitones.clamp(-12, 12) as i8);
    }
}

/// 启用或禁用响度均衡
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeSetNormalizationEnabled(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
) {
    if let Some(player) = unsafe { from_handle(handle) } {
        player
            .inner
            .lock()
            .set_normalization_enabled(enabled == JNI_TRUE);
    }
}

/// 读取当前 FFT 频谱幅值（左声道与右声道平均值）
#[no_mangle]
pub extern "system" fn Java_top_imsyy_splayer_android_audio_NativeAudioEngine_nativeGetFft(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jfloatArray {
    let Some(player) = (unsafe { from_handle(handle) }) else {
        return std::ptr::null_mut();
    };
    let (left, right) = player.inner.lock().fft_data();
    let len = left.len().min(right.len());
    let mut merged = Vec::with_capacity(len);
    for i in 0..len {
        merged.push((left[i] + right[i]) * 0.5);
    }
    let Ok(array) = env.new_float_array(merged.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_float_array_region(&array, 0, &merged).is_err() {
        return std::ptr::null_mut();
    }
    array.into_raw()
}

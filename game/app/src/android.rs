//! The Android shell's native side: JNI entry points, the renderer host callbacks and the
//! Android startup defaults.
//!
//! The Kotlin `NativeBridge` calls these functions from the UI thread. `nativeStart` starts the
//! render thread, which runs the same [`super::run`] path as the desktop binary with explicit
//! Android paths and defaults. Surface, pause, menu and touch calls are handed to the renderer's
//! Android window backend (`sb4_render::android`).

use super::{Options, run};
use jni::JNIEnv;
use jni::JavaVM;
use jni::objects::{JObject, JString, JValue};
use jni::sys::{jboolean, jfloat, jint, jobject};
use std::ffi::c_void;
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, OnceLock};

#[link(name = "android")]
unsafe extern "C" {
    fn ANativeWindow_fromSurface(env: *mut jni::sys::JNIEnv, surface: jobject) -> *mut c_void;
    fn ANativeWindow_release(window: *mut c_void);
}

/// The JavaVM of the app process, kept for callbacks from native threads.
static VM: OnceLock<JavaVM> = OnceLock::new();
/// The `ANativeWindow*` reference acquired for the current surface.
static WINDOW: AtomicUsize = AtomicUsize::new(0);
/// The shell asked the game to close; startup errors after that are not shown.
static SHUTDOWN: AtomicBool = AtomicBool::new(false);

/// What the Kotlin shell passes to `nativeStart`.
pub(crate) struct AndroidConfig {
    pub disc_dir: PathBuf,
    pub nand_dir: PathBuf,
    pub data_dir: PathBuf,
    pub cache_dir: PathBuf,
    pub settings_path: PathBuf,
    pub language: String,
    pub scale_percent: u32,
    pub frame_cap: u32,
    pub volume: f32,
}

/// Starts the game on the Android render thread with the shell's paths and preferences.
pub(crate) fn run_android(config: AndroidConfig) -> ExitCode {
    let _ = std::fs::create_dir_all(&config.data_dir);
    let _ = std::fs::create_dir_all(&config.nand_dir);
    let _ = std::fs::create_dir_all(&config.cache_dir);
    sb4_settings::set_data_dir(config.data_dir.clone());

    let mut settings = if config.settings_path.is_file() {
        match sb4_settings::Settings::load_from(&config.settings_path) {
            Ok(settings) => settings,
            Err(e) => {
                eprintln!("settings: {}: {e}; using defaults", config.settings_path.display());
                sb4_settings::Settings::default()
            }
        }
    } else {
        sb4_settings::Settings::default()
    };
    apply_android_defaults(&mut settings, &config);
    if let Err(e) = settings.save_to(&config.settings_path) {
        eprintln!("settings: could not save {}: {e}", config.settings_path.display());
    }

    sb4_input::touch::enable(true);
    let options = Options {
        disc: Some(config.disc_dir.clone()),
        nand: Some(config.nand_dir.clone()),
        settings: Some(config.settings_path.clone()),
        cache_dir: Some(config.cache_dir.clone()),
        sound: true,
        ..Options::default()
    };
    run(options, settings)
}

/// Android defaults: fullscreen, automatic aspect, the shell's scale and frame cap, no desktop
/// upscalers, HDR, VR or HD pack, Wii prompts, and the chosen language and volume.
fn apply_android_defaults(settings: &mut sb4_settings::Settings, config: &AndroidConfig) {
    use sb4_settings::{
        AspectRatio, ColorDepth, FrameGeneration, FramerateCap, HdrSignal, InBackground, InternalResolution, Language, PromptStyle, Reflex, Speakers,
        Upscaler, Vsync, WindowMode,
    };
    settings.game.extracted_dir = Some(config.disc_dir.clone());
    settings.game.disc_image = None;
    settings.game.common_key = None;

    settings.display.window_mode = WindowMode::Fullscreen;
    settings.display.aspect_ratio = AspectRatio::Auto;
    settings.display.hdr = false;
    settings.display.hdr_signal = HdrSignal::Hdr10;
    settings.display.color_depth = ColorDepth::Eight;

    settings.graphics.internal_resolution = InternalResolution::Scale;
    settings.graphics.internal_scale = config.scale_percent.clamp(50, 100) as f32 / 100.0;
    settings.graphics.msaa = 1;
    settings.graphics.anisotropy = 1;
    settings.graphics.vsync = Vsync::On;
    settings.graphics.framerate_cap = match config.frame_cap {
        30 | 60 => FramerateCap::Custom,
        _ => FramerateCap::Uncapped,
    };
    settings.graphics.framerate_custom = if matches!(config.frame_cap, 30 | 60) { config.frame_cap } else { 60 };
    settings.graphics.frame_interpolation = true;
    settings.graphics.hd_textures = false;
    settings.graphics.texture_pack = false;
    settings.graphics.dump_textures = false;
    settings.graphics.upscaler = Upscaler::Off;
    settings.graphics.frame_generation = FrameGeneration::Off;
    settings.graphics.reflex = Reflex::Off;
    settings.graphics.path_tracing = false;
    settings.graphics.ray_reconstruction = false;
    settings.graphics.gpu.clear();

    settings.audio.master_volume = config.volume.clamp(0.0, 1.0);
    settings.audio.speakers = Speakers::Stereo;
    settings.audio.output_device.clear();

    settings.play.in_background = InBackground::Pause;
    settings.play.language = match config.language.as_str() {
        "fr" | "french" | "français" => Language::French,
        "es" | "spanish" | "español" => Language::Spanish,
        _ => Language::English,
    };

    settings.input.prompts = PromptStyle::Wii;
    settings.vr.enabled = false;
    settings.sanitize();
}

/// Reports a readable error to the shell.
pub(crate) fn report_error(message: &str) {
    with_env(|env| {
        let Ok(jmsg) = env.new_string(message) else { return };
        let Ok(class) = env.find_class("com/zwyft/starship/NativeBridge") else { return };
        if let Err(e) = env.call_static_method(class, "onNativeError", "(Ljava/lang/String;)V", &[JValue::Object(&jmsg)]) {
            eprintln!("[android] onNativeError: {e}");
        }
    });
}

/// Reports the renderer's exit code to the shell.
pub(crate) fn report_exit(code: i32) {
    call_static_void("onNativeExit", "(I)V", &[JValue::Int(code)]);
}

fn report_ready() {
    call_static_void("onNativeReady", "()V", &[]);
}

fn report_menu(open: bool) {
    call_static_void("onNativeMenuChanged", "(Z)V", &[JValue::Bool(open as jboolean)]);
}

fn call_static_void(method: &str, sig: &str, args: &[JValue]) {
    with_env(|env| {
        let Ok(class) = env.find_class("com/zwyft/starship/NativeBridge") else { return };
        if let Err(e) = env.call_static_method(class, method, sig, args) {
            eprintln!("[android] {method}: {e}");
        }
    });
}

fn with_env(f: impl FnOnce(&mut JNIEnv)) {
    let Some(vm) = VM.get() else { return };
    let Ok(mut guard) = vm.attach_current_thread() else { return };
    f(&mut guard);
}

/// Whether the shell asked the game to close.
pub(crate) fn shutdown_requested() -> bool {
    SHUTDOWN.load(Ordering::Acquire)
}

/// The renderer's failure hook: keep the crash report and show the message in the shell.
pub(crate) fn failure_hook(message: &str) {
    sb4_hw::crash::report_error(message);
    report_error(message);
}

struct Host;

impl sb4_render::android::AndroidHost for Host {
    fn on_ready(&self) {
        report_ready();
    }

    fn on_menu_changed(&self, open: bool) {
        report_menu(open);
    }

    fn on_exit(&self, code: i32) {
        report_exit(code);
    }

    fn on_error(&self, message: &str) {
        report_error(message);
    }
}

fn java_string(env: &mut JNIEnv, string: &JString) -> Option<String> {
    env.get_string(string).ok().map(Into::into)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeStart(
    mut env: JNIEnv,
    _this: JObject,
    disc_dir: JString,
    nand_dir: JString,
    data_dir: JString,
    cache_dir: JString,
    settings_path: JString,
    language: JString,
    scale_percent: jint,
    frame_cap: jint,
    volume: jfloat,
) {
    let (Some(disc_dir), Some(nand_dir), Some(data_dir), Some(cache_dir), Some(settings_path), Some(language)) = (
        java_string(&mut env, &disc_dir),
        java_string(&mut env, &nand_dir),
        java_string(&mut env, &data_dir),
        java_string(&mut env, &cache_dir),
        java_string(&mut env, &settings_path),
        java_string(&mut env, &language),
    ) else {
        eprintln!("[android] nativeStart: could not read the configuration strings");
        return;
    };
    let Ok(vm) = env.get_java_vm() else {
        eprintln!("[android] nativeStart: no JavaVM");
        return;
    };
    let _ = VM.set(vm);
    let _ = sb4_render::android::set_host(Arc::new(Host));

    let config = AndroidConfig {
        disc_dir: PathBuf::from(disc_dir),
        nand_dir: PathBuf::from(nand_dir),
        data_dir: PathBuf::from(data_dir),
        cache_dir: PathBuf::from(cache_dir),
        settings_path: PathBuf::from(settings_path),
        language,
        scale_percent: scale_percent.max(0) as u32,
        frame_cap: frame_cap.max(0) as u32,
        volume,
    };
    let spawned = std::thread::Builder::new().name("sb4-render".into()).spawn(move || {
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| run_android(config)));
        match result {
            Ok(code) => {
                if code != ExitCode::SUCCESS && !shutdown_requested() {
                    eprintln!("[android] game startup ended with {code:?}");
                }
            }
            Err(_) => {
                if !shutdown_requested() {
                    report_error("The game crashed while starting. See the crash log in the app's files folder.");
                }
            }
        }
    });
    if let Err(e) = spawned {
        eprintln!("[android] could not start the render thread: {e}");
        report_error("The game could not start its render thread.");
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeSurfaceCreated(
    env: JNIEnv,
    _this: JObject,
    surface: JObject,
    width: jint,
    height: jint,
    refresh_hz: jfloat,
) {
    let width = width.max(0) as u32;
    let height = height.max(0) as u32;
    let window = unsafe { ANativeWindow_fromSurface(env.get_native_interface(), surface.as_raw()) };
    if window.is_null() {
        eprintln!("[android] surface has no native window");
        return;
    }
    let old = WINDOW.swap(window as usize, Ordering::AcqRel);
    if old != 0 {
        unsafe { ANativeWindow_release(old as *mut c_void) };
    }
    sb4_render::android::surface_created(window as usize, width, height, refresh_hz);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeSurfaceChanged(
    _env: JNIEnv,
    _this: JObject,
    width: jint,
    height: jint,
    refresh_hz: jfloat,
) {
    sb4_render::android::surface_changed(width.max(0) as u32, height.max(0) as u32, refresh_hz);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeSurfaceDestroyed(_env: JNIEnv, _this: JObject) {
    sb4_render::android::surface_destroyed();
    let old = WINDOW.swap(0, Ordering::AcqRel);
    if old != 0 {
        unsafe { ANativeWindow_release(old as *mut c_void) };
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeSetTouch(
    _env: JNIEnv,
    _this: JObject,
    buttons: jint,
    stick_x: jfloat,
    stick_y: jfloat,
    pointer_active: jboolean,
    pointer_x: jfloat,
    pointer_y: jfloat,
) {
    sb4_render::android::set_touch(buttons as u32, stick_x, stick_y, pointer_active != 0, pointer_x, pointer_y);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeSpin(_env: JNIEnv, _this: JObject) {
    sb4_render::android::spin();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeReleaseTouch(_env: JNIEnv, _this: JObject) {
    sb4_render::android::release_touch();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeMenuPointer(
    _env: JNIEnv,
    _this: JObject,
    action: jint,
    x: jfloat,
    y: jfloat,
) {
    sb4_render::android::menu_pointer(action, x, y);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeToggleMenu(_env: JNIEnv, _this: JObject) {
    sb4_render::android::toggle_menu();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeBack(_env: JNIEnv, _this: JObject) {
    sb4_render::android::back();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativePause(_env: JNIEnv, _this: JObject) {
    sb4_render::android::release_touch();
    sb4_render::android::pause();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeResume(_env: JNIEnv, _this: JObject) {
    sb4_render::android::resume();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_zwyft_starship_NativeBridge_nativeShutdown(_env: JNIEnv, _this: JObject) {
    SHUTDOWN.store(true, Ordering::Release);
    sb4_render::android::release_touch();
    sb4_render::android::request_exit(0);
}

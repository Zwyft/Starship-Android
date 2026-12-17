//! Android control surface for the renderer.
//!
//! The Android shell (Kotlin + JNI in `game/app`) calls these functions from the UI thread as
//! the activity's surface, focus and touch change. They hand work to the render thread through
//! the window backend (`window/android.rs`), which owns the Vulkan surface and the frame loop.
//!
//! Call [`set_host`] before [`crate::create`] so the renderer can report readiness, menu changes
//! and the final exit code back to the shell.

use std::sync::{Arc, OnceLock};

/// What the renderer reports back to the Android shell.
pub trait AndroidHost: Send + Sync {
    /// The renderer is made and the frame loop is about to start.
    fn on_ready(&self) {}
    /// The settings menu opened (`true`) or closed (`false`).
    fn on_menu_changed(&self, _open: bool) {}
    /// The renderer is ending with `code`; the shell should finish the activity.
    fn on_exit(&self, _code: i32) {}
    /// A startup or runtime error to show to the player.
    fn on_error(&self, _message: &str) {}
}

static HOST: OnceLock<Arc<dyn AndroidHost>> = OnceLock::new();

/// Sets the shell's callback target. Call once, before [`crate::create`].
pub fn set_host(host: Arc<dyn AndroidHost>) {
    let _ = HOST.set(host);
}

pub(crate) fn host() -> Option<&'static Arc<dyn AndroidHost>> {
    HOST.get()
}

/// The activity's surface is ready: `window` is an `ANativeWindow*`, `width` and `height` are
/// its size in pixels, and `refresh_hz` is its refresh rate (0 if unknown).
pub fn surface_created(window: usize, width: u32, height: u32, refresh_hz: f32) {
    crate::window::android::surface_created(window, width, height, refresh_hz);
}

/// The surface's size or refresh rate changed.
pub fn surface_changed(width: u32, height: u32, refresh_hz: f32) {
    crate::window::android::surface_changed(width, height, refresh_hz);
}

/// The activity's surface is going away. Blocks until the renderer has let go of it (or a
/// short timeout), so the shell can safely destroy it.
pub fn surface_destroyed() {
    crate::window::android::surface_destroyed();
}

/// The activity paused: hold the game and flush saves.
pub fn pause() {
    crate::window::android::pause();
}

/// The activity resumed: let the game go on.
pub fn resume() {
    crate::window::android::resume();
}

/// Open or close the settings menu (the Back button and the Menu touch button).
pub fn toggle_menu() {
    crate::window::android::toggle_menu();
}

/// The Back button: closes the menu if it is open, else opens it.
pub fn back() {
    crate::window::android::back();
}

/// A pointer event for the settings menu, in client pixels. `action`: 0 moved, 1 down, 2 up,
/// 3 gone (cancelled or left the screen).
pub fn menu_pointer(action: i32, x: f32, y: f32) {
    crate::window::android::menu_pointer_event(action, x, y);
}

/// The touch overlay's state: held buttons (`sb4_input::button` bits), Nunchuk stick (x right,
/// y up, within the unit circle), and the pointer in client pixels while a finger is pointing.
pub fn set_touch(buttons: u32, stick_x: f32, stick_y: f32, pointer_active: bool, pointer_x: f32, pointer_y: f32) {
    crate::window::android::set_touch(buttons, stick_x, stick_y, pointer_active, pointer_x, pointer_y);
}

/// One spin (shake) at the next sample.
pub fn spin() {
    crate::window::android::spin();
}

/// Let go of every held touch button and the stick.
pub fn release_touch() {
    crate::window::android::release_touch();
}

/// Ask the renderer to end with `code` (the shell is closing the activity).
pub fn request_exit(code: i32) {
    crate::window::android::request_exit(code);
}

//! The game's window on Android: the activity's `SurfaceView` and its `ANativeWindow`.
//!
//! The shell (Kotlin + JNI) owns the activity and the surface. It calls the functions in
//! [`crate::android`] from the UI thread as the surface, focus and touch change; they queue
//! events here and wake the render thread. The render thread runs [`create`] once (which waits
//! for the first surface) and then [`Display::run`], which handles the events, draws frames and
//! owns the Vulkan surface. When the surface goes away, the swapchain and Vulkan surface are
//! released but the GPU device and its resources stay; a new surface is attached when it comes
//! back.

use super::{
    APP, App, HOST, MENU_SHOWN, Placed, Wake, WindowShape, focus, menu_pointer, page_point, picture_point, settle_now, shutdown, with_app,
};
use crate::Options;
use crate::gpu::NativeWindow;
use crate::settings_menu::Pointer;
use sb4_gx::FrameSink;
use sb4_settings::{ColorDepth, DisplaySettings, HdrSignal, WindowMode};
use std::collections::VecDeque;
use std::sync::{Condvar, Mutex, OnceLock};
use std::thread::ThreadId;
use std::time::{Duration, Instant};

/// The surface the activity gave us.
#[derive(Clone, Copy, Debug)]
struct SurfaceInfo {
    window: usize,
    width: u32,
    height: u32,
    refresh: Option<u32>,
}

enum Event {
    SurfaceCreated(SurfaceInfo),
    SurfaceChanged { width: u32, height: u32, refresh: Option<u32> },
    SurfaceDestroyed(u64),
    Pause,
    Resume,
    ToggleMenu,
    Back,
    MenuPointer { action: i32, x: f32, y: f32 },
    Wake(Wake),
    Exit(i32),
}

struct State {
    /// The first surface, before `create` has taken it.
    pending: Option<SurfaceInfo>,
    /// Events for the running frame loop.
    events: VecDeque<Event>,
    /// `create` has taken the first surface; later surfaces go through `events`.
    created: bool,
    render_thread: Option<ThreadId>,
    destroy_token: u64,
    acked_destroy: u64,
    exit_requested: bool,
    paused: bool,
    size: (u32, u32),
}

static STATE: OnceLock<(Mutex<State>, Condvar)> = OnceLock::new();

fn state() -> &'static (Mutex<State>, Condvar) {
    STATE.get_or_init(|| {
        (
            Mutex::new(State {
                pending: None,
                events: VecDeque::new(),
                created: false,
                render_thread: None,
                destroy_token: 0,
                acked_destroy: 0,
                exit_requested: false,
                paused: false,
                size: (0, 0),
            }),
            Condvar::new(),
        )
    })
}

fn refresh_of(hz: f32) -> Option<u32> {
    (hz.is_finite() && hz > 0.0).then(|| hz.round().max(1.0) as u32)
}

pub(crate) fn surface_created(window: usize, width: u32, height: u32, refresh_hz: f32) {
    let info = SurfaceInfo { window, width, height, refresh: refresh_of(refresh_hz) };
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    s.size = (width, height);
    if s.created {
        s.events.push_back(Event::SurfaceCreated(info));
    } else {
        s.pending = Some(info);
    }
    cv.notify_all();
}

pub(crate) fn surface_changed(width: u32, height: u32, refresh_hz: f32) {
    let refresh = refresh_of(refresh_hz);
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    s.size = (width, height);
    if let Some(pending) = s.pending.as_mut() {
        pending.width = width;
        pending.height = height;
        if refresh.is_some() {
            pending.refresh = refresh;
        }
    }
    if s.created {
        s.events.push_back(Event::SurfaceChanged { width, height, refresh });
    }
    cv.notify_all();
}

pub(crate) fn surface_destroyed() {
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    if !s.created {
        s.pending = None;
        s.size = (0, 0);
        return;
    }
    s.destroy_token += 1;
    let token = s.destroy_token;
    s.events.push_back(Event::SurfaceDestroyed(token));
    cv.notify_all();
    // Wait for the render thread to let go of the surface, so the shell can destroy it safely.
    let deadline = Instant::now() + Duration::from_secs(3);
    while s.acked_destroy < token {
        let Some(left) = deadline.checked_duration_since(Instant::now()) else { break };
        let (guard, _) = cv.wait_timeout(s, left).unwrap_or_else(|e| e.into_inner());
        s = guard;
    }
}

pub(crate) fn pause() {
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    s.paused = true;
    if s.created {
        s.events.push_back(Event::Pause);
    }
    cv.notify_all();
}

pub(crate) fn resume() {
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    s.paused = false;
    if s.created {
        s.events.push_back(Event::Resume);
    }
    cv.notify_all();
}

pub(crate) fn toggle_menu() {
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    if s.created {
        s.events.push_back(Event::ToggleMenu);
        cv.notify_all();
    }
}

pub(crate) fn back() {
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    if s.created {
        s.events.push_back(Event::Back);
        cv.notify_all();
    }
}

pub(crate) fn menu_pointer_event(action: i32, x: f32, y: f32) {
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    if s.created {
        s.events.push_back(Event::MenuPointer { action, x, y });
        cv.notify_all();
    }
}

pub(crate) fn set_touch(buttons: u32, stick_x: f32, stick_y: f32, pointer_active: bool, pointer_x: f32, pointer_y: f32) {
    let size = {
        let (lock, _) = state();
        lock.lock().unwrap_or_else(|e| e.into_inner()).size
    };
    let pointer = if pointer_active && size.0 > 0 && size.1 > 0 {
        let p = picture_point(size, pointer_x as i32, pointer_y as i32);
        super::inside(p).then_some(p)
    } else {
        None
    };
    sb4_input::touch::set(buttons, [stick_x, stick_y], pointer);
}

pub(crate) fn spin() {
    sb4_input::touch::spin();
}

pub(crate) fn release_touch() {
    sb4_input::touch::release();
}

pub(crate) fn request_exit(code: i32) {
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    if s.created {
        s.events.push_back(Event::Exit(code));
    } else {
        s.exit_requested = true;
    }
    cv.notify_all();
}

/// Called by `shutdown` on the render thread just before the process ends: tells the shell.
pub(super) fn end_now(code: i32) {
    if let Some(host) = crate::android::host() {
        host.on_exit(code);
    }
    // Let the UI thread take the callback before the process goes.
    std::thread::sleep(Duration::from_millis(100));
}

/// Asks the render thread to do what `what` says (from any thread).
pub(super) fn wake(what: Wake) {
    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    s.events.push_back(Event::Wake(what));
    cv.notify_all();
}

/// The thread that owns the window, once it is registered.
pub(super) fn window_thread() -> Option<ThreadId> {
    let (lock, _) = state();
    lock.lock().unwrap_or_else(|e| e.into_inner()).render_thread
}

/// Nothing to undo: Android restores the activity's own display mode.
pub(super) fn leave_fullscreen() {}

/// What the parent module asks of the window. Every method is for the render thread.
pub(super) struct Platform {
    window: usize,
    size: (u32, u32),
    refresh: Option<u32>,
    paused: bool,
    attached: bool,
}

impl Platform {
    fn new(info: SurfaceInfo, paused: bool) -> Platform {
        Platform { window: info.window, size: (info.width, info.height), refresh: info.refresh, paused, attached: true }
    }

    fn set_surface(&mut self, info: SurfaceInfo) {
        self.window = info.window;
        self.size = (info.width, info.height);
        self.refresh = info.refresh;
        self.attached = true;
    }

    fn detach(&mut self) {
        self.window = 0;
        self.size = (0, 0);
        self.attached = false;
    }

    pub(super) fn client_size(&self) -> (u32, u32) {
        self.size
    }

    pub(super) fn is_minimised(&self) -> bool {
        self.paused || !self.attached || self.window == 0 || self.size.0 == 0 || self.size.1 == 0
    }

    pub(super) fn set_title(&self, _title: &str) {}

    pub(super) fn hide(&self) {}

    pub(super) fn monitor_device(&self) -> String {
        "Android display".into()
    }

    pub(super) fn refresh_rate(&self) -> Option<u32> {
        self.refresh
    }

    pub(super) fn place(&self, _shape: WindowShape, _display: &DisplaySettings) -> Option<Placed> {
        None
    }

    pub(super) fn native_window(&self) -> NativeWindow {
        NativeWindow::Android { window: self.window }
    }

    pub(super) fn register(&self) {
        let (lock, cv) = state();
        let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
        s.render_thread = Some(std::thread::current().id());
        cv.notify_all();
    }
}

/// Opens the game's window on the activity's first surface, starts Vulkan on it, and returns it
/// with the sink the game's frames go into. Call on the thread that will run [`Display::run`].
pub fn create(mut options: Options) -> Result<(Display, FrameSink), String> {
    // Android is always fullscreen, SDR, with no headset and no HDR calibration.
    options.display.window_mode = WindowMode::Borderless;
    options.display.hdr = false;
    options.display.hdr_signal = HdrSignal::Hdr10;
    options.display.color_depth = ColorDepth::Eight;
    options.vr = None;
    options.hdr_calibration = false;
    options.validation = false;
    options.background = false;

    let (lock, cv) = state();
    let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
    loop {
        if s.exit_requested {
            return Err("the app was closed before the surface was ready".into());
        }
        if let Some(info) = s.pending.take() {
            let paused = s.paused;
            s.created = true;
            s.size = (info.width, info.height);
            drop(s);
            let platform = Platform::new(info, paused);
            let refresh = info.refresh;
            let made = super::finish_create(&options, platform, false, false, refresh, "Android display")?;
            if let Some(host) = crate::android::host() {
                host.on_ready();
            }
            return Ok((Display { aspect: made.aspect, refresh_rate: refresh, vr: made.vr }, made.sink));
        }
        let (guard, _) = cv.wait_timeout(s, Duration::from_millis(500)).unwrap_or_else(|e| e.into_inner());
        s = guard;
    }
}

pub struct Display {
    aspect: f64,
    refresh_rate: Option<u32>,
    /// Played in a VR headset (never on Android; kept for the shared `Made` shape).
    vr: bool,
}

impl Display {
    /// The picture's aspect ratio, width over height.
    pub fn aspect(&self) -> f64 {
        self.aspect
    }

    /// The refresh rate of the surface the window opened on, in Hz, if known.
    pub fn refresh_rate(&self) -> Option<u32> {
        self.refresh_rate
    }

    /// Runs the window until it is closed, then exits the process: handles the shell's events
    /// and draws frames between game frames while there are any to draw.
    pub fn run(self) -> ! {
        run(self.vr)
    }
}

fn run(vr: bool) -> ! {
    let _ = vr;
    let mut last_menu = false;
    loop {
        let events: Vec<Event> = {
            let (lock, _) = state();
            let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
            s.events.drain(..).collect()
        };
        for event in events {
            handle(event);
        }
        let wait = with_app(App::tick).flatten();
        let open = MENU_SHOWN.with(|m| m.get());
        if open != last_menu {
            last_menu = open;
            if let Some(host) = crate::android::host() {
                host.on_menu_changed(open);
            }
        }
        let timeout = match wait {
            // Frames waiting with no event to draw them by: never waited for.
            None if super::waiting() > 0 => {
                wake(Wake::Frames);
                Duration::ZERO
            }
            None => Duration::from_millis(1000),
            Some(wait) => wait.min(Duration::from_millis(1000)),
        };
        if timeout.is_zero() {
            std::thread::yield_now();
            continue;
        }
        let (lock, cv) = state();
        let s = lock.lock().unwrap_or_else(|e| e.into_inner());
        if s.events.is_empty() {
            let _ = cv.wait_timeout(s, timeout);
        }
    }
}

fn handle(event: Event) {
    match event {
        Event::SurfaceCreated(info) => {
            let result = with_app(|app| {
                app.platform.set_surface(info);
                let result = app.renderer.attach_surface(NativeWindow::Android { window: info.window }, info.width, info.height);
                if result.is_ok() {
                    app.follow_monitor();
                }
                result
            });
            if let Some(Err(e)) = result {
                super::fail(e);
            }
        }
        Event::SurfaceChanged { width, height, refresh } => {
            with_app(|app| {
                app.platform.size = (width, height);
                if refresh.is_some() {
                    app.platform.refresh = refresh;
                }
                app.renderer.resize(width, height);
                app.follow_monitor();
            });
        }
        Event::SurfaceDestroyed(token) => {
            with_app(|app| {
                app.platform.detach();
                if let Err(e) = app.renderer.release_surface() {
                    eprintln!("[window] {e}");
                }
            });
            let (lock, cv) = state();
            let mut s = lock.lock().unwrap_or_else(|e| e.into_inner());
            s.acked_destroy = s.acked_destroy.max(token);
            cv.notify_all();
        }
        Event::Pause => {
            sb4_input::touch::release();
            with_app(|app| app.platform.paused = true);
            focus(false);
            if let Some(host) = HOST.get() {
                host.before_exit();
            }
        }
        Event::Resume => {
            with_app(|app| app.platform.paused = false);
            focus(true);
        }
        Event::ToggleMenu | Event::Back => {
            sb4_input::touch::release();
            with_app(|app| app.menu.toggle(app.vr.as_mut(), &app.renderer));
        }
        Event::MenuPointer { action, x, y } => {
            let size = {
                let (lock, _) = state();
                lock.lock().unwrap_or_else(|e| e.into_inner()).size
            };
            if size.0 == 0 || size.1 == 0 {
                return;
            }
            let at = page_point(size, x as i32, y as i32);
            match action {
                0 => menu_pointer(Pointer::Moved(at)),
                1 => {
                    menu_pointer(Pointer::Moved(at));
                    menu_pointer(Pointer::Button { at, button: egui::PointerButton::Primary, down: true });
                }
                2 => menu_pointer(Pointer::Button { at, button: egui::PointerButton::Primary, down: false }),
                3 => menu_pointer(Pointer::Gone),
                _ => {}
            }
        }
        Event::Wake(what) => match what {
            Wake::Frames => {
                with_app(App::draw_pending);
            }
            Wake::Exit(code) => shutdown(code),
            Wake::Settle => {
                settle_now();
            }
            Wake::Place => {
                // Busy further up the stack: again later.
                if with_app(App::place).is_none() && APP.with(|app| app.try_borrow_mut().is_err()) {
                    wake(Wake::Place);
                }
            }
            Wake::Close => shutdown(0),
        },
        Event::Exit(code) => shutdown(code),
    }
}


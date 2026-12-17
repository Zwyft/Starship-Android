//! Sound output through AAudio (Android): the platform's low-latency audio API.
//!
//! The stream is 32-bit float stereo at the device's own rate. AAudio's callback thread asks
//! for sound as the device needs it, and is handed what the [`Feeder`] makes of the game's
//! queue, as SDL's device thread is on Linux. The console's surround is folded into the front
//! (stereo), and the device named in the settings is ignored: Android plays on the system's
//! current output (speaker, headset or USB), and follows it when it changes.

use crate::output::{Feeder, Settings, Shared};
use crate::resample::Frame;
use std::ffi::{CStr, c_char, c_void};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::Sender;
use std::time::Duration;

type AAudioStreamBuilder = c_void;
type AAudioStream = c_void;
type ResultCode = i32;
type DataCallbackResult = i32;
type DataCallback = unsafe extern "C" fn(*mut AAudioStream, *mut c_void, *mut c_void, i32) -> DataCallbackResult;
type ErrorCallback = unsafe extern "C" fn(*mut AAudioStream, *mut c_void, ResultCode);

const DIRECTION_OUTPUT: i32 = 0;
const SHARING_MODE_SHARED: i32 = 1;
const PERFORMANCE_MODE_NONE: i32 = 10;
const PERFORMANCE_MODE_LOW_LATENCY: i32 = 12;
const FORMAT_PCM_FLOAT: i32 = 2;
const CALLBACK_CONTINUE: i32 = 0;
const CALLBACK_STOP: i32 = 1;
const OK: i32 = 0;

#[link(name = "aaudio")]
unsafe extern "C" {
    fn AAudio_createStreamBuilder(builder: *mut *mut AAudioStreamBuilder) -> ResultCode;
    fn AAudioStreamBuilder_setDirection(builder: *mut AAudioStreamBuilder, direction: i32);
    fn AAudioStreamBuilder_setSharingMode(builder: *mut AAudioStreamBuilder, mode: i32);
    fn AAudioStreamBuilder_setPerformanceMode(builder: *mut AAudioStreamBuilder, mode: i32);
    fn AAudioStreamBuilder_setFormat(builder: *mut AAudioStreamBuilder, format: i32);
    fn AAudioStreamBuilder_setChannelCount(builder: *mut AAudioStreamBuilder, channels: i32);
    fn AAudioStreamBuilder_setSampleRate(builder: *mut AAudioStreamBuilder, rate: i32);
    fn AAudioStreamBuilder_setDataCallback(builder: *mut AAudioStreamBuilder, callback: Option<DataCallback>, user: *mut c_void);
    fn AAudioStreamBuilder_setErrorCallback(builder: *mut AAudioStreamBuilder, callback: Option<ErrorCallback>, user: *mut c_void);
    fn AAudioStreamBuilder_openStream(builder: *mut AAudioStreamBuilder, stream: *mut *mut AAudioStream) -> ResultCode;
    fn AAudioStreamBuilder_delete(builder: *mut AAudioStreamBuilder) -> ResultCode;
    fn AAudioStream_requestStart(stream: *mut AAudioStream) -> ResultCode;
    fn AAudioStream_requestStop(stream: *mut AAudioStream) -> ResultCode;
    fn AAudioStream_close(stream: *mut AAudioStream) -> ResultCode;
    fn AAudioStream_getSampleRate(stream: *mut AAudioStream) -> i32;
    fn AAudioStream_getChannelCount(stream: *mut AAudioStream) -> i32;
    fn AAudio_convertResultToText(code: ResultCode) -> *const c_char;
}

fn result_text(code: ResultCode) -> String {
    if code == OK {
        return "ok".into();
    }
    let text = unsafe { AAudio_convertResultToText(code) };
    if text.is_null() {
        format!("AAudio error {code}")
    } else {
        unsafe { CStr::from_ptr(text) }.to_string_lossy().into_owned()
    }
}

/// The names of the sound output devices: Android plays on the system's current output.
pub fn devices() -> Vec<String> {
    vec!["Device output".to_string()]
}

/// What AAudio's callback thread fills the stream from.
struct Playing {
    shared: Arc<Shared>,
    feeder: Feeder,
    rate: u32,
    frames: Vec<Frame>,
    /// Keeps the device from a perfect silence (see [`Awake`](crate::output::Awake)).
    awake: crate::output::Awake,
    /// The stream was disconnected or failed; the audio thread opens another.
    disconnected: AtomicBool,
}

impl Playing {
    /// Fills `out` with stereo frames of sound.
    fn fill(&mut self, out: &mut [f32]) {
        let n = out.len() / 2;
        self.frames.resize(n, [0.0; 2]);
        let frames = &mut self.frames[..n];
        let shared = &self.shared;
        let gaps = self.feeder.gaps;
        shared.brief(&mut self.feeder);
        {
            let mut queue = shared.queue.lock().unwrap_or_else(|e| e.into_inner());
            self.feeder.fill(&mut queue, frames);
        }
        // Hushed with the game's sound: the remote's fades with its own short ramp.
        let heard = if shared.hushed.load(Ordering::Relaxed) { 0.0 } else { 1.0 };
        for speaker in &shared.speakers {
            speaker.lock().unwrap_or_else(|e| e.into_inner()).mix_into(frames, self.rate, shared.effects() * shared.volume() * heard);
        }
        if self.feeder.gaps != gaps {
            eprintln!("[audio] the game's sound arrived late; gap {} in playback", self.feeder.gaps);
        }
        self.awake.over(frames);
        for (out, f) in out.chunks_exact_mut(2).zip(frames.iter()) {
            out.copy_from_slice(f);
        }
    }
}

unsafe extern "C" fn data_callback(_stream: *mut AAudioStream, user: *mut c_void, audio_data: *mut c_void, num_frames: i32) -> DataCallbackResult {
    if user.is_null() || audio_data.is_null() || num_frames <= 0 {
        return CALLBACK_CONTINUE;
    }
    // SAFETY: `user` is the `Playing` boxed in `Stream::open`, alive until the stream is closed.
    let playing = unsafe { &mut *(user as *mut Playing) };
    // SAFETY: AAudio gives a buffer of `num_frames` stereo float frames.
    let out = unsafe { std::slice::from_raw_parts_mut(audio_data as *mut f32, num_frames as usize * 2) };
    playing.fill(out);
    if playing.shared.stop.load(Ordering::Relaxed) {
        CALLBACK_STOP
    } else {
        CALLBACK_CONTINUE
    }
}

unsafe extern "C" fn error_callback(_stream: *mut AAudioStream, user: *mut c_void, error: ResultCode) {
    if !user.is_null() {
        // SAFETY: `user` is the `Playing` boxed in `Stream::open`, alive until the stream is closed.
        let playing = unsafe { &*(user as *const Playing) };
        playing.disconnected.store(true, Ordering::Relaxed);
        eprintln!("[audio] AAudio error: {}", result_text(error));
    }
}

/// An open AAudio stream and the state its callback fills from.
struct Stream {
    stream: *mut AAudioStream,
    playing: *mut Playing,
    name: String,
}

// SAFETY: the stream and its callback state are only used through AAudio's thread and `Drop`.
unsafe impl Send for Stream {}

impl Stream {
    /// Opens the default output as stereo float at the device's own rate, with `performance`.
    fn open(shared: &Arc<Shared>, performance: i32) -> Result<Stream, String> {
        let mut builder: *mut AAudioStreamBuilder = std::ptr::null_mut();
        let r = unsafe { AAudio_createStreamBuilder(&mut builder) };
        if r != OK || builder.is_null() {
            return Err(format!("could not make an AAudio stream builder: {}", result_text(r)));
        }
        // The rate is replaced with the device's own once the stream is open; the callback does
        // not run until `AAudioStream_requestStart`.
        let mut playing = Box::new(Playing {
            shared: shared.clone(),
            feeder: Feeder::new(48_000, shared.volume()),
            rate: 48_000,
            frames: Vec::new(),
            awake: crate::output::Awake::new(),
            disconnected: AtomicBool::new(false),
        });
        let user = &mut *playing as *mut Playing as *mut c_void;
        unsafe {
            AAudioStreamBuilder_setDirection(builder, DIRECTION_OUTPUT);
            AAudioStreamBuilder_setSharingMode(builder, SHARING_MODE_SHARED);
            AAudioStreamBuilder_setPerformanceMode(builder, performance);
            AAudioStreamBuilder_setFormat(builder, FORMAT_PCM_FLOAT);
            AAudioStreamBuilder_setChannelCount(builder, 2);
            // 0: the device's own rate.
            AAudioStreamBuilder_setSampleRate(builder, 0);
            AAudioStreamBuilder_setDataCallback(builder, Some(data_callback), user);
            AAudioStreamBuilder_setErrorCallback(builder, Some(error_callback), user);
        }
        let mut stream: *mut AAudioStream = std::ptr::null_mut();
        let r = unsafe { AAudioStreamBuilder_openStream(builder, &mut stream) };
        unsafe { AAudioStreamBuilder_delete(builder) };
        if r != OK || stream.is_null() {
            return Err(format!("could not open the AAudio stream: {}", result_text(r)));
        }
        let rate = unsafe { AAudioStream_getSampleRate(stream) };
        let channels = unsafe { AAudioStream_getChannelCount(stream) };
        if channels != 2 || rate <= 0 {
            unsafe { AAudioStream_close(stream) };
            return Err(format!("AAudio opened {channels} channels at {rate} Hz; stereo is needed"));
        }
        playing.rate = rate as u32;
        playing.feeder = Feeder::new(rate as u32, shared.volume());
        let r = unsafe { AAudioStream_requestStart(stream) };
        if r != OK {
            unsafe { AAudioStream_close(stream) };
            return Err(format!("could not start the AAudio stream: {}", result_text(r)));
        }
        Ok(Stream { stream, playing: Box::into_raw(playing), name: "Device output".into() })
    }

    fn disconnected(&self) -> bool {
        // SAFETY: `playing` is alive until `Drop` closes the stream and frees it.
        unsafe { (*self.playing).disconnected.load(Ordering::Relaxed) }
    }
}

impl Drop for Stream {
    fn drop(&mut self) {
        unsafe {
            AAudioStream_requestStop(self.stream);
            AAudioStream_close(self.stream);
            drop(Box::from_raw(self.playing));
        }
    }
}

/// Opens the default output, trying low latency first and the normal mode if that fails.
fn open_default(shared: &Arc<Shared>) -> Result<Stream, String> {
    match Stream::open(shared, PERFORMANCE_MODE_LOW_LATENCY) {
        Ok(stream) => Ok(stream),
        Err(e) => {
            eprintln!("[audio] low-latency AAudio failed ({e}); trying the normal mode");
            Stream::open(shared, PERFORMANCE_MODE_NONE)
        }
    }
}

/// The audio thread: opens the output, reports the outcome on `ready`, then plays until asked
/// to stop, opening the output again when it is lost.
pub fn run(shared: Arc<Shared>, _settings: Settings, ready: Sender<Result<String, String>>) {
    let mut ready = Some(ready);
    while !shared.stop.load(Ordering::Relaxed) {
        match open_default(&shared) {
            Ok(stream) => {
                shared.device.lock().unwrap_or_else(|e| e.into_inner()).clone_from(&stream.name);
                if let Some(ready) = ready.take() {
                    let _ = ready.send(Ok(stream.name.clone()));
                }
                while !shared.stop.load(Ordering::Relaxed) && !stream.disconnected() {
                    std::thread::sleep(Duration::from_millis(50));
                }
                let lost = stream.disconnected();
                drop(stream);
                if shared.stop.load(Ordering::Relaxed) {
                    break;
                }
                if lost {
                    eprintln!("[audio] AAudio stream lost; opening another");
                }
                // Start the new stream from current sound, not what piled up.
                shared.drop_waiting();
                std::thread::sleep(Duration::from_millis(300));
            }
            Err(e) => {
                if let Some(ready) = ready.take() {
                    let _ = ready.send(Err(e));
                    break;
                }
                // Keep trying, quietly, until an output comes back.
                shared.drop_waiting();
                std::thread::sleep(Duration::from_millis(500));
            }
        }
    }
}

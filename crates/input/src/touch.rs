//! Touch controls (Android): the on-screen overlay's buttons, Nunchuk stick, pointer and spin.
//!
//! The overlay in the Android shell works out what each finger means and calls [`set`] with the
//! held buttons, the stick and the pointer (in picture coordinates, -1 to 1 across the picture).
//! The game's [`Host`](crate::Host) merges this into the remote it reads while touch is enabled.
//! A spin is a one-shot pulse, taken by the next sample.

use crate::button;
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, Ordering};

/// What the touch overlay is doing now.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct State {
    /// Held buttons ([`button`]).
    pub buttons: u32,
    /// Nunchuk stick: x right, y up, within the unit circle.
    pub stick: [f32; 2],
    /// Where the remote points: x right, y down, -1 to 1 across the picture. Kept after the
    /// finger lifts, so the pointer stays where it was left.
    pub pointer: Option<[f32; 2]>,
    /// A spin was asked for since the last sample.
    pub spin: bool,
}

/// The buttons the overlay can send.
const BUTTONS: u32 = button::A
    | button::B
    | button::ONE
    | button::TWO
    | button::PLUS
    | button::MINUS
    | button::UP
    | button::DOWN
    | button::LEFT
    | button::RIGHT
    | button::Z
    | button::C;

static ENABLED: AtomicBool = AtomicBool::new(false);
static TOUCH: Mutex<State> = Mutex::new(State { buttons: 0, stick: [0.0, 0.0], pointer: None, spin: false });

/// Turns touch merging on or off. Off clears what was held.
pub fn enable(on: bool) {
    ENABLED.store(on, Ordering::Relaxed);
    if !on {
        release();
    }
}

/// Whether touch input is merged into the remote.
pub fn enabled() -> bool {
    ENABLED.load(Ordering::Relaxed)
}

/// Sets the held buttons, stick and pointer. `pointer` is `None` while no finger is pointing;
/// the last pointer position is kept. Coordinates are clamped to the picture.
pub fn set(buttons: u32, stick: [f32; 2], pointer: Option<[f32; 2]>) {
    let mut touch = TOUCH.lock().unwrap_or_else(|e| e.into_inner());
    touch.buttons = buttons & BUTTONS;
    touch.stick = clamp_unit(stick);
    if let Some(p) = pointer {
        touch.pointer = Some([p[0].clamp(-1.0, 1.0), p[1].clamp(-1.0, 1.0)]);
    }
}

/// Asks for one spin (shake) at the next sample.
pub fn spin() {
    TOUCH.lock().unwrap_or_else(|e| e.into_inner()).spin = true;
}

/// Lets go of every held button and the stick, and drops a pending spin. The pointer stays.
pub fn release() {
    let mut touch = TOUCH.lock().unwrap_or_else(|e| e.into_inner());
    touch.buttons = 0;
    touch.stick = [0.0, 0.0];
    touch.spin = false;
}

/// Clears everything, including the pointer.
pub fn clear() {
    *TOUCH.lock().unwrap_or_else(|e| e.into_inner()) = State::default();
}

/// What the overlay is doing now.
pub fn snapshot() -> State {
    *TOUCH.lock().unwrap_or_else(|e| e.into_inner())
}

/// Takes the pending spin, if there is one.
pub fn take_spin() -> bool {
    std::mem::take(&mut TOUCH.lock().unwrap_or_else(|e| e.into_inner()).spin)
}

fn clamp_unit(v: [f32; 2]) -> [f32; 2] {
    if !v[0].is_finite() || !v[1].is_finite() {
        return [0.0, 0.0];
    }
    let len = (v[0] * v[0] + v[1] * v[1]).sqrt();
    if len > 1.0 { [v[0] / len, v[1] / len] } else { v }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stick_is_kept_within_the_unit_circle() {
        assert_eq!(clamp_unit([0.5, 0.0]), [0.5, 0.0]);
        let long = clamp_unit([3.0, 4.0]);
        assert!((long[0] - 0.6).abs() < 1e-6 && (long[1] - 0.8).abs() < 1e-6);
        assert_eq!(clamp_unit([f32::NAN, 1.0]), [0.0, 0.0]);
    }

    #[test]
    fn release_keeps_the_pointer_and_clears_held_input() {
        set(button::A | button::Z, [0.5, 0.5], Some([0.25, -0.5]));
        spin();
        release();
        let state = snapshot();
        assert_eq!(state.buttons, 0);
        assert_eq!(state.stick, [0.0, 0.0]);
        assert!(!state.spin);
        assert_eq!(state.pointer, Some([0.25, -0.5]));
        clear();
        assert_eq!(snapshot(), State::default());
    }
}

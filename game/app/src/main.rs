//! The desktop game executable. The game itself lives in the `sb4_game` library so the Android
//! shell can call the same startup code through JNI.

fn main() -> std::process::ExitCode {
    sb4_game::run_desktop()
}

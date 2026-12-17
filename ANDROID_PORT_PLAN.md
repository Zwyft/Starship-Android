# Starship Android Port Plan

Status: **planned, not built yet**. This document is the execution checklist for the local Windows machine.

The current cloud workspace has no Rust, JDK, Android SDK, Android NDK, Android device, or extracted game files. It also has no `C:` or `D:` drive. No Android source has been written and no APK has been built. The plan below starts when this repository is opened on the local machine with drive `D:` available.

## 1. Goal and definition of done

Convert Starship (the Rust static recompilation of the USA release of the Wii game, ID `SB4E01`) into a sideloadable Android app that plays the game with touch controls.

The first viable release is done when all of these are true:

- [ ] An arm64 Android APK installs and starts on a real Android 12+ device with Vulkan 1.3.
- [ ] The app contains **no game code, game data, keys or saves**. The user imports their own extracted `sys/` and `files/` folders through the Android folder picker.
- [ ] The imported files are validated. Import can be cancelled, resumed by starting again, and replaced without deleting saves.
- [ ] The game reaches the title screen, file select and the first level on a physical device.
- [ ] Touch controls cover every Wii Remote and Nunchuk input: pointer, A, B, 1, 2, +, -, D-pad, Z, C and spin/shake. Pointer, stick and buttons work at the same time with multi-touch.
- [ ] The touch overlay has opacity, size, left-handed and hide/show options. Controls are usable on 16:9, 19.5:9 and 20:9 screens with a notch or cutout.
- [ ] Audio plays through the device output (speaker, wired headset and Bluetooth) and follows normal Android audio focus.
- [ ] The in-game settings/pause menu opens from a touch button. The touch menu can navigate it; desktop-only rows are hidden.
- [ ] Saves survive app restart, force stop and device reboot. A save in progress is flushed when the app goes to the background.
- [ ] Home/recents, screen off/on, Activity pause/resume, Surface destroy/recreate, and a blocked surface do not crash or lose saves.
- [ ] Unsupported GPUs get a clear message before the game starts. The app does not crash with a raw Vulkan error.
- [ ] A 20-minute play session does not run out of memory or shut down from heat on the minimum test device.
- [ ] Existing Windows, Linux and macOS builds and tests still pass.

Not in the first Android release:

- The desktop launcher (its settings are replaced by Android screens).
- VR, HDR, path tracing, DLSS/FSR/XeSS, frame generation, NVIDIA Reflex, 6-axis motion pointer, HD pack builder.
- Desktop window modes: borderless, fullscreen monitor switching, monitor selection, custom resolutions and refresh rates.
- Play Store publishing, background downloads and updates. The in-app "Restart Game" and "Quit Game" actions work.
- 32-bit ABIs and x86 emulator builds. Gamepads, gyroscope pointer and HD texture pack import can come after the first working build.

## 2. Hard constraints and decisions

These are facts from the current code. They control the order of work.

### 2.1 Vulkan requirements

`crates/render/src/gpu.rs` requires:

- Vulkan **1.3** (`dynamicRendering`, `synchronization2`).
- `VK_KHR_surface`, `VK_KHR_android_surface` (new), `VK_KHR_swapchain`.
- `VK_KHR_push_descriptor`. One draw call can push **21 descriptors** (`renderer.rs`, `writes = [WriteDescriptorSet; 21]`). Query `VkPhysicalDevicePushDescriptorPropertiesKHR::maxPushDescriptors` and require at least 21. A device reporting the spec minimum of 4 cannot run this renderer unchanged.
- `dualSrcBlend` and `samplerAnisotropy`.
- `VK_EXT_memory_budget` is optional. `VK_EXT_hdr_metadata`, NVIDIA Reflex, full-screen exclusive control, ray tracing, present wait and kits must be disabled or skipped on Android.

There is no OpenGL ES fallback. The renderer is Vulkan only. Do not start a full port before the Phase 0 device probe confirms all of the above on the test phone.

### 2.2 Device and build targets

| Item | Choice | Reason |
|---|---|---|
| ABI | `arm64-v8a` only | 64-bit address space, NEON baseline. 32-bit cannot hold the guest memory, 256 MiB stack and renderer. |
| Minimum Android | API 31 (Android 12) | Modern surface, AAudio and display APIs. Check Vulkan 1.3 at runtime. |
| Target/compile SDK | Current stable (35 or newer) | Install the matching build-tools and platform package. |
| NDK | r28 or newer | 16 KB page size support. Link with `-Wl,-z,max-page-size=16384`. |
| Page size | 16 KB aligned | Required for newer Android devices; check with `zipalign -c -P 16 4`. |
| Orientation | Landscape, sensor allows 180 degree flip | The game has no portrait layout. |
| Package name | `com.zwyft.starship` (provisional) | Can be changed before the first install; changing it later changes the data folder. |
| App name | `Starship` | Matches the project. |

### 2.3 App architecture

Use a small Kotlin Android app around the existing Rust engine:

```
Kotlin UI thread                         Native threads
-----------------                        --------------
MainActivity (import + settings)
  | startActivity
GameActivity (fullscreen, SurfaceView)
  +-- TouchControlsView (custom View)
  |
  +-- JNI calls ---------------------->  renderer/display thread
        nativeStart(config)                owns window::App, Renderer, Vulkan
        nativeSurfaceCreated(surface)      | frame queue + wake events
        nativeSurfaceChanged(w, h, hz)     v
        nativeSurfaceDestroyed()       guest thread (recompiled game + sb4-hw)
        nativeSetTouch(state)          audio thread (AAudio)
        nativeMenuPointer(event)       timer / compiler threads
        nativePause() / nativeResume()
        nativeToggleMenu() / nativeBack()
        nativeShutdown()
```

Why this shape:

- Android's UI thread must not run the game loop. The renderer gets its own native thread, like the desktop window thread.
- Kotlin gives native file picking, setup UI, lifecycle callbacks and a custom touch overlay without porting the egui launcher.
- The existing `render/src/window/mod.rs` already separates common window logic from a `Platform` back end. The Android work fits there as a new `platform` module, not a renderer rewrite.
- Do not use `NativeActivity` or the `android-activity` crate for v1. A plain `Activity` + `SurfaceView` + explicit JNI lifecycle gives direct control of the Surface handshake and the overlay. If the custom surface lifecycle proves too fragile in Phase 3, evaluate `android-activity` as a fallback, not as the first choice.

### 2.4 Game data and storage

The game needs its extracted data at run time: `sys/main.dol`, boot files and the whole `files/` tree. The APK must not ship them.

- Imported game files: `getExternalFilesDir(null)/game/` (app-specific external storage, no storage permission).
- Saves and NAND: `filesDir/nand/` (app-private).
- Settings: `filesDir/settings.toml` (same TOML schema as desktop).
- Cache/logs/crashes: `cacheDir/` and `filesDir/crashes/`.
- The engine currently finds data through `find_disc`, `find_nand`, `Settings::default_dir` and environment variables. On Android, explicit paths must be passed at startup. Do not depend on the process working directory or `HOME`.
- Reading an arbitrary user folder through the Storage Access Framework gives `content://` URIs, not filesystem paths. The engine uses `std::fs` everywhere, so the importer copies the selected tree once into app storage. After the copy, all engine file IO is normal filesystem IO.

### 2.5 Input model

`crates/input` already exposes the pieces touch needs:

- `Remote { buttons, stick, pointer, shake, lean }`.
- `button::{A, B, ONE, TWO, PLUS, MINUS, UP, DOWN, LEFT, RIGHT, Z, C}`.
- `tap_shake()`, `tap()`, `hold()`, `point()`, `stick()` are scripted-run helpers today, not the player path. Do not build touch on `scripted_only` hacks.

Add a separate touch source in `crates/input/src/touch.rs` and merge it in `Host::sample`/`Host::point`. Keep the existing keyboard, mouse, gamepad and scripted paths unchanged.

## 3. C: drive rule

On the local Windows machine, **do not install, cache, build or extract anything on `C:`**. Drive `C:` is low on space.

What this means in practice:

- Repository checkout, tools, SDK, NDK, Rust, JDK, Gradle cache, Cargo cache, target folders, temp files, AVDs, game data, logs, APKs and keystores all live under `D:\StarshipAndroid`.
- Never run installers with their default paths. Use ZIP/portable downloads extracted to `D:`.
- Do not run `rustup-init.exe`, `cargo install`, `sdkmanager`, `gradle`, or emulator setup in a shell where the variables from `scripts/android-env.ps1` are not set.
- Avoid `cargo build` inside the checkout without `CARGO_TARGET_DIR` set; it would write `target\` into the repo, which is on `D:` anyway if the checkout is on `D:`.
- Windows still reads system files from `C:\Windows` and system DLLs. That is unavoidable and does not consume new storage. The rule is: **no new files or caches on `C:`**.
- If Visual Studio/MSVC build tools are not already installed, the host tools cannot link with the default MSVC toolchain without installing them. Installing Visual Studio Build Tools normally writes to `C:`. Check what is already installed first. If nothing is there, install Build Tools with its install path on `D:` and check where the Windows SDK goes; if the installer still requires significant `C:` space, use a WSL2 distribution imported on `D:` as the host build environment instead. Do not silently install MSVC onto `C:`.
- `tools/hd-pack` is a separate workspace with a large wgpu dependency tree. Do not build it for the Android port.

### 3.1 D: directory layout

```
D:\StarshipAndroid\
  src\                         git checkout (this repository)
  game-data\
    extracted\                 user's own extracted sys\ and files\ (never committed)
    disc-images\               optional own disc image
  tools\
    downloads\                 zip/exe downloads before extraction
    jdk\                       JDK 17 or 21 zip extracted here (bin\java.exe)
    rustup\                    RUSTUP_HOME
    cargo\                     CARGO_HOME (bin\cargo.exe, cargo-ndk.exe)
    android-sdk\               ANDROID_HOME
      cmdline-tools\latest\    sdkmanager.bat
      platform-tools\          adb.exe
      platforms\               android-35 or newer
      build-tools\             matching version
      ndk\                     r28 or newer
    android-user\              ANDROID_USER_HOME (replaces %USERPROFILE%\.android)
    android-ndk\               optional manual NDK extraction if not under android-sdk\ndk
  work\
    temp\                      TEMP and TMP
    target\                    CARGO_TARGET_DIR
    gradle-home\               GRADLE_USER_HOME
    emulator\                  ANDROID_EMULATOR_HOME
    avd\                       ANDROID_AVD_HOME
  artifacts\                   APKs, logs, collected results
  keystores\                   release keystore if one is made (never commit)
```

### 3.2 Environment script

Use the committed script for every local shell:

```powershell
Set-Location D:\StarshipAndroid\src
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
. .\scripts\android-env.ps1
```

It sets and creates: `SB4_ANDROID_ROOT`, `CARGO_HOME`, `RUSTUP_HOME`, `CARGO_TARGET_DIR`, `JAVA_HOME`, `ANDROID_HOME`, `ANDROID_SDK_ROOT`, `ANDROID_NDK_HOME`, `ANDROID_NDK_ROOT`, `NDK_HOME`, `ANDROID_USER_HOME`, `ANDROID_PREFS_ROOT`, `ANDROID_EMULATOR_HOME`, `ANDROID_AVD_HOME`, `GRADLE_USER_HOME`, `TEMP` and `TMP`. It rejects any root outside `D:\`.

When tools are installed, enforce the check:

```powershell
. .\scripts\android-env.ps1 -RequireTools
```

Do not continue if this reports a tool from `C:`. Verify resolved paths directly too:

```powershell
where.exe cargo
where.exe rustc
where.exe rustup
where.exe java
where.exe adb
cargo --version
rustc --version
java -version
adb version
```

Every resolved path must start with `D:\`. `where.exe` can return a `C:` copy later in the list; the first match and the copy used by the build must be on `D:`.

## 4. Local toolchain setup on D:

Do these once on the local machine, in this order. Re-open the shell and dot-source the environment script before each block.

### 4.1 Prepare D: and downloads

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
Set-Location D:\StarshipAndroid\src
. .\scripts\android-env.ps1
Get-PSDrive D
```

- Require at least 25 GB free on `D:` for toolchains, Gradle caches, Rust build output and game data. Prefer 40 GB or more.
- If `D:` is not at least 25 GB free, stop and decide what to move or remove on `D:` before downloading tools. Do not fall back to `C:`.

### 4.2 JDK on D:

1. Download a JDK 17 or JDK 21 Windows x64 ZIP (for example Eclipse Temurin) into `D:\StarshipAndroid\tools\downloads\jdk.zip`.
2. Extract it so that `D:\StarshipAndroid\tools\jdk\bin\java.exe` exists.
3. Check:

```powershell
. .\scripts\android-env.ps1
& "$env:JAVA_HOME\bin\java.exe" -version
```

### 4.3 Rust and targets on D:

```powershell
. .\scripts\android-env.ps1
Invoke-WebRequest -Uri 'https://win.rustup.rs/x86_64' -OutFile "$env:SB4_ANDROID_ROOT\tools\downloads\rustup-init.exe"
& "$env:SB4_ANDROID_ROOT\tools\downloads\rustup-init.exe" -y --no-modify-path --profile minimal --default-host x86_64-pc-windows-msvc
```

`RUSTUP_HOME` and `CARGO_HOME` are already set to `D:` by the env script, so rustup must install there. `--no-modify-path` keeps the user PATH untouched; the env script adds `D:\...\tools\cargo\bin` in each shell.

```powershell
. .\scripts\android-env.ps1
& "$env:CARGO_HOME\bin\rustup.exe" target add aarch64-linux-android
& "$env:CARGO_HOME\bin\cargo.exe" install cargo-ndk --locked
& "$env:CARGO_HOME\bin\rustup.exe" target list --installed
```

Check that `where.exe cargo` prints `D:\StarshipAndroid\tools\cargo\bin\cargo.exe` first. If it prints a `C:` path, stop and fix PATH before building.

Host builds also need the MSVC linker and Windows SDK. Check for an existing installation (for example `vswhere.exe` or an existing `link.exe` from a Developer Command Prompt) without installing anything new on `C:`. If it is missing, see section 3 for the `D:` installation or WSL fallback decision.

### 4.4 Android SDK and NDK on D:

1. Download Android Studio's **command line tools only** ZIP from the Android developer site into `D:\StarshipAndroid\tools\downloads\`.
2. Extract it so that this exists:
   `D:\StarshipAndroid\tools\android-sdk\cmdline-tools\latest\bin\sdkmanager.bat`.
3. Install packages with the env script loaded:

```powershell
. .\scripts\android-env.ps1
& "$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat" --sdk_root="$env:ANDROID_HOME" --licenses
& "$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat" --sdk_root="$env:ANDROID_HOME" `
    "platform-tools" `
    "platforms;android-35" `
    "build-tools;35.0.0" `
    "ndk;28.2.13676358"
```

- `platforms;android-35` and `build-tools;35.0.0` are a starting pair. If a newer stable API is chosen for the app, install a matching build-tools version instead. Keep the versions in `android/app/build.gradle.kts` the same.
- `ndk;28.2.13676358` is NDK r28c. If `sdkmanager --list` shows a newer r28+ package, install that instead. r28 or newer is required for 16 KB page size support.
- If the install fails because `cmdline-tools` asks for a newer JDK, use JDK 17 or 21 on `D:` and re-run.
- Verify the SDK manager downloads went under `D:\StarshipAndroid\tools\android-sdk`. `ANDROID_USER_HOME` and `ANDROID_HOME` are on `D:`; no `C:\Users\...\AppData\Local\Android` cache should be created.

### 4.5 Device, adb and Gradle

- Put the phone in Developer options, enable USB debugging, connect it, and accept the RSA prompt. Run `adb devices` and confirm the device is listed. For wireless debugging, `adb pair` and `adb connect` also work.
- The Android Gradle wrapper is added in Phase 2. Do not install a system Gradle. When the wrapper exists, Gradle downloads its distribution and dependencies into `GRADLE_USER_HOME` on `D:`.
- Do not install Android Studio for this port unless needed for device debugging. If it is used, set `ANDROID_USER_HOME` and the SDK path to `D:` before opening it and do not let it create an SDK on `C:`.

### 4.6 Game data and generated code on D:

Put the user's own disc image or extracted folder under `D:\StarshipAndroid\game-data\`. Build the host tools from the `D:` checkout:

```powershell
Set-Location D:\StarshipAndroid\src
. .\scripts\android-env.ps1
cargo build --release -p sb4
.\target\release\sb4.exe extract "D:\StarshipAndroid\game-data\disc-images\<image>" --out D:\StarshipAndroid\game-data\extracted
.\target\release\sb4.exe recompile D:\StarshipAndroid\game-data\extracted
```

- `sb4 recompile` writes the generated code to `game\code` in the checkout, which is on `D:`. That folder and the extracted data are git-ignored. Never commit them.
- Do not run `sb4 hd-pack` or build `tools/hd-pack` for the first Android release.
- Confirm `D:\StarshipAndroid\src\game\code` exists and contains generated crates before building the Android library.
- Keep the extracted folder layout exactly: `sys\` and `files\` directly under `extracted\`. The Android importer expects the same layout.

### 4.7 Audit for accidental C: writes

Before and after the first build, record free space on `C:` and check the known cache variable targets:

```powershell
Get-PSDrive C, D | Select-Object Name, @{n='FreeGB';e={[math]::Round($_.Free / 1GB, 1)}}
. .\scripts\android-env.ps1 -RequireTools
Get-ChildItem Env: | Where-Object { $_.Name -match 'CARGO|RUST|ANDROID|GRADLE|JAVA|TEMP|TMP' } | Sort-Object Name
```

If `C:` free space drops during setup or a build, stop, find which tool wrote there, and redirect it to `D:` before continuing. Common causes are running a tool in a shell without the env script, default installer paths, and Gradle/Kotlin daemons or Android Studio ignoring the environment.

## 5. Current code to Android change map

| Area | Current state | Android change | Main files |
|---|---|---|---|
| Game entry | Desktop CLI binary in `game/app/src/main.rs`; parses args, finds data by relative paths/env, starts window and guest. | Split shared startup/config from the CLI. Add a `cdylib` target and JNI entry points. Pass explicit data/settings/cache paths. | `game/app/src/main.rs`, new `game/app/src/lib.rs`, `game/app/src/android.rs`, `game/app/Cargo.toml` |
| Window | Platform back ends: `win32.rs`, `mac.rs`, `sdl.rs`; `mod.rs` holds common logic and calls `platform::*`. | Add `window/android.rs`: event queue + condvar, native renderer thread, Surface lifecycle, touch/menu events. Keep `mod.rs` as the shared state machine. | `crates/render/src/window/mod.rs`, new `crates/render/src/window/android.rs` |
| Vulkan window surface | `NativeWindow::{Win32, Metal, Xlib, Wayland}`; loader uses `libvulkan.so.1` on Linux. | Add `NativeWindow::Android { window }`; create with `VK_KHR_android_surface`; load `libvulkan.so`; add device-window update and explicit surface drop/recreate. Skip kits/Reflex/HDR/exclusive/fullscreen paths and ray tracing. | `crates/render/src/gpu.rs`, `crates/render/src/renderer.rs` |
| Audio | `windows` → WASAPI, `macos` → CoreAudio, everything else → SDL 3. | Add `crates/audio/src/aaudio.rs` using the NDK AAudio C API (float32 stereo, native rate). Select it on Android. Link `aaudio` and `log`. | `crates/audio/src/output.rs`, new `crates/audio/src/aaudio.rs`, `crates/audio/Cargo.toml` |
| Input | Keyboard/mouse + gamepad back ends; Linux uses SDL. | Add a touch state module merged into `Host::sample`/pointing. Exclude SDL gamepad loading on Android; gamepads return in a later phase. Hide rebinding rows that need desktop devices. | `crates/input/src/lib.rs`, new `crates/input/src/touch.rs`, `crates/input/Cargo.toml` |
| Look / settings UI | egui settings screen and launcher look; monitors and HDR read through SDL or OS APIs; settings directory from `APPDATA`/`HOME`. | Add Android monitor stub and HDR stub. Add runtime `data_dir` override in `sb4-settings`. Hide desktop-only rows on Android (monitor, window mode, HDR, VR, upscalers, frame generation, texture-pack folders). Keep the game-art settings menu. | `crates/settings/src/lib.rs`, `crates/look/src/monitors.rs`, `crates/look/src/hdr.rs`, `crates/look/src/settings.rs`, `crates/look/Cargo.toml` |
| Performance overlay | `system.rs` has Windows/macOS/Linux modules only. | Add an Android sampling module (or a compile-safe stub first; `/proc` based CPU/memory sampling can come later). GPU load can be reported as unknown. | `crates/perf/src/system.rs`, `crates/perf/src/lib.rs` |
| Console hardware | `crates/hw` uses `cfg(unix)` for time zone, saves, crash signal handling and libc calls. | Audit every `unix` branch. Android is Unix but not Linux: signal-context layout differs. Disable the signal-context crash handler on Android if needed; keep panic reports and logcat. Verify local time, NAND saves and EXI. | `crates/hw/src/crash.rs`, `crates/hw/src/exi.rs`, `crates/hw/src/nand.rs`, `crates/hw/src/saves.rs` |
| SDL loader / OpenXR | `sb4-sdl` is pulled in by render/audio/input/look on all non-Windows/macOS targets. `sb4-xr` is used by render for VR. | Remove both from the Android dependency graph. Add `target_os = "android"` exclusions in Cargo manifests and `cfg` gates in source. | `crates/sdl`, `crates/xr`, `crates/render/Cargo.toml`, `crates/audio/Cargo.toml`, `crates/input/Cargo.toml`, `crates/look/Cargo.toml` |
| Desktop launcher | `launcher/` uses eframe/wgpu, runs on desktop, starts the game and updates from git. | Not built for Android. Setup/settings/preferences move to Kotlin screens. | `launcher/` (host only) |
| Android shell | Does not exist. | Gradle project, manifest, Kotlin activities, importer, touch overlay, assets/resources, JNI bridge. | new `android/` tree |
| Build tools | `sb4 build` builds desktop binaries, LAUNCHER and optional parts. | Keep it for host tools. Add a small Android build script or documented cargo-ndk + Gradle commands; no desktop launcher in the Android pipeline. | new `scripts/build-android.ps1`, `ANDROID_PORT_PLAN.md` |

## 6. Phase plan

Each phase has an acceptance gate. Do not start a later phase while an earlier gate fails. Check off steps as they are completed and record device/build results in section 10.

### Phase 0 - Baseline and device probe

Purpose: prove the local toolchain, the APK pipeline and the target phone before changing the engine.

- [ ] **0.1** Dot-source `scripts/android-env.ps1 -RequireTools`. Confirm all tools are on `D:` and free space is at least 25 GB.
- [ ] **0.2** Confirm the host checkout works without touching `C:`. Run `cargo build --release -p sb4`, then `cargo test -p sb4-input -p sb4-settings` (small, fast checks) and build the host game with `sb4 recompile`. Record the commands and results.
- [ ] **0.3** Build a minimal probe APK in `D:\StarshipAndroid\work\probe` (not committed) with a Kotlin `Activity` + `SurfaceView` and a Rust `cdylib`. The probe:
  - loads `libvulkan.so` with `ash`;
  - creates a `VK_KHR_android_surface` from the `Surface`;
  - prints API version, device name, driver version, queue families, surface capabilities/formats/present modes/current transform;
  - prints whether `VK_KHR_swapchain`, `VK_KHR_push_descriptor` and the required features are present;
  - prints `maxPushDescriptors`, `maxImageDimension2D`, `maxStorageBufferRange`, memory heaps, `samplerAnisotropy`, `dualSrcBlend`;
  - clears the Surface to a solid colour for a few frames.
- [ ] **0.4** Install the probe with `adb install -r` and run it on every target phone. Capture `adb logcat -s StarshipProbe`.
- [ ] **0.5** Record a go/no-go decision:
  - Go if Vulkan 1.3, `maxPushDescriptors >= 21`, `dualSrcBlend`, `samplerAnisotropy`, `swapchain` and `push_descriptor` all pass.
  - No-go if any required item fails. Either pick a supported test device or plan renderer changes (descriptor fallback or feature fallback) before going further.

Gate G0: a real phone displays the probe's clear colour and logs all required capabilities.

### Phase 1 - Make the Rust crates Android-compileable

Purpose: let `cargo ndk` compile every crate used by the game for `aarch64-linux-android`, with no SDL, OpenXR, desktop window or Windows-only dependency.

- [ ] **1.1** Add Android target flags to `game/.cargo/config.toml`:

```toml
[target.aarch64-linux-android]
rustflags = ["-C", "link-arg=-Wl,-z,max-page-size=16384"]
```

Do not copy `target-cpu=x86-64-v3` or `apple-m1` to Android. `cargo-ndk` supplies the NDK linker and sysroot. Keep `CARGO_TARGET_DIR` on `D:`.

- [ ] **1.2** Compile gating per crate. Start with `cargo ndk -t arm64-v8a -P 31 check` for leaf crates, then move up:
  - `sb4-runtime`, `sb4-ps`/`ppc`/`gx`/`hd`/`formats`: no platform dependency expected; confirm first.
  - `sb4-settings`: add a process-wide data directory override (for example `set_data_dir(PathBuf)` backed by a `OnceLock`/lock). `Settings::default_dir()`, `default_path()`, `bundle_nand_dir()` and `texture_dump_dir()` use it on Android. Do not rely on `HOME`, `APPDATA` or `XDG_CONFIG_HOME`.
  - `sb4-perf`: add `cfg(target_os = "android")` stubs for `name_render_thread`/`start_sampler`; keep the overlay compiling. A `/proc` sampler can be added in Phase 9.
  - `sb4-hw`: cross-check with the NDK. `exi.rs` local time uses `libc::localtime_r` and `tm_gmtoff`; verify these compile and return the correct offset. Audit `cfg(unix)` blocks. In `crash.rs`, the `fault` signal handler uses Unix signal APIs and architecture-specific context reads; gate it out on Android if the bionic layout or libc bindings do not compile, and rely on Rust panic reporting plus logcat/files for v1. `saves.rs`/`nand.rs` must keep their atomic write and backup behavior.
  - `sb4-input`: put `mod sdl` and `Pads` SDL construction behind `cfg(not(target_os = "android"))`; on Android use an empty gamepad source until Phase 9. Add the touch module in Phase 6. Remove the `sb4-sdl` dependency for Android.
  - `sb4-look`: gate `sb4-sdl` to `not(any(windows, macos, android))`. Add an Android `monitors` platform that returns one "Device screen" (size/refresh passed from Kotlin) or hides monitor selection. Add an Android HDR stub returning `None`. Gate desktop launcher-only code and tests that need desktop displays. Hide desktop-only settings rows in Phase 8.
  - `sb4-audio`: gate the SDL backend to non-Android and add the AAudio backend from Phase 5. If a temporary stub is needed for an early compile check, write it clearly marked and replace it before any device test.
  - `sb4-xr`: exclude from Android. In `sb4-render`, put `mod vr`, `no_vr` fallback, Preview and VR branches behind `not(target_os = "android")` or a tiny Android stub, and remove `sb4-xr` from Android dependencies.
  - `sb4-render`: add the Android window backend and Vulkan changes from Phase 3; gate SDL window backend to `not(any(windows, macos, android))`. Gate `kits` to no-op behavior on Android (the existing non-Windows checks already skip kits; confirm the modules compile). Gate tests/examples that open desktop windows.
  - `sb4-sdl`: do not compile or link on Android. Check that no Android build graph pulls it in with `cargo tree --target aarch64-linux-android -i sb4-sdl`.
- [ ] **1.3** Confirm there are no unresolved imports or target-gated dependencies:

```powershell
Set-Location D:\StarshipAndroid\src
. .\scripts\android-env.ps1
cargo ndk -t arm64-v8a -P 31 check -p sb4-runtime -p sb4-settings -p sb4-input -p sb4-audio -p sb4-look -p sb4-render
```

The game crate itself is checked after Phase 2 creates the library target and generated code exists.

Gate G1: `cargo ndk ... check` passes for every engine crate on `aarch64-linux-android`, and host tests still pass.

### Phase 2 - Android Gradle project, setup UI and importer

Purpose: produce an installable APK shell with setup/settings screens and the game-file importer, before the game engine runs inside it.

Create `android/` in the repository:

```
android/
  settings.gradle.kts
  build.gradle.kts
  gradle.properties
  gradlew, gradlew.bat, gradle/wrapper/...
  app/
    build.gradle.kts
    proguard-rules.pro
    src/main/
      AndroidManifest.xml
      java/com/zwyft/starship/
        MainActivity.kt
        GameActivity.kt
        GameImporter.kt
        TouchControlsView.kt
        TouchLayout.kt
        GamePrefs.kt
        NativeBridge.kt
      res/
        layout/activity_main.xml
        layout/activity_game.xml
        drawable/ ... (overlay shapes, launcher icon)
        values/strings.xml, colors.xml, themes.xml
        xml/ ... (if needed)
      jniLibs/arm64-v8a/     (generated .so output, git-ignored)
```

- [ ] **2.1** Write the Gradle files. Pin AGP, Kotlin and Gradle wrapper versions to a mutually compatible set available to the local Gradle on `D:`. Keep dependencies minimal: Android framework views + Kotlin standard library; avoid Compose and AndroidX unless a concrete API needs them. Set `compileSdk`/`targetSdk` to the installed stable API (35+), `minSdk = 31`, `ndkVersion` to the installed r28+, `abiFilters += "arm64-v8a"`, Java/Kotlin target 17 (or 21 matching the JDK). Set `packaging.jniLibs.useLegacyPackaging = false` and `android:extractNativeLibs="false"`.
- [ ] **2.2** Manifest:
  - `android:screenOrientation="sensorLandscape"` on `GameActivity`;
  - `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|keyboard|navigation|density|uiMode"` to avoid destructive recreation for small configuration changes;
  - `GameActivity` fullscreen immersive sticky, keep screen on via `FLAG_KEEP_SCREEN_ON`;
  - `<uses-feature android:name="android.hardware.vulkan.version" android:version="0x00403000" android:required="true" />`;
  - `<uses-feature android:name="android.hardware.touchscreen" android:required="true" />`;
  - optional `android.hardware.gamepad` required=false;
  - no `INTERNET` permission; no broad storage permissions (SAF picker needs none); `VIBRATE` only if haptics are enabled.
- [ ] **2.3** `MainActivity` setup screen:
  - App title, game-files status (found/missing, size, file count), Import/Replace button, Delete game files button, Play button;
  - settings for internal resolution scale (50% / 75% / 100% of screen pixels), frame cap (30 / 60 / uncapped), language if changed after first run, volume, and touch overlay options;
  - link to Android app info / crash log if a previous session failed;
  - disabled Play button with a clear reason while game files are missing.
- [ ] **2.4** `GameImporter`:
  - `ACTION_OPEN_DOCUMENT_TREE` picker;
  - recursively enumerate documents with `DocumentsContract`/`ContentResolver`;
  - compute total source size where possible and require free space on the target volume with a safety margin;
  - copy with 1 MiB buffers into `getExternalFilesDir(null)/game-staging/`, preserving relative names (`sys/...`, `files/...`), showing bytes/files progress and allowing cancel;
  - write `.import-incomplete` while copying; on success validate markers and rename staging to `game/` (replace old `game/` only after staging is complete);
  - required markers: non-empty `sys/main.dol`, `sys/boot.bin`, `sys/bi2.bin`, `sys/fst.bin`, `sys/tmd.bin`, `sys/ticket.bin`, and `files/` directory. The engine additionally validates `DOL` entry point and title files when starting;
  - reject empty folders, selected `files/`-only folders (ask for the folder containing both `sys/` and `files/`), or folders without enough space;
  - cancel/error cleans staging and leaves any previous good `game/` untouched;
  - provide a "rescan" path for files copied by hand with `adb push` into `/sdcard/Android/data/com.zwyft.starship/files/game/`.
  - Keep saves in `filesDir/nand/`; replacing or deleting game files never touches saves unless the user also clears app storage.
- [ ] **2.5** `GameActivity` skeleton: `FrameLayout` with `SurfaceView` and `TouchControlsView` overlay, immersive mode, cutout/short-edge insets handling, `FLAG_KEEP_SCREEN_ON`, orientation sensor landscape. Wire lifecycle callbacks to `NativeBridge` stubs.
- [ ] **2.6** Add `.gitignore` entries for `android/.gradle/`, `android/local.properties`, `android/**/build/`, `android/app/src/main/jniLibs/`. Never commit `local.properties`, keystores or generated `.so`.
- [ ] **2.7** Build and install the shell with a temporary no-op native library stub only if needed to verify packaging, then confirm:
  - `gradlew.bat --no-daemon assembleDebug` produces `android/app/build/outputs/apk/debug/app-debug.apk`;
  - `adb install -r` succeeds;
  - setup screen opens, picker opens, a small test folder imports and shows the correct size and count;
  - cancelling an import leaves the old game folder intact.

Gate G2: the app installs, the setup screen works, and import/cancel/replace behave correctly with a real folder (test with a small synthetic tree first, then the real extracted data).

### Phase 3 - Native window, Vulkan Android surface and lifecycle

Purpose: show the game frame on the phone and survive surface and Activity lifecycle changes.

- [ ] **3.1** Refactor `game/app` into a reusable library plus thin desktop binary:
  - `game/app/Cargo.toml`: keep `[[bin]] name = "sb4-game"`; add `[lib] name = "sb4_game" crate-type = ["cdylib", "rlib"]`;
  - move module declarations and shared startup steps into `src/lib.rs` (or a `startup` module). `main.rs` keeps CLI parsing and calls the shared start function. Do this refactor on the host first and re-run the host smoke build before adding JNI;
  - define a `LaunchConfig` with explicit `disc_dir`, `nand_dir`, `data_dir`, `cache_dir`, `settings_path`, game version constants and Android defaults. On Android there is no command line, no `current_exe`, no checkout lookup and no `find_disc`/`find_nand` search;
  - keep the `sb4_hw::GuestOs` addresses, DOL entry check, machine install, texture replacement/messages startup, HD/texture-pack setup (off on Android), audio setup, renderer options, guest thread spawn and delayed finish-save logic. Reuse the existing startup sequence rather than duplicating it;
  - set log forwarding: redirect native stderr or change the runtime `eprintln!` path so lines reach logcat under tag `Starship` (also keep a rolling log file in `cacheDir` if useful). Verify with `adb logcat -s Starship`.

- [ ] **3.2** Android renderer backend `crates/render/src/window/android.rs`:
  - `#[cfg(target_os = "android")] mod android;` and select it as `platform` on Android; keep the SDL selection for Linux only.
  - `Platform` state: `window` pointer (`ANativeWindow*` as `usize`), client pixel size, refresh rate (Hz passed from Kotlin), paused/minimised flag, owning thread id, event queue + mutex/condvar. Implement the same methods `mod.rs` expects: `client_size`, `is_minimised`, `set_title` (log/no-op), `hide` (no-op), `monitor_device` ("Android"), `refresh_rate`, `place` (no-op/monitor name), `native_window`, `register`.
  - JNI lifecycle entry points push events: `SurfaceCreated`, `SurfaceChanged`, `SurfaceDestroyed`, `Pause`, `Resume`, `MenuPointer`, `MenuClick`, `MenuToggle`, `Back`, `Spin`, `Exit`. Use a condvar to wake the render thread on `Wake::Frames`, `Wake::Exit`, `Wake::Settle`, `Wake::Place`, `Wake::Close` and on UI events. On the render thread drain events and call the existing `with_app(App::draw_pending)`, `with_app(App::tick)`, `shutdown`, `settle_now`, `menu_pointer`, etc.
  - `create(options)` waits for the first valid Surface (or the JNI layer calls `nativeStart` only after `surfaceCreated`; pick one flow and enforce it). Build `Platform`, then call existing `finish_create(&options, platform, /*framed*/ false, /*exclusive*/ false, refresh_rate, "Android")`. Force window mode to fullscreen/covering and SDR.
  - `Display::run` is the render thread loop: process UI events, draw pending frames, run `App::tick` and sleep on the condvar until the next tick/event. Do not call `std::process::exit` while the UI thread is waiting; follow the exit design below.
  - `leave_fullscreen`/`end_now` equivalents are no-ops or move to exit handling.
- [ ] **3.3** Vulkan surface and device changes (`gpu.rs`, `renderer.rs`):
  - `NativeWindow::Android { window: usize }` (raw `ANativeWindow*`), `Send`/`Sync` as for other handles;
  - extension `ash::khr::android_surface::NAME`;
  - `make_surface`: `ash::khr::android_surface::Instance::new(entry, instance).create_android_surface(&vk::AndroidSurfaceCreateInfoKHR::default().window(window as *mut c_void), None)`;
  - `load_vulkan` on Android uses `libvulkan.so` (not `libvulkan.so.1`). Load it with `ash::Entry::load_from` or libloading and return a clear error if missing;
  - stop probing/adding ray tracing extensions on Android (`SB4_RAY_TRACING` irrelevant), skip Reflex/low-latency, present wait (optional; can keep if offered), full-screen exclusive, HDR metadata, portability subset, kits, and `VK_EXT_swapchain_colorspace`/10-bit/HDR paths. `Wanted::Sdr8` only;
  - physical device selection on Android: only one real GPU is normally present; reject `VkPhysicalDeviceType::CPU` and devices without present support; log name/API/driver for diagnostics. Prefer nothing by discrete/integrated scoring;
  - query and enforce limits **before** creating the device: `maxPushDescriptors >= 21` (`VkPhysicalDevicePushDescriptorPropertiesKHR`), `dualSrcBlend`, `samplerAnisotropy`; clear error text if any fails. Log `maxImageDimension2D`, `maxStorageBufferRange`, `maxMemoryAllocationSize` and heap sizes for tuning;
  - `Renderer::resize(w, h)` and swapchain recreation are already present. Add an explicit path for Surface loss/recreation:
    - new `Gpu::set_window(NativeWindow)` to replace the stored window pointer;
    - new `Gpu::drop_surface_objects()` or equivalent that, with the GPU idle and swapchain destroyed, destroys only the `VkSurfaceKHR` and marks it null;
    - `Renderer::release_surface()`: wait idle, destroy swapchain, drop the surface, set window size to `(0, 0)` and mark `surface_lost`/recreate state so rendering is a no-op with no swapchain;
    - `Renderer::attach_surface(window, w, h)`: store the new `NativeWindow`, resize, recreate surface + swapchain;
    - `recreate_swapchain_now` must handle the "no surface" state without trying to call `remake_surface()` on a null/unattached window.
  - Swapchain and transform checks:
    - `create_swapchain` already sets `pre_transform(caps.current_transform)` and `composite_alpha(OPAQUE)`. Check `caps.supported_composite_alpha`; Android should support OPAQUE. Pick present mode FIFO when vsync is on (default on Android); support IMMEDIATE/MAILBOX only for uncapped modes if offered.
    - Capture `ANativeWindow_getWidth/Height` and the surface's box/transform on the device. Confirm whether the surface reports landscape dimensions (e.g. 2400x1080) or native-orientation dimensions with a 90/270 transform. Make `Platform::client_size`, the swapchain extent, renderer letterbox and touch coordinate mapping all agree. If `caps.current_transform` is non-identity, either report the post-transform (user-visible) size for rendering with the matching extent/pre-transform handling, or rotate input coordinates by the inverse transform. Validate with both landscape orientations (0 and 180 degree flip).
    - Set `ANativeWindow_setBuffersGeometry` only if needed after measuring; do not fight SurfaceFlinger's default dimensions blindly.
    - Refresh rate comes from Kotlin (`Display.Mode.refreshRate`); pass it on `surfaceChanged` and update `Platform::refresh_rate`. Pacing defaults: vsync on, 60 Hz cap on 60 Hz panels, or uncapped/30 option.
  - Add startup compatibility diagnostics to logcat: Vulkan API, device name, driver, surface format, present mode, image count, extent, transform, `maxPushDescriptors`.
- [ ] **3.4** JNI bridge methods (see section 7 for the contract). Use `jni` crate (or raw JNI FFI) and NDK functions; cache `JavaVM`, method IDs and a global ref to the current Activity in `JNI_OnLoad`/`nativeStart`. All UI-thread JNI entry points only update native state/enqueue events and return immediately, except `nativeSurfaceDestroyed`, which waits for a bounded acknowledgement from the render thread before releasing the `ANativeWindow` reference. Native-to-Java callbacks must attach native threads with `AttachCurrentThread`/`DetachCurrentThread`, or use a Java-created callback Handler on the UI thread.
- [ ] **3.5** Surface and window ownership:
  - In Kotlin `SurfaceHolder.Callback.surfaceCreated(surface)`: call `NativeBridge.surfaceCreated(surface, width, height, refreshHz)`; in native, `ANativeWindow_fromSurface(env, surface)` acquires a reference; store pointer and size, signal the render thread.
  - `surfaceChanged(...)`: update size/refresh, enqueue resize; do not create a second window reference.
  - `surfaceDestroyed(...)`: call `NativeBridge.surfaceDestroyed()`. Native enqueues a destroy event and blocks until the render thread has stopped using the surface: set minimised/paused, wait GPU idle, destroy swapchain and surface, clear window pointer, ack. Then release the `ANativeWindow` reference and return. After this returns, no Vulkan call may touch the old window.
  - Next `surfaceCreated` gets a fresh `ANativeWindow` pointer; render thread attaches it, recreates surface + swapchain, and redraws.
  - Keep the game clock held and audio hushed while there is no surface or while the Activity is paused.
- [ ] **3.6** Pause/resume/exit:
  - `onPause` → `nativePause()`: release all touch state, call `focus(false)`/hold path (force pause even if desktop `play.in_background` is enabled; hide that setting), hush audio, call `sb4_hw::finish_saving()`. Android must treat background as pause by default.
  - `onResume` → `nativeResume()`: request audio focus, call `focus(true)`, resume rendering once a Surface exists.
  - `onDestroy`: if `isFinishing`, call `nativeShutdown()`; otherwise the system is tearing down or recreating; make sure all saves are flushed on pause already.
  - Native exit/restart: `sb4_render::exit(code)`/`App::fail` must not call `std::process::exit` directly on Android. Instead: release renderer safely, call `host.before_exit()` (finish saves), invoke Kotlin `onNativeExit(code)` on the UI thread, and let `GameActivity` finish/remove the task. "Restart Game" relaunches `GameActivity` (or the process) after save handover. Do not call `hide()`/`_exit` while JNI frames or the UI callback are still active.
  - Crash reports/crashes folder: configure `sb4_hw::crash` with `filesDir/crashes`; on next start, show a small "previous session ended with an error" notice. If signal handlers are disabled on Android, still write Rust panics and fatal renderer errors to files/logcat.
- [ ] **3.7** Test first frame with a stub/dummy frame or the real engine as soon as the library links. Confirm:
  - clear/black screen then game picture on the phone;
  - no validation errors in logcat;
  - Home then return restores rendering;
  - screen off/on restores rendering;
  - 180 degree rotate keeps picture upright and touch coordinates correct;
  - repeated Home/return 20 times does not leak surfaces/swapchains or crash.

Gate G3: the game renders on the phone, and a 20-cycle pause/resume/surface-destroy stress test finishes without crash, ANR or Vulkan device loss.

### Phase 4 - Start the real game from Android paths

- [ ] **4.1** Wire `LaunchConfig` to the imported paths: `disc = getExternalFilesDir(null)/game`, `nand = filesDir/nand`, `data_dir = filesDir`, `settings_path = filesDir/settings.toml`, `cache_dir = cacheDir`.
- [ ] **4.2** Write/load Android defaults:
  - start from existing `Settings::default()`/`settings.toml`;
  - Android defaults: fullscreen, aspect automatic, internal scale 0.75 (or 0.5 on low-RAM devices; expose 50/75/100%), MSAA 1, vsync on, frame cap 60, interpolation on, anisotropy from settings (default off/1-4 as measured), HD pack off, path tracing off, upscalers/frame generation/reflex off, HDR off, VR off, touch enabled, prompt style Wii, language from app preference;
  - override fields from Kotlin-provided preferences and save to `settings.toml` only after load/sanitize; the engine settings menu can still edit its supported fields.
- [ ] **4.3** Keep all host/desktop behavior unchanged. Only Android uses explicit paths and Android defaults.
- [ ] **4.4** Confirm title screen boots from imported files on a real phone, with logcat startup milestones (`[start] ...`). Capture a screenshot for comparison with desktop.

Gate G4: title screen and file select boot on device with the user's own imported game files.

### Phase 5 - Audio through AAudio

- [ ] **5.1** Add `crates/audio/src/aaudio.rs` and select it on Android in `crates/audio/src/output.rs`. Link `aaudio` (and `log` for errors). Keep the existing `Feeder`, `Queue`, `Shared`, `Awake`, `Speaker` and oneshot mixing code unchanged.
- [ ] **5.2** Open an AAudio output stream:
  - builder: direction OUTPUT, sharing mode SHARED, format FLOAT32, stereo (2 channels), sample rate unspecified or 48000; performance mode LOW_LATENCY with fallback to NONE; data callback and error callback;
  - read back actual sample rate/channel count and create `Feeder` for the actual rate;
  - data callback fills float frames via `shared.brief(&mut feeder)`, `feeder.fill(&mut queue, frames)` (rear folded to stereo on phones; optionally 4-channel when a device reports rear channels later), speaker mixes, `awake.over`; never blocks on long locks; output uses 2 channels unless 4 is explicitly supported and tested;
  - error callback sets a disconnected flag; audio thread reopens on disconnect/device change (wired headset, Bluetooth, speaker) with short backoff;
  - `devices()` returns one logical Android output ("Device output") or is hidden in the menu; `Output::device` reports that name;
  - volume/effects/hush/play/push/speaker APIs keep their existing signatures.
- [ ] **5.3** Audio focus and lifecycle: request audio focus in `GameActivity` on resume and abandon on pause; pause/hush via the existing hold path on pause; start/resume stream on resume. Do not keep playing game audio in the background.
- [ ] **5.4** Verify on device and through logcat:
  - title music, sound effects, remote speaker sounds (e.g. Star Pointer/speaker cues) play;
  - no crackle or dropouts after 5 minutes;
  - plugging/unplugging a headset keeps audio working;
  - volume buttons change media volume, app volume setting scales output;
  - Home/return pauses audio and resumes cleanly;
  - mute/silent switch behavior is acceptable (media stream).

Gate G5: continuous audio for 5 minutes including a headset switch, with no stalls or gaps reported that do not also exist on desktop.

### Phase 6 - Touch input and overlay

- [ ] **6.1** Add `crates/input/src/touch.rs` with a small thread-safe state:
  - `TouchState { buttons: u32, stick: [f32; 2], pointer: Option<[f32; 2]>, spin: bool / pending_shake }`;
  - `set(buttons, stick, pointer_px? or normalized, client_size)`, `release_all()`, `spin_once()`;
  - a pointer position kept as last valid picture coordinate (default `[0.0, 0.0]`) so menus always have a cursor even before the first touch; lifting a finger keeps the pointer where it is, like a gamepad/mouse pointer;
  - remember client pixel size and aspect, or let the window layer convert raw pixels with `picture_point`/`page_point` so there is one mapping implementation.
- [ ] **6.2** Merge touch in `Host`:
  - add `touch: TouchState` (and `touch_enabled`/platform flag) to `Host`;
  - in `sample()`: when focused and not in menu, OR touch buttons into `remote.buttons`, use the touch stick when its magnitude is larger than the mapped stick (on Android it is the only stick), take `pointer` from touch's last position, consume the pending shake into `remote.shake` (or call `tap_shake`), and do not let desktop mouse/keys override touch;
  - ensure `scripted_only` and existing tests are not affected; expose `touch_enabled` via runtime configuration, not through scripted functions;
  - `hold_changed()`/`menu_open`/focus loss must clear or ignore held touches and pending spin so buttons never stick after pause/menu;
  - prompts: configure `PromptStyle::Wii` for Android defaults so the game's own Wii Remote/Nunchuk art matches; device tracker remains stable;
  - set `pointer_source` handling so touch works regardless of the desktop mouse/stick preference, and `mouse_points()` is false on Android unless the menu needs a cursor.
- [ ] **6.3** JNI touch API (single call per MotionEvent is enough; 60 calls/s):
  - `nativeSetTouch(buttons: Int, stickX: Float, stickY: Float, pointerActive: Boolean, pointerX: Float, pointerY: Float)` where pointer coordinates are client pixels (or normalized picture coordinates computed in Kotlin against the view and current surface aspect); stick vector is x right, y up in the unit circle; buttons use the named bit constants shared with Kotlin (document them in `TouchControlsView.kt` and `touch.rs`);
  - `nativeSpin()`: one spin/shake pulse on press (edge-triggered in the overlay, not repeating while held);
  - menu mode: when the game settings menu is open, Kotlin hides game buttons and sends pointer events to `nativeMenuPointer(action, xPx, yPx)` (hover/moved, primary down/up, gone); native converts pixels to page points with the existing `page_point` and feeds `menu_pointer`, or calls the existing mouse/menu helpers on the render thread;
  - `nativeToggleMenu()`, `nativeBack()`, `nativeMenuClosed()` wiring via native→Java callback `onMenuChanged(open)`.
- [ ] **6.4** Implement `TouchControlsView` (custom `View`, or a `FrameLayout` with one custom view drawing everything):
  - Draw translucent circles/rounded rectangles using `Canvas`; use dp sizes scaled by a user scale setting and respect display cutouts via `WindowInsets`/safe insets. Colors adapt for contrast; no game assets required.
  - Touch zones and pointer IDs:
    - left thumb stick: a dynamic circular zone; touch down sets the base near the initial touch (clamped inside the zone), drag vector normalized by radius (e.g. 72 dp) to unit circle, deadzone ~0.12-0.15, returns to center on lift; uses one tracked pointer ID;
    - right/action buttons: A (large), B, SPIN; track each pointer ID on its button; a button stays held if the finger slides within a small slop or leaves? Choose: release when finger leaves the button (standard) and cancel on `ACTION_CANCEL`/window focus loss; keep multi-touch independent;
    - Z and C near the left stick (Z upper, C lower or convenient), D-pad as four separate directional buttons, small +, -, 1, 2 buttons in a compact top-right cluster; Menu button (settings/pause) and Back handling;
    - pointer area: any touch not started on a control becomes the pointer finger; map finger position to picture coordinates through the same letterbox as the renderer. Only one pointer finger at a time; a second free finger on the picture moves the pointer too (latest wins) or is ignored except for future gestures. On lift, keep last pointer. Do not fire pointer events while the touch is on a button.
  - Left-handed mode mirrors left/right clusters; opacity slider 20-100%; scale; hide overlay toggle (small tab to bring back); optional "show extra buttons" hides 1/2/-/+ if desired (default show all for full game support; an edit/rearrange mode is post-v1).
  - Haptics: light `performHapticFeedback` on button press when enabled; optional `Vibrator` for rumble is post-v1.
  - Back button: if in-game settings menu is open, close it; otherwise open it. Do not exit the app on the first Back press while a game is running; Quit Game lives in the menu.
  - On `onPause`, `onStop`, surface loss, or menu opening: cancel all active pointers and call `nativeReleaseTouch()` once; rebuild state on resume.
- [ ] **6.5** Touch layout spec (default, landscape). Coordinates are relative to the 16:9/wide picture and should stay inside safe insets:

| Control | Action | Default place | Gesture |
|---|---|---|---|
| Pointer | Wii Remote IR pointer | Anywhere on the picture not on a control | Drag; absolute mapping; last position kept after lift |
| A | Jump / confirm | Lower right, largest button | Hold |
| B | Star Bits / trigger | Right of/below A, medium button | Hold |
| SPIN | Spin attack (`tap_shake`) | Upper-left of A or above B | Tap (edge) |
| Z | Nunchuk trigger / crouch | Lower left, above/inside stick zone edge | Hold |
| C | Centre camera | Lower left, near Z | Tap |
| Left stick | Nunchuk stick | Lower-left thumb zone | Drag vector, deadzone |
| D-pad | Camera / menus | Left of A / upper-right thumb area | Four separate directional holds |
| + | Pause | Top-right small cluster | Tap |
| - | Map / secondary | Top-right small cluster | Tap |
| 1, 2 | Secondary remote buttons | Top-right small cluster | Hold/tap |
| Menu | In-game settings/pause (F2 equivalent) | Top-right corner or edge tab | Tap; switches overlay to menu-pointer mode |
| Back | Android Back | System / gesture bar | Toggles menu; closes menu when open |

Tune positions on a real phone with both thumbs. A, B, stick and pointer must be reachable simultaneously. The overlay must never cover the whole screen with a blocking touch layer: touches on the open picture go to the pointer, only control hit boxes consume their touches.
- [ ] **6.6** Tests:
  - unit test `touch.rs` mapping/merging (buttons OR, stick magnitude, pointer retention, spin pulse consumed once, release clears state, menu/focus suppression);
  - host test for mapping raw view pixels through `picture_point`/`page_point` at 16:9, 20:9, 4:3 letterbox and 180-degree orientation;
  - on-device multi-touch test: hold stick + drag pointer + hold A + tap B/SPIN simultaneously; verify no stuck buttons after lifting in any order.

Gate G6: first level is playable start to finish with touch only. A tester reaches at least the first galaxy, jumps, moves, spins, points, uses Star Bits, opens/closes the menu, and pauses/resumes without a stuck input.

### Phase 7 - In-game menu, settings and desktop-row hiding

- [ ] **7.1** Touch menu operation:
  - Menu button toggles the existing egui settings menu through the same `Menu::toggle` path as F2; while open, the game clock is held (existing behavior), touch game inputs are ignored and cleared, and overlay buttons are hidden.
  - In menu mode, finger down = primary click at page point, drag = pointer move, lift = release; add a visible touch Back arrow/button injected into the overlay or handled as Android Back to close the menu.
  - `onMenuChanged(open)` callback from native to Kotlin switches overlay modes. Native must not call this while holding internal locks that the UI can call back into.
  - Check sliders, lists, tabs, scroll and on-screen keyboard text fields if present (menu is egui; a drag from a slider must not turn into a click on release).
- [ ] **7.2** Hide or disable desktop-only settings rows on Android using a platform capability flag set at startup:
  - Display: monitor selection, window mode, resolution/refresh mode lists, HDR on/off/calibration, color depth/10-bit; keep aspect/HUD/brightness if relevant SDR options, but test that changing aspect works in fullscreen on Android.
  - Graphics: upscalers, quality/frame generation, Reflex, path tracing, DLSS/FSR/XeSS notes; HD pack rows (unless a pack is later supported); keep MSAA? Hide MSAA and anisotropy only if they are start-up-only and confusing; internal resolution, filtering, vsync/frame cap, interpolation, sharpening, line blend, texture filter/performance overlay can stay if they work on Android.
  - Audio: output device list (one entry) or hide device selection; keep volume/effects/speakers (speakers folded to stereo; hide surround if not supported).
  - Controls: keyboard/mouse/gamepad rebinding rows are not useful without those devices; keep touch overlay settings in Kotlin prefs. At minimum hide rows that would let the user bind impossible inputs.
  - VR/updates/launcher-only rows: hidden.
  - The settings file must remain compatible with desktop; hidden fields keep their defaults.
- [ ] **7.3** Verify "Quit Game" from the menu: saves, callbacks, Activity finishes cleanly, process is not left with a running guest/audio thread. "Restart Game": app restarts the engine/activity and returns to title with saves kept.

Gate G7: the in-game menu is fully usable with touch, desktop-only rows are gone, quit/restart are clean.

### Phase 8 - Android UI polish and app integration

- [ ] **8.1** MainActivity settings persist in SharedPreferences, plus engine `settings.toml`; changing options updates the next launch (and values the in-game menu can change live).
- [ ] **8.2** UI details:
  - app icon, theme/colors, clear setup instructions ("Select the extracted game folder that contains sys and files");
  - storage summary (game size, free space); progress notification/Spinner while importing; keep the screen on during import;
  - error dialogs with actionable text (missing files, import cancelled, no space, unsupported GPU, crash log path);
  - first-run flow: Import -> validation -> Play;
  - handle configuration changes during import (lock orientation or retain the Activity; do not silently lose a running copy — either continue in a retained coroutine/thread or cancel and clean staging safely);
  - on-device logs/export: optional "Share log" button using a FileProvider, no broad permissions.
- [ ] **8.3** Display/insets: edge-to-edge immersive sticky, hide system bars, re-hide after transient bars, use cutout safe insets for controls and menu hit areas; handle 180 degree rotation without losing pointer state.
- [ ] **8.4** Battery/thermal: keep screen on during play; pause game clock in background; don't hold wake locks in background; release audio focus.

Gate G8: setup-to-play flow is clear for a new user with no adb instructions beyond installing the APK and having their extracted files on the phone.

### Phase 9 - Performance, memory and compatibility tuning

- [ ] **9.1** Add an Android performance sampler: CPU time per thread from `/proc/self/task/*/stat` (same idea as `crates/perf/src/system.rs`'s Linux module) and memory from `/proc/self/status`/`smaps_rollup`; GPU load can stay unknown/estimated. If `/proc` is restricted, keep the existing renderer-side frame timing.
- [ ] **9.2** Measure on the target devices:
  - startup to first frame, title screen, file select, first level, a busy level;
  - average FPS, 1% low, frame time graph via the overlay and logcat;
  - process RSS/PSS, GPU memory budget, crash logs;
  - battery/thermal after 20 minutes.
- [ ] **9.3** Tuning:
  - choose default internal resolution scale per device class (e.g. 0.5 low-end, 0.75 default, 1.0 option);
  - 60 Hz vs 30 FPS cap; interpolation on/off if it hurts mobile frame pacing;
  - renderer memory: check `Allocator` block sizes, staging buffer thresholds, texture cache limits and pipeline cache behavior under mobile memory limits; do not add ad hoc behavior unless measured;
  - avoid costly desktop invariants on Android: no present-wait spin, no path tracing, no ray tracing queries, no upscaler kits, no HDR metadata, no exclusive fullscreen;
  - pin heavy game/render threads to performance CPU cores only if profiling shows scheduler migration problems and it is stable across devices; correctness and thermal behavior come first;
  - verify process size and APK/lib size. If `libsb4_game.so` is very large, evaluate `lto = "thin"`, `codegen-units`, and stripping symbols in release; keep generated code correct and test startup time after changes.
- [ ] **9.4** Compatibility matrix:
  - at least one Adreno (Snapdragon), one Mali (Exynos/MediaTek/Dimensity) and, if available, one Xclipse device;
  - Android 12, 13, 14, 15+ as available;
  - devices with 8 GB RAM and one with 6 GB or less;
  - 60 Hz and 120 Hz displays; 16:9, 19.5:9/20:9; punch-hole and wide notch.
- [ ] **9.5** Unsupported device handling: before starting the game, a native `probe()` call (or first renderer init result) reports exact missing requirements; MainActivity shows a readable message with the device GPU name/API and disables Play. Log the full report to a shareable file.

Gate G9: at least 30 FPS average in the first level on the minimum supported test phone and 60 FPS on the primary flagship (or a documented lower internal scale that is still playable), with 20 minutes stable and no device loss.

### Phase 10 - Verification, packaging and handover

- [ ] **10.1** Build and verify release artifact:

```powershell
Set-Location D:\StarshipAndroid\src
. .\scripts\android-env.ps1 -RequireTools
Set-Location D:\StarshipAndroid\src\game
cargo ndk -t arm64-v8a -P 31 -o D:\StarshipAndroid\src\android\app\src\main\jniLibs build --release -p sb4-game
Set-Location D:\StarshipAndroid\src\android
.\gradlew.bat --no-daemon assembleRelease
```

  - Create a release keystore under `D:\StarshipAndroid\keystores\` (never commit it; back it up). Configure signing through `keystore.properties` outside git or environment variables.
  - Verify with `apksigner verify --verbose --print-certs <apk>` and `zipalign -c -P 16 4 <apk>`.
  - Inspect APK contents: one `arm64-v8a` native library, no `sys/`, `files/`, `game/code`, keys, saves, or extracted game data. Check the final APK size and record it.
  - Copy the APK to `D:\StarshipAndroid\artifacts\Starship-<version>-android-arm64.apk` and write `SHA256SUMS.txt` beside it.
- [ ] **10.2** Run the manual test matrix below on real hardware and record pass/fail with device names/Android versions.
- [ ] **10.3** Re-run host regression checks required by the changes: `cargo build --release -p sb4`, host game build with generated code, focused tests for touched crates (`sb4-input`, `sb4-settings`, `crates/render` tests that do not need a window/GPU, `sb4-audio` unit tests). Do not skip failures because they are "only desktop"; fix regressions.
- [ ] **10.4** Update `README.md` with an "Android" section: supported devices/API, bring-your-own-game import instructions, install `adb install -r`, build steps on `D:`, known limitations (no HD pack/controllers/v1+ features), logcat commands, data locations. Add a short note that cloud-contributed Android work was planned here and executed locally on `D:`.
- [ ] **10.5** Update this plan's checkboxes and record the final device matrix and measured results in section 10. License/notice: project code stays GPL-3.0-or-later; game files are the user's own and must never be redistributed.

## 7. JNI and native lifecycle contract (reference for Phases 3 and 6)

Kotlin `NativeBridge` object (package `com.zwyft.starship`) loads `sb4_game` via `System.loadLibrary("sb4_game")` and declares native methods. Exact method names can be registered in `JNI_OnLoad` or use the standard `Java_com_zwyft_starship_NativeBridge_*` names.

UI thread → native (non-blocking unless noted):

| Method | Purpose |
|---|---|
| `nativeStart(discDir, nandDir, dataDir, cacheDir, settingsPath, language, scalePercent, frameCap, refreshHz)` | Validate config, start renderer/engine threads, wait for Surface events. Must not block UI. |
| `nativeSurfaceCreated(surface: Surface, width: Int, height: Int, refreshHz: Float)` | Acquire `ANativeWindow` reference from `Surface`; signal render thread. |
| `nativeSurfaceChanged(width: Int, height: Int, refreshHz: Float)` | Enqueue resize/refresh update. |
| `nativeSurfaceDestroyed()` | Enqueue surface loss; wait for render thread acknowledgement (bounded) before returning so Kotlin can release the Surface. |
| `nativeSetTouch(buttons, stickX, stickY, pointerActive, pointerXPx, pointerYPx)` | Update game touch state; called on down/move/up/cancel. |
| `nativeSpin()` | Queue one shake pulse. |
| `nativeReleaseTouch()` | Clear buttons, stick, pointer-active and pending spin (pause, menu, focus loss). |
| `nativeMenuPointer(action, xPx, yPx)` | Menu-mode hover/click/lift when the settings menu is open. |
| `nativeToggleMenu()` | Open/close the in-game settings menu (same as F2). |
| `nativeBack()` | Close menu if open, else toggle it open. |
| `nativePause()` / `nativeResume()` | Activity lifecycle; hold/unhold, hush, audio focus, touch release, save flush. |
| `nativeShutdown()` | Orderly exit for `finish()`; join/release renderer, audio, guest. |

Native → Kotlin (called on UI thread through a Handler or attached native threads):

| Callback | Purpose |
|---|---|
| `onNativeReady()` | First frame/renderer ready; hide loading spinner. |
| `onNativeError(message: String)` | Show readable error dialog; include logcat/crash file hint. |
| `onNativeExit(code: Int)` | Game asked to quit/restart; finish or relaunch Activity after saves are complete. |
| `onNativeMenuChanged(open: Boolean)` | Switch touch overlay between game controls and menu-pointer mode. |
| `onNativeCrashed()` | Optional; next-launch crash notice can be read from files instead. |

Thread rules:

- Only the renderer thread touches `window::App`, `Renderer`, `Gpu`, `Gpu::surface` and the swapchain.
- JNI UI calls never call `with_app` directly from the UI thread; they enqueue and notify.
- Native callbacks to Java must attach to the JVM; do not call Java while holding `APP`/renderer/input locks.
- `ANativeWindow*` reference counting: one acquire per `surfaceCreated`, one release after `surfaceDestroyed` acknowledgement. Never use the pointer after release.
- `sb4_hw` guest threads continue to run under the global CPU lock; Android pause holds the guest clock via the existing `sb4_runtime::clock::set_held`/`sb4_hw::set_held` path. `finish_saving()` runs before process teardown.

## 8. Manual test matrix (real devices)

Record for each device: model, SoC/GPU, Android version, RAM, display size/refresh, Vulkan API, driver, maxPushDescriptors. Pass/fail each row.

| Area | Test | Pass condition |
|---|---|---|
| Install | Fresh install debug/release APK on arm64 phone | Installs; launches to setup |
| Setup | Import real extracted data; cancel mid-copy; replace game data | Valid import plays; cancel leaves old data; replace keeps saves |
| Validation | Pick folder missing `sys/`, missing `files/`, empty folder, insufficient space | Clear error; no partial `game/` left |
| Boot | Launch with imported data | Title screen within expected time; no missing-file errors |
| Core play | File select -> first level | Playable at target FPS; correct picture and aspect |
| Touch | Pointer, A, B, SPIN, Z, C, D-pad, +, -, 1, 2 | Each reaches the correct game action |
| Multi-touch | Stick + pointer + A + B/SPIN at once; lift in different orders | All work independently; no stuck inputs |
| Ergonics | 16:9, 20:9, notch/cutout, 180 degree rotation | Controls reachable and inside safe area; pointer accurate |
| Overlay | Opacity/scale/left-handed/hide; pause clears touches | Settings apply; returning shows no held button |
| Menu | Open via touch Menu; click tabs/lists/sliders; Back; Quit; Restart | Menu navigable; quit clean; restart returns to title with saves |
| Audio | Music, effects, speaker sounds; volume; headset plug/unplug; Home/return | Audio works, resumes, no long gaps beyond desktop baseline |
| Lifecycle | Home/return x20; screen off/on; task switch; lock/unlock | No crash/ANR; rendering returns; saves flushed |
| Surface stress | Rapid Home/return and rotations; 20 cycles | No Vulkan device loss; no surface leak |
| Saves | Create/modify save; force stop; reboot; relaunch | Save loads with correct date/content |
| Background kill | Pause, force stop process, relaunch | Last completed save intact; crash notice if applicable |
| Unsupported GPU | Device or forced path without Vulkan 1.3/features | Readable error; no hard crash |
| Performance | First level 10 minutes; busy scene; thermal 20 minutes | Meets FPS target; no throttling crash; memory stable |
| Size/storage | Inspect APK; check data dir; delete game files | No game data in APK; delete reclaims game storage and keeps saves/settings |
| Regression | Host builds/tests | Desktop targets still build and tests pass |
| Offline | Airplane mode full session | Everything works; no network required |

## 9. Risks and mitigations

| Risk | Likelihood on Android | Mitigation / gate |
|---|---|---|
| Test phone lacks Vulkan 1.3 or required features | Medium | Phase 0 probe gate; list supported devices; clear in-app error. |
| `maxPushDescriptors` below 21 | Medium | Probe and enforce >= 21. If a target device offers fewer, implement a descriptor-pool fallback for the 21-write layout before claiming support. |
| Mobile GPU is too slow for the desktop renderer | Medium-high | Lower internal resolution scale, MSAA 1, 60/30 cap, measure and tune Phase 9. Vulkan 1.3 hardware is generally modern flagship-class; set honest minimum requirements. |
| Surface loss / lifecycle crash | Medium-high | Explicit surface state machine, ack before release, 20-cycle stress test, no Vulkan calls after destroy. |
| Process killed or ANR while UI waits | Medium | JNI calls non-blocking; bound surface-destroy wait; save flush on pause; no long locks around callbacks. |
| APK/native library size and build time | Medium | Generated code is large. Measure release `.so`; strip symbols/thin LTO if needed; arm64 only. Do not build hd-pack. |
| Import takes long or fails on large trees | Medium | Streaming copy with progress, staging folder, cancellation, free-space check, rescan path, validated markers. |
| Touch controls feel poor/unusable | Medium | Real-device ergonomic tuning; multi-touch tests; layout settings (scale/opacity/left-handed); pointer accuracy through exact letterbox mapping. |
| Audio glitches/device switching | Medium | AAudio native-rate stream, error callback reopen, 5-minute + headset-switch tests, no blocking in callback. |
| Panel transform/letterbox mapping bug | Medium | Probe `currentTransform`; test both landscape orientations; share pixel-to-picture mapping code and unit tests. |
| Accidental `C:` writes | Medium if env not used | Always dot-source env script; `-RequireTools`; audit C: free space before/after; no installers on defaults. |
| Missing MSVC linker on local machine | Medium | Check before setup; install Build Tools to D: if possible, or import WSL2 distro on D: as fallback. Never fill C:. |
| Game data/key mishandling | Low but important | Never commit/extract game files into repo; importer copies only user-chosen local files; APK content check in Phase 10. |

## 10. Execution log (fill on local machine)

| Date | Phase / step | Device / tool version | Result | Notes |
|---|---|---|---|---|
| | | | | |

## 11. Immediate order when switching to local

1. Confirm `D:` exists and has free space. Do not run any build tool yet.
2. Put the checkout at `D:\StarshipAndroid\src` and open PowerShell there.
3. Run `Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass; . .\scripts\android-env.ps1`.
4. Install JDK, Rust + `aarch64-linux-android` target + `cargo-ndk`, Android cmdline tools + platform/build-tools + NDK r28+, all under `D:\StarshipAndroid\tools`, following section 4. Run `. .\scripts\android-env.ps1 -RequireTools` until it is green.
5. Put the user's own extracted game under `D:\StarshipAndroid\game-data\extracted` and generate `game\code` with the host `sb4 recompile` on `D:`.
6. Run Phase 0: host baseline plus the minimal Vulkan Android probe on the real phone. Stop and review if any required capability is missing.
7. Proceed with Phase 1 (cfg gating) -> Phase 2 (Gradle shell + importer) -> Phase 3 (native window/Vulkan) -> Phase 4 (boot) -> Phase 5 (AAudio) -> Phase 6 (touch) -> Phase 7 (menu) -> Phase 8 (UI) -> Phase 9 (performance) -> Phase 10 (release checks).

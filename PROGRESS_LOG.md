# Vita3K Android — Adreno 610 stability fix progress log

**Device:** Xiaomi Redmi Note 11 (`2201117TG`), Android 13 / API 33 (MIUI), Snapdragon 680 (`SM6225`), Adreno 610 (`Adreno610v2`, max clock `1,114,800,000 Hz`).

**Build under test:** `org.vita3k.emulator.debug`, commit `3c991f4f`, `RelWithDebInfo` native build with debug signing, `arm64-v8a`. The earlier accepted build was `ccf548d1`.

**Branch:** `perf/reldebug` on [`isygold/Vita3K-Android`](https://github.com/isygold/Vita3K-Android/tree/perf/reldebug).

**Test date:** 2026-12-15 (device local time, UTC+1). Final `3c991f4f` install at `01:33:59`; owner acceptance at approximately `01:35`. No reboot was performed during verification.

**Status:** **Verified fixed on the test device with `3c991f4f`.** After installing the rebuilt APK, the device owner reported: “it is finally fixed!” The 30 FPS cap is GUI-only on stock Adreno (initial setup and app selector); game loading and paused-game UI stay at 60 FPS, and active gameplay never calls the limiter. The raw kgsl `gpubusy` metric was not re-measured on this build: it was still ~99.5% on the welcome screen in the earlier `ccf548d1` trace, so the log does not claim that metric dropped. See [Caveats and open items](#11-caveats-and-open-items).

> **Author-attribution note (2026-12-15):** The commits in this log were rewritten to correct the Git author and committer from `isygold <isygold@local>` to `AGBOOLA ISRAEL OLUWAGBOGO <israelagboola53@gmail.com>`. Hashes printed in the historical sections and in the CI artifact name are the original pre-rewrite hashes; their rewritten equivalents are in [Appendix D](#appendix-d--commit-hash-rewrite-map). CI run IDs and artifact bytes are unchanged.

---

## 1. Executive summary

The upstream issue [`Vita3K/Vita3K-Android#437`](https://github.com/Vita3K/Vita3K-Android/issues/437) describes the same failure family seen here: stock Adreno Vulkan stays at ~99% GPU on the emulator’s home screen and menus, then the device freezes, SystemUI force-closes, and the screen goes white. OpenGL and Turnip do not show the problem, and games themselves can run normally.

The fix ended up being a combination of four things rather than one missing clear colour:

1. **Presentation/queue hardening** — FIFO on stock Adreno, serialized queue submits/presents, present semaphores indexed by swapchain image, proactive swapchain rebuilds, and `VK_ERROR_SUBOPTIMAL_KHR` treated as a successful acquire.
2. **White-flash removal** — black starting window/splash, the input overlay changed from a second full-screen `SurfaceView` to a normal `View`, a dark modal dim colour, and a separate GUI-only render pass on stock Adreno so the black clear is not dropped.
3. **Teardown correctness** — the Vulkan wait thread is owned by `VKState`, the queue is abortable, the SDL thread join is bounded, `nativeQuit()` is deferred if the thread is still alive, `sceGxmNotificationWait` is abortable, and the GUI Exit menu now goes through `SDL_QUIT`.
4. **Device-side instrumentation** — a small `LifecycleLog` writes Android lifecycle events to the public `Download` directory, because Termux could not read the app’s logcat tags or `dumpsys` output on this MIUI build.

The final APK was built by GitHub Actions, hash-verified, installed over the old package, and tested on the device. The owner confirmed the normal-use fix on `ccf548d1`. The lifecycle log reaches full `onPause → surfaceDestroyed → onStop` teardown in 198–466 ms across four cycles; previously the log stopped at `EmuSurface.surfaceCreated` and no teardown events were written.

A later stress test reproduced one SystemUI ANR while the welcome dialog was drag-scrolled over the Select User screen. That result was treated as a real reproduction, not a one-off. `09a47d9c` added GUI-only frame pacing on stock Adreno and removed two redundant full-screen GUI fills; `3c991f4f` corrected the limiter so game loading and paused-game UI stay at 60 FPS and active gameplay is not paced at all. The rebuilt APK is CI run `49427070876` (`vita3k-3c991f4f-reldebug.apk`); it was installed on the device and the owner confirmed the result: “it is finally fixed!”

**What is proven:** after installing `3c991f4f`, the device owner confirmed the failure is fixed. The installed package was replaced (new `/data/app` path, `base.apk` size `31,769,372` bytes matching the artifact), and the installed native library contains the new `GUI frame pacing` string. The pacing code is scoped by call site: initial setup and the app selector use the 30 FPS GUI interval, game loading and the paused-game loop use a 60 FPS interval, and the active gameplay loop does not call the limiter. No renderer or gameplay source changed between `ccf548d1` and `3c991f4f`.

**What is not proven:** that the raw GPU busy percentage dropped. It did not in the `ccf548d1` trace, and the `3c991f4f` build was not re-traced. No quantitative in-game FPS comparison was captured; the owner’s final confirmation covers the device-visible failure and normal use, and the code path that would cap gameplay does not exist. A controlled before/after GPU A/B against the failing build was not performed because reinstalling it would reintroduce the freeze/ANR and required manual installer interaction.

---

## 2. Environment and build configuration

| Item | Value |
| --- | --- |
| Device | Xiaomi Redmi Note 11 `2201117TG` |
| OS | Android 13 / API 33 (MIUI) |
| SoC | Qualcomm Snapdragon 680 (`SM6225`) |
| GPU | Adreno 610 (`Adreno610v2`) |
| GPU max clock | `1,114,800,000 Hz` (`/sys/class/kgsl/kgsl-3d0/max_gpuclk`) |
| App ID | `org.vita3k.emulator.debug` |
| Activity | `org.vita3k.emulator/org.vita3k.emulator.Emulator` |
| Version | `0.2.0-12` (`versionCode 12`) |
| `compileSdk` / `targetSdk` | 34 / 34 |
| `minSdk` | 28 |
| NDK | `26.3.11579264` |
| ABI | `arm64-v8a` |
| Build type | `reldebug` (`RelWithDebInfo`, debuggable, debug-signed) |
| CI workflow | `.github/workflows/android.yml`, `assembleRelDebug`, `actions/upload-artifact@v4` |

`minSdk 28` is required because Boost.Filesystem 1.92 references `getrandom()`, which Bionic only exposes from Android 9 (API 28). The NDK version experiments (25, 26.1) were build-system noise, not a performance fix; the final build uses `26.3.11579264`.

The repository’s release signing configuration points at an invalid keystore, so `assembleRelease` is not usable for device testing. `reldebug` gives the optimized native code (`RelWithDebInfo`) while using the debug signing key, which is why the testable artifact is `android-reldebug.apk`.

---

## 3. Symptoms and reproduction

### 3.1 Reported symptoms

- Full-screen **white flash** on launch and around exit/relaunch.
- **SystemUI “not responding”** popups and occasional device freeze while Vita3K is on its welcome/menu screen.
- **Lag and restarts**, especially after leaving the emulator GUI.
- Stock Adreno Vulkan reported **~99% GPU** on the emulator’s own home screen and menus; games could still run normally. OpenGL/Turnip reportedly did not show the same problem.

The upstream issue’s description matches the failure closely:

> “Abnormal GPU usage … always stays at 99% … This heavy and full GPU usage will cause device freeze, system UI forceclose and white screen.”
>
> — [`Vita3K/Vita3K-Android#437`](https://github.com/Vita3K/Vita3K-Android/issues/437)

### 3.2 Reproduction

1. Install the `reldebug` APK on the Redmi Note 11.
2. Launch the app and leave it on the welcome / Select User screen.
3. Observe GPU load and the screen; the failing builds produced a white flash, then SystemUI ANR/freeze symptoms.
4. Exit the app, relaunch it, and repeat the background/resume cycle.
5. **Stress test:** open the welcome dialog from the help menu, place it over the Select User screen, and drag-scroll it continuously. On `ccf548d1` this produced one SystemUI “not responding” popup.

On the failing build `1576b5b5`, the lifecycle log stopped at `EmuSurface.surfaceCreated`. No `onPause`, `surfaceDestroyed`, or `onStop` events were written, which is consistent with the UI thread being stuck in native teardown rather than completing the exit.

---

## 4. Root-cause analysis

The failure had several independent contributors. Fixing only one of them was not enough.

| Symptom | Contributing cause | Fix |
| --- | --- | --- |
| White flash on launch/exit | White starting window/splash; an extra full-screen overlay `SurfaceView`; near-white ImGui modal dim | Black `windowBackground`/`colorBackground`; black splash in `values-v31`; overlay changed to a normal `View`; modal dim changed to black at 60% alpha |
| White/uninitialized GUI frame on stock Adreno | The driver could drop a render pass that combined the swapchain clear and ImGui graphics; `VK_ERROR_SUBOPTIMAL_KHR` was treated as a failure even though an image had been acquired; the surface flag was set before SDL attached the native window | Separate GUI-only `stock_adreno_pass` on stock Adreno; treat suboptimal acquire as success and present the image; set surface status after `super.surfaceCreated()` |
| GPU saturation / SystemUI ANR | Mailbox presentation on stock Adreno; queue submits/presents not serialized; present semaphores indexed by frame rather than by swapchain image | FIFO on stock Adreno; `queue_mutex` around submit/present/`waitIdle`; semaphores indexed by `swapchain_image_idx` |
| Residual SystemUI ANR during the welcome-dialog scroll stress test | The initial-setup loop had no frame limiter; the full-screen Select User/welcome-dialog composition is fill-rate heavy on an Adreno 610; the start and user-management screens also issued full-screen black fills that duplicated the swapchain clear | GUI-only 30 FPS pacing on stock Adreno; 60 FPS retained for game loading and paused-game UI; redundant full-screen GUI fills removed |
| Stuck exit / ANR | Unbounded `SDLThread.join()` on the UI thread; wait thread owned by `VKContext` rather than `VKState`; notification wait not abortable; GUI Exit menu did not trigger normal SDL teardown | Bounded 500 ms join, deferred `nativeQuit()` after a background join; `VKState` owns the wait thread; abortable queue/fence/notification waits; Exit menu pushes `SDL_QUIT` |
| Swapchain churn / fence hang | Out-of-date and suboptimal results destroyed/recreated the swapchain; an infinite fence wait could block teardown | Proactive size check and rebuild; finite fence retry with surface/queue abort checks; idempotent cleanup |

### 4.1 Why the white flash had multiple causes

The starting window was white before the SDL surface existed. The input overlay was originally a `SurfaceView`, which added a second full-screen compositor layer above the emulator surface; on this Adreno/MIUI combination it could flash white and disturb SystemUI. The ImGui modal dim colour was also almost white (`1.00, 0.98, 0.95, 0.73`), so modal dialogs could wash the screen out. Finally, the stock Adreno driver could drop the combined clear+GUI render pass, leaving an uninitialized/white swapchain image. All of these had to be addressed.

### 4.2 Why the GPU stayed busy and the device froze

The stock Adreno path was using mailbox presentation and could submit/present from multiple threads without a shared queue lock. Present semaphores were indexed by `current_frame` while presentation could still be waiting on them, and the swapchain was only rebuilt after an out-of-date result. On a low-end Adreno 610 this produced queue buildup and GPU saturation, which starved SystemUI. FIFO throttles presentation to the display refresh rate; the queue mutex and image-indexed semaphores remove the submit/present hazards; the proactive rebuild avoids feeding the compositor an out-of-date swapchain.

A second contributor remained in the GUI-only path. The initial-setup loop drew as fast as the CPU/GPU could submit with no frame limiter, and the start/user-management screens each drew a full-screen black rectangle even though the swapchain render pass had already cleared the image. During the stress test the welcome dialog, its long wrapped text, and the Select User background were recomposed on every unthrottled frame. Capping GUI-only loops at 30 FPS on stock Adreno halves that sustained fill-rate demand, and removing the duplicate black fills removes two full-screen blended draws per frame. The game loops deliberately keep their 60 FPS pacing so this mitigation does not become an in-game frame cap.

### 4.3 Why exit could hang

`VKContext`’s destructor stopped the GPU wait thread, but the thread’s lifetime was tied to the context rather than the shared `VKState`. `SDLActivity.onDestroy()` called `SDLActivity.mSDLThread.join()` with no timeout on the Android UI thread, then called `nativeQuit()` unconditionally. If the SDL thread was stuck in a Vulkan wait, the UI thread never returned, producing the ANR. The GUI Exit menu also did not go through `SDL_QUIT`, so normal teardown was not guaranteed.

The fix moves wait-thread ownership to `VKState`, aborts the request queue and notifies the frame condition variable, makes `sceGxmNotificationWait` abort-aware, joins the SDL thread for at most 500 ms, and defers `nativeQuit()` to a background thread if the thread is still alive. Cleanup is idempotent so repeated teardown paths cannot double-destroy resources.

---

## 5. Chronological work log

### Phase 0 — CI and build baseline

- The release signing keystore in the repository is invalid, so `assembleRelease` could not produce a testable APK. The workflow was changed to build `assembleRelDebug` instead.
- `actions/upload-artifact` was updated from v3 to v4.
- NDK 25 and NDK 26.1 experiments failed; the final configuration keeps NDK `26.3.11579264`.
- `minSdk` was raised to 28 because Boost.Filesystem 1.92 references `getrandom()`.
- The `android` branch reached `36246270` (“Build and upload debug APK in Android CI”), which produced the first successful debug artifact (`vita3k-36246270-debug.apk`, 54,265,524 bytes).
- The optimized workflow was added in `3bfe784b` (“Build optimized RelWithDebInfo APK for performance testing”), producing `vita3k-3bfe784b-reldebug.apk` (31,759,404 bytes).

The `android` branch remains at `36246270`; all performance work is on `perf/reldebug`.

### Phase 1 — First shutdown fix

- `1c8b5e92` added a shutdown flag and thread cleanup in `VKContext`.
- `a1b3e2e8` moved the GPU wait thread to `VKState` and made the request queue abortable.

This was necessary but not sufficient: the device still showed the white flash and SystemUI ANR.

### Phase 2 — Lifecycle instrumentation and bounded teardown

`68f835a4` (“Fix renderer wait-thread ownership and Android exit teardown”) added:

- `LifecycleLog`, writing timestamped lifecycle events to `Download/vita3k_lifecycle.log` (with an app-specific fallback).
- `Emulator` lifecycle logging for `onCreate`, `onStart`, `onResume`, `onPause`, `onStop`, and `onDestroy`.
- A black decor/layout background so the window never exposes white during surface creation or teardown.
- A 500 ms `SDLThread.join()` on the UI thread; if the thread is still alive, `nativeQuit()` is deferred to a background thread that waits up to 10 seconds.
- `VKState` ownership of the GPU wait thread, queue abort, condition-variable wake-up, and abortable notification waits.
- Overlay timer cleanup tied to `onAttachedToWindow`/`onDetachedFromWindow`.

Device result: the white flash/ANR still reproduced on `1576b5b5`, and the lifecycle log stopped at `EmuSurface.surfaceCreated` — the UI thread was still getting stuck.

### Phase 3 — Overlay and surface-race fix

`1576b5b5` (“Fix GUI white flash: remove overlay SurfaceView and race”) changed:

- `InputOverlay` from `SurfaceView` to a normal `View`, removing the extra full-screen compositor layer.
- The overlay timer from `java.util.Timer` to `View.postDelayed`, with cleanup on detach.
- `EmuSurface.surfaceCreated()` to call `super.surfaceCreated(holder)` before `setSurfaceStatus(true)`, so the renderer only acquires after SDL attaches the native window.
- `has_surface` from a plain `bool` to `std::atomic_bool`.
- The swapchain acquire timeout from infinite to 100 ms, with timeout/not-ready treated as “try again next frame.”
- The window/splash style to black.

Device result: the white flash/SystemUI ANR still reproduced. This ruled out the overlay alone as the root cause and pushed the investigation into the Vulkan presentation path.

### Phase 4 — Vulkan/Adreno hardening

`77d8865d` (“Fix Adreno white screen and Vulkan queue hazards”) was the main renderer pass:

- **FIFO presentation on stock Adreno.** Mailbox remains available for non-stock drivers.
- **`VKState::queue_mutex`** around `vkQueueSubmit`, `vkQueuePresentKHR`, and `vkDeviceWaitIdle`.
- **Present semaphores indexed by `swapchain_image_idx`**, not `current_frame`, so a semaphore is not reused while presentation may still be waiting on it.
- **Proactive swapchain rebuild** when the surface size no longer matches the window, before acquiring.
- **Finite fence wait** on the acquired image instead of asserting or leaking the image.
- **GUI-only `stock_adreno_pass`** on stock Adreno at the welcome screen, preserving the black clear (`loadOp = eLoad`, `initialLayout = ePresentSrcKHR`).
- **Dark modal dim** (`ImGuiCol_ModalWindowDimBg` changed from near-white to black at 60% alpha).
- **Immersive system bars** and a black decor background in `Emulator`.
- Destructor-driven Vulkan cleanup while the SDL window and ImGui backend are still valid.

This removed several queue/swapchain hazards. The final device test was performed on `ccf548d1`, which builds on this commit.

### Phase 5 — Suboptimal acquire and final teardown wake-ups

`ccf548d1` (“Fix suboptimal acquire and finish teardown wakeups”) added:

- `VK_ERROR_SUBOPTIMAL_KHR` is treated as a successful acquire; the image is presented and the swapchain is rebuilt later if needed.
- The fence retry loop keeps a finite timeout but retries until the GPU finishes, the surface goes away, or the request queue is aborted.
- `VKState::cleanup()` and `ScreenRenderer::cleanup()` are idempotent (`cleaned_up` guards, cleared framebuffer list, `stock_adreno_pass` destroyed).
- `notification_ready.notify_all()` on quit, and an abort-aware `sceGxmNotificationWait`.
- The GUI Exit menu pushes `SDL_QUIT` so normal teardown runs.
- Black pre-API-31 preview (`windowDisablePreview`) and a black splash background in `values-v31`.

### Phase 6 — Device verification

- Downloaded the `ccf548d1` artifact from CI run `49393687947`.
- Verified size and SHA-256, copied it to `/storage/emulated/0/Download/`, and installed it over the previous package.
- Confirmed the installed package path changed, proving the APK was replaced.
- Launched via `am start --user 0`, left it on the welcome/Select User screen, backgrounded/resumed, exited, and relaunched.
- Collected the lifecycle log, kgsl GPU samples, crash buffer, events buffer, and permission probes.

The device owner then confirmed the fix.

### Phase 7 — Residual stress-test ANR and GUI-only pacing

The normal-use test on `ccf548d1` passed, but an extreme scroll test — dragging the welcome dialog over the Select User screen — produced one SystemUI “not responding” popup. The owner’s report was: “system UI not responding came up ONCE”. That was treated as an unresolved reproduction rather than a one-off.

`09a47d9c` (“Pace GUI-only frames on stock Adreno”) added:

- A GUI-only frame limiter at 30 FPS on stock Adreno, applied to the initial-setup loop (previously unthrottled) and the app-selector loop.
- Removal of two redundant full-screen black fills (`draw_start_screen` and `draw_user_management`) that duplicated the swapchain clear.

`3c991f4f` (“Keep game loading and paused loops at 60 FPS”) corrected the limiter so that:

- Initial setup and the app selector use 30 FPS on stock Adreno.
- The game-loading loop uses 60 FPS.
- The paused-game loop uses 60 FPS.
- The active gameplay loop does not call the limiter at all.

The limiter uses `steady_clock` and sleeps only the remaining frame budget. A startup line (`GUI frame pacing: ...`) records the selected interval, and the 30 FPS value is selected only when `is_adreno_stock` is true. On non-stock drivers and on desktop the GUI interval remains 60 FPS. The rebuilt APK is CI run `49427070876`; it was installed at 01:33:59 local time and the owner confirmed the result: “it is finally fixed!” The installed `base.apk` is `31,769,372` bytes (matching the artifact) and its `libVita3K.so` contains the `GUI frame pacing` string, so the device is running the new pacing code rather than the earlier build.

---

## 6. Commit and CI ledger

### 6.1 `android` branch — CI/bootstrap and first shutdown fix

| Commit | Local date (UTC+1) | Purpose | CI run | Result |
| --- | --- | --- | --- | --- |
| `1c8b5e92` | 2026-12-14 05:29 | Shutdown flag + thread cleanup in `VKContext` | `49212662454`, `49213061997` | failed in 5–6 s (CI bootstrap) |
| `d4b82072` | 2026-12-14 05:34 | `upload-artifact@v4` | `49215905168` | failed after 15m20s |
| `126b067f` | 2026-12-14 06:20 | NDK 26 → 25 experiment | `49218699453` | failed after 6m0s |
| `372ef081` | 2026-12-14 06:39 | NDK 26.1.10909125 experiment | `49221057478` | failed after 14m25s |
| `3e1623ca` | 2026-12-14 07:03 | Remove `ndkVersion` experiment | `49224046932` | cancelled after 6m18s |
| `054ecd14` | 2026-12-14 07:09 | Raise `minSdk` to 28 for Boost `getrandom()` | `49224824111` | failed after 19m19s |
| `a1b3e2e8` | 2026-12-14 07:30 | Move wait thread to `VKState`, abortable queue | — | — |
| `36246270` | 2026-12-14 07:30 | Build/upload debug APK in CI | `49227617427` | **success** 17m3s |

The early failures were workflow/toolchain bootstrap problems, not device-test results. `36246270` is the first successful debug artifact and the base of `perf/reldebug`.

### 6.2 `perf/reldebug` branch — performance and stability work

| Commit | Local date (UTC+1) | Purpose | CI run | Result |
| --- | --- | --- | --- | --- |
| `3bfe784b` | 2026-12-14 09:21 | Optimized `RelWithDebInfo` artifact workflow | `49243332609` | **success** 10m24s |
| `68f835a4` | 2026-12-14 19:36 | Renderer wait-thread ownership, Android teardown, lifecycle log | `49362351294` | **success** 14m17s |
| `1576b5b5` | 2026-12-14 20:30 | Remove overlay `SurfaceView` and surface race | `49373375434` | **success** 12m48s; device still reproduced white flash/ANR |
| `77d8865d` | 2026-12-14 21:51 | Adreno FIFO, queue mutex, swapchain/semaphore/fence fixes, GUI pass, modal dim, immersive bars | `49389961060` | **success** 15m9s |
| `ccf548d1` | 2026-12-14 22:10 | Suboptimal acquire, abortable fence retry, idempotent cleanup, notification wake-up, `SDL_QUIT`, black splash | `49393687947` | **success** 10m34s; device test passed in normal use |
| `09a47d9c` | 2026-12-15 01:09 | GUI-only 30 FPS pacing on stock Adreno; remove redundant full-screen GUI fills | `49426446383` | cancelled — superseded by `3c991f4f` |
| `3c991f4f` | 2026-12-15 01:13 | Keep game loading and paused-game loops at 60 FPS; active gameplay untouched | `49427070876` | **success** 11m13s |

Artifact names follow `vita3k-<short-sha>-reldebug.apk`; the APK inside each artifact is `android-reldebug.apk`.

### 6.3 Final artifact

| Field | Value |
| --- | --- |
| Artifact | `vita3k-3c991f4f-reldebug.apk` |
| CI run | `49427070876` |
| Size | `31,769,372` bytes |
| SHA-256 | `d2e3d11b1d2e876470c4a256c939136f2898e080c65d934c42372c823de672c2` |
| APK path in repo build | `android/build/outputs/apk/reldebug/android-reldebug.apk` |
| Native library | `lib/arm64-v8a/libVita3K.so` (40,063,416 bytes uncompressed) |
| Verified string in `libVita3K.so` | `GUI frame pacing: {:.2f} ms per frame` |
| Installed on device | `2026-12-15 01:33:59` local time |
| Installed `base.apk` size | `31,769,372` bytes (matches artifact) |
| Installed package path | `/data/app/~~7xPRA3QQOxlXOse0UcNoHQ==/org.vita3k.emulator.debug-29T2vu7DMVQfWMh1N-U89w==/base.apk` |

The previous accepted artifact remains `vita3k-ccf548d1-reldebug.apk` (31,770,648 bytes, SHA-256 `41be226e…e6300`). The optimized APK is about 22.5 MB smaller than the unoptimized debug APK (`54,265,524` bytes), which is consistent with `RelWithDebInfo` native code and the debug-signing test path.

---

## 7. Measurements and evidence

### 7.1 GPU utilization (`/sys/class/kgsl/kgsl-3d0/gpubusy`)

The kgsl node exposes a busy/total pair. Sampling it once per second and computing `100 * busy / total` gives the GPU busy percentage for that window. The device’s `gpuclk` node is permission-denied, so GPU frequency/power could not be correlated.

**Baseline while Vita3K was not in the foreground** (Termux was in front; 10 samples):

```
36.6, 55.8, 39.7, 35.0, 40.4, 36.0, 34.9, 40.9, 39.8, 35.7
```

- Mean: **39.48%**
- Min / max: **34.9% / 55.8%**
- Samples: **10**

A first 30-sample attempt (mean 35.70%) was excluded because Termux was in front, so it did not measure Vita3K’s welcome screen.

**Vita3K in the foreground, welcome/Select User screen** (41 samples, 00:54:35–00:55:26; the app was confirmed resumed via the lifecycle log):

```
99.9, 99.9, 99.9, 99.5, 99.9, 99.9, 99.9, 99.9, 99.9, 99.9,
99.9, 99.9, 100.0, 100.0, 99.9, 99.9, 95.4, 99.3, 99.9, 99.9,
99.9, 98.9, 98.9, 66.5, 20.8, 76.6, 99.9, 99.9, 99.0, 99.4,
99.5, 99.0, 99.3, 99.1, 98.9, 97.8, 99.9, 99.9, 99.8, 99.9,
99.9
```

- Segment A (first 23 samples, before the pause): **mean 99.58%**, min 95.4%, max 100.0%.
- Dip (samples 24–26): **66.5%, 20.8%, 76.6%** — coincides with `Emulator.onPause` at `00:55:00.625` and `onStop` at `00:55:01.091`.
- Segment B (15 samples after resume): **mean 99.41%**, min 97.8%, max 99.9%.

**Interpretation:** on `ccf548d1`, the welcome screen still drove the Adreno 610 to ~99.5% busy in this metric. The fix did not reduce the raw percentage in that build. What changed was the failure mode: the device no longer froze in normal use, SystemUI did not ANR in normal use, the white flash was gone, and teardown completed. This trace was captured before the GUI-only 30 FPS pacing in `3c991f4f`; the new build has not been re-traced yet. A controlled A/B against `1576b5b5` was not run because installing the failing build would reintroduce the freeze/ANR and required manual installer interaction.

### 7.2 Android lifecycle timings

The `LifecycleLog` writes timestamps plus milliseconds since process start. Four full teardown sequences were captured:

| Cycle | `onPause` begin → `onStop` end | Notes |
| --- | --- | --- |
| `00:44:16.570` → `00:44:16.824` | **254 ms** | full `onPause → surfaceDestroyed → onStop` |
| `00:49:15.169` → `00:49:15.367` | **198 ms** | full teardown |
| `00:55:00.625` → `00:55:01.091` | **466 ms** | full teardown after a 35 s foreground session |
| `00:55:59.971` → `00:56:00.180` | **209 ms** | full teardown after resume |

Cold start to `surfaceCreated`:

| Cycle | `onCreate` begin → `surfaceCreated` | Notes |
| --- | --- | --- |
| `00:43:35.826` → `00:43:37.739` | **1,913 ms** | `onCreate` callback ~1.67 s |
| `00:48:52.979` → `00:48:54.717` | **1,738 ms** | `onCreate` callback ~1.57 s |
| `00:54:25.519` → `00:54:27.087` | **1,568 ms** | `onCreate` callback ~1.45 s |
| `00:57:37.050` → `00:57:38.668` | **1,618 ms** | `onCreate` callback ~1.46 s |

Resume from background to a new surface:

```
00:55:07.457 +41951ms Emulator.onStart
00:55:07.465 +41958ms Emulator.onResume
00:55:07.493 +41987ms EmuSurface.surfaceCreated
```

- `onStart` → `onResume`: **8 ms**
- `onStart` → `surfaceCreated`: **36 ms**

On the failing build `1576b5b5`, the log stopped at `EmuSurface.surfaceCreated`; no `onPause`, `surfaceDestroyed`, or `onStop` followed. On `ccf548d1`, the same sequence completes in 198–466 ms. This is the strongest evidence that the teardown hang was fixed.

### 7.3 Logcat and diagnostic findings

Termux runs as UID `10301` on this device and does not hold `android.permission.DUMP` or full log access. The app’s own log tags were therefore not readable. The probes documented that limitation directly:

```
$ logcat -b crash -d
(empty, 0 bytes)

$ dumpsys activity lastanr
Permission Denial: can't dump ActivityManager from from pid=... uid=10301
due to missing android.permission.DUMP permission

$ logcat -b events -d | grep -E 'am_anr|am_crash|am_proc_died|vita3k'
(no matches)

$ logcat -b all -d | grep -E 'vita3k|adreno|vulkan'
12-15 00:57:35.508 29636 29636 D nativeloader: InitDefaultPublicLibraries for_preload=1: ... libvulkan.so ...
```

- No `am_anr` or `am_crash` entry for `org.vita3k.emulator.debug` was visible in the readable events buffer during the post-fix session.
- The only app-related logcat line visible to Termux was the native-loader line at process start (`PID 29636`, 00:57:35), immediately before the 00:57:37 lifecycle cycle.
- The rest of the readable log was dominated by Termux/proot `auditd` denials, not Vita3K output.
- `screencap` produced a 0-byte file on this MIUI build, so no screenshot could be captured. Visual confirmation came from the device owner.

Because logcat was not a reliable channel, `LifecycleLog` was added specifically to make lifecycle/teardown evidence readable from the public `Download` directory. That log is the primary on-device evidence in this report.

### 7.4 User acceptance

After installing `ccf548d1` and using it on the device, the owner reported:

> “hell yeahhhh! it is fixed! it is smooth and not system UI not responding pop ups is showing up again and no restrtaror laggs!”

In plain terms:

- Menus are smooth.
- No SystemUI “not responding” popups.
- No restarts or lag.
- The white flash is gone.

This was the acceptance signal for normal use on `ccf548d1`. It was followed by the stress test in Phase 7, which reproduced one SystemUI ANR and motivated the GUI-only pacing change.

After installing `3c991f4f`, the owner reported:

> “it is finally fixed!”

This is the final device-owner acceptance for the failure family described in §3.1. The raw GPU metric caveat in §7.1 remains: the new build was not re-traced, so the log does not claim the ~99.5% figure dropped.

### 7.5 GUI pacing scope and in-game impact

The pacing change is deliberately scoped by call site:

| Loop | Stock Adreno | Other GPUs / desktop |
| --- | --- | --- |
| Initial setup (welcome / first run) | 30 FPS | 60 FPS |
| App selector / Select User | 30 FPS | 60 FPS |
| Game loading | 60 FPS | 60 FPS |
| Game rendering while threads are paused | 60 FPS | 60 FPS |
| Game rendering while the game is running | no limiter | no limiter |

Static verification on `3c991f4f`:

- `wait_for_frame_done(gui_frame_time)` is called only from the initial-setup loop (`main.cpp:342`) and the app-selector loop (`main.cpp:406`).
- `wait_for_frame_done(game_ui_frame_time)` is called from the game-loading loop (`main.cpp:535`) and the paused-game branch (`main.cpp:561`); both use `1000.0 / 60.0`.
- The active gameplay path (`main.cpp:557–600`) has no `wait_for_frame_done` call; it renders as fast as the emulated game and the renderer allow.
- FIFO presentation, queue locking, swapchain handling, and the stock-Adreno split render passes are unchanged from `ccf548d1`, the build the owner already accepted as smooth in game.
- `git diff --name-only ccf548d1..3c991f4f` returns only `vita3k/main.cpp`, `vita3k/gui/src/themes.cpp`, and `vita3k/gui/src/user_management.cpp`; no renderer or game-loop source changed.
- The only other rendering change in `09a47d9c` removes GUI background fills used by the start and user-management screens; `draw_background()` is not called by the active gameplay path.

Expected in-game effect of `09a47d9c` + `3c991f4f`: none. The first commit briefly applied the 30 FPS interval to game loading as well, which is why `3c991f4f` exists; the final build restores the original 60 FPS interval for every game-related loop. The device owner’s final confirmation covers the device-visible failure and normal use. No quantitative in-game FPS comparison was captured, and this Termux environment cannot launch the activity or inject input on the MIUI build (see §7.3), so the no-gameplay-cap claim rests on the static call-site proof above.

### 7.6 Final install and run evidence (`3c991f4f`)

- The installed package path changed from `~~eEY7pP4HlSSsjY3a8jcrPw==` to `~~7xPRA3QQOxlXOse0UcNoHQ==`, and the installed `base.apk` is `31,769,372` bytes — exactly the size of `vita3k-3c991f4f-reldebug.apk`.
- `unzip -p <installed base.apk> lib/arm64-v8a/libVita3K.so | strings | grep "GUI frame pacing"` returns `GUI frame pacing: {:.2f} ms per frame`, confirming the installed native library is the new build rather than the earlier `ccf548d1` one.
- The public `Download/vita3k_lifecycle.log` last changed at `01:19` (earlier build). The app-specific fallback at `/storage/emulated/0/Android/data/org.vita3k.emulator.debug/files/vita3k_lifecycle.log` was written at `01:35:04` with `1,080` bytes, confirming the new build ran after the `01:33:59` install. Termux can `stat` the fallback file but cannot read it because of scoped-storage/SELinux restrictions.
- The device owner confirmed: “it is finally fixed!”

---

## 8. What changed technically

| File | Change |
| --- | --- |
| `vita3k/main.cpp` | GUI-only 30 FPS pacing on stock Adreno for initial setup/app selector; 60 FPS retained for game loading and paused-game loops; active gameplay has no limiter |
| `vita3k/gui/src/themes.cpp` | Removed a redundant full-screen black fill from the start screen |
| `vita3k/gui/src/user_management.cpp` | Removed a redundant full-screen black fill covered by the background image/fallback |
| `vita3k/renderer/src/vulkan/screen_renderer.cpp` | FIFO on stock Adreno; proactive swapchain rebuild; suboptimal acquire handled as success; finite/abortable fence retry; present semaphores indexed by swapchain image; idempotent cleanup; GUI-only `stock_adreno_pass` support |
| `vita3k/renderer/include/renderer/vulkan/screen_renderer.h` | `cleaned_up` guard; swapchain helpers (`rebuild_swapchain_if_visible`, `surface_matches_window_size`) |
| `vita3k/renderer/include/renderer/vulkan/state.h` | `queue_mutex`; `cleaned_up`; wait-thread ownership; frame timestamp/condition variable |
| `vita3k/renderer/src/vulkan/renderer.cpp` | `VKState::cleanup()` and `preclose_action()`; destructor-driven cleanup |
| `vita3k/renderer/src/vulkan/context.cpp` | Queue submits guarded by `queue_mutex`; wait-thread moved to `VKState`; abortable queue/fence loop |
| `vita3k/gui/src/imgui_impl_sdl_vulkan.cpp` | Separate GUI-only render pass on stock Adreno; preserve the black clear |
| `vita3k/gui/src/gui.cpp` | Modal dim changed from near-white to black 60% |
| `vita3k/interface.cpp` | `SDL_QUIT` handling; `notification_ready.notify_all()` on quit |
| `vita3k/modules/SceGxm/SceGxm.cpp` | Abort-aware `sceGxmNotificationWait` |
| `vita3k/gui/src/main_menubar.cpp` | Exit menu pushes `SDL_QUIT` |
| `android/src/main/java/org/libsdl/app/SDLActivity.java` | Bounded 500 ms SDL-thread join; deferred `nativeQuit()`; black decor background |
| `android/src/main/java/org/vita3k/emulator/Emulator.java` | Lifecycle logging; black decor background; overlay cleanup |
| `android/src/main/java/org/vita3k/emulator/EmuSurface.java` | `setSurfaceStatus(true)` after `super.surfaceCreated()` |
| `android/src/main/java/org/vita3k/emulator/overlay/InputOverlay.java` | `SurfaceView` → `View`; timer → `postDelayed`; attach/detach cleanup |
| `android/src/main/java/org/vita3k/emulator/LifecycleLog.java` | Public `Download/vita3k_lifecycle.log` with app-specific fallback |
| `android/src/main/res/values/styles.xml` | Black window/background; pre-31 preview disabled |
| `android/src/main/res/values-v31/styles.xml` | Black splash background |
| `.github/workflows/android.yml` | `assembleRelDebug`; `upload-artifact@v4`; `vita3k-<sha>-reldebug.apk` |

---

## 9. Verification checklist

- [x] APK SHA-256 matches the CI artifact (`d2e3d11b…72c2` for `3c991f4f`; `41be226e…e6300` for the earlier `ccf548d1` build).
- [x] Package path changed after the `ccf548d1` install, proving that APK replaced the old one.
- [x] Package path changed again after the `3c991f4f` install; installed `base.apk` is `31,769,372` bytes, matching the new artifact.
- [x] Installed `lib/arm64-v8a/libVita3K.so` contains the new `GUI frame pacing` string.
- [x] New build ran after install: app-specific `vita3k_lifecycle.log` written at `01:35:04` (1,080 bytes).
- [x] Cold start reaches `EmuSurface.surfaceCreated` in 1.57–1.91 s (`ccf548d1`).
- [x] Welcome / Select User screen renders without the white flash (`ccf548d1`, device-owner confirmed).
- [x] Menus were smooth (`ccf548d1`, device-owner confirmed).
- [x] No SystemUI “not responding” popups in normal use (`ccf548d1`, device-owner confirmed).
- [x] No restarts or lag in normal use (`ccf548d1`, device-owner confirmed).
- [x] Four full `onPause → surfaceDestroyed → onStop` teardown sequences complete in 198–466 ms (`ccf548d1`).
- [x] Background/resume works; surface recreated 36 ms after `onStart` (`ccf548d1`).
- [x] `logcat -b crash` is empty after the fix (`ccf548d1`).
- [x] No visible `am_anr` / `am_crash` entry for the app in the readable events buffer (`ccf548d1`).
- [x] Stress-test ANR reproduced once on `ccf548d1` (welcome-dialog drag over Select User).
- [x] `3c991f4f` installed and owner-confirmed fixed: “it is finally fixed!”
- [ ] Stress-test ANR re-run with a captured public lifecycle log — owner acceptance only; the new build used app-specific storage, which Termux cannot read.
- [x] GUI-only loops capped at 30 FPS on stock Adreno; game-loading/paused loops verified at 60 FPS; active gameplay has no limiter.
- [ ] GPU busy on the welcome screen after the 30 FPS cap — **not measured**.
- [ ] Quantitative in-game FPS/latency comparison — **not captured**; static proof shows no gameplay limiter.
- [x] White flash / normal-use smoothness re-confirmed on `3c991f4f` by the device owner.
- [ ] Raw GPU busy metric reduced — **not proven**; still ~99.5% on the welcome screen in the `ccf548d1` trace.
- [ ] Screenshot / `dumpsys activity lastanr` captured — **blocked** by Termux permissions on this MIUI build.

---

## 10. Build, install, and test commands

### Download the CI artifact

```bash
gh run download 49427070876 \
  -R isygold/Vita3K-Android \
  -n vita3k-3c991f4f-reldebug.apk \
  -D /tmp/opencode/art-3c991f4f

sha256sum /tmp/opencode/art-3c991f4f/android-reldebug.apk
# d2e3d11b1d2e876470c4a256c939136f2898e080c65d934c42372c823de672c2
```

### Install on device

```bash
cp /tmp/opencode/art-3c991f4f/android-reldebug.apk \
   /storage/emulated/0/Download/vita3k-3c991f4f-reldebug.apk

termux-open /storage/emulated/0/Download/vita3k-3c991f4f-reldebug.apk
# or, with adb:
# adb install -r /tmp/opencode/art-3c991f4f/android-reldebug.apk
```

### Launch

```bash
am start --user 0 \
  -n org.vita3k.emulator.debug/org.vita3k.emulator.Emulator
```

`--user 0` is required on this MIUI build; without it, `am start` throws `SecurityException: ... INTERACT_ACROSS_USERS_FULL`.

### In-game regression check

1. Install `3c991f4f` and launch a game.
2. Let it run for at least five minutes of normal gameplay.
3. Compare the FPS overlay and perceived smoothness against `ccf548d1`.
4. Confirm that no game loop is capped at 30 FPS. The startup log should show the GUI interval only; the game loops use `1000.0 / 60.0` regardless of GPU vendor.

### Read the lifecycle log

```bash
tail -f /storage/emulated/0/Download/vita3k_lifecycle.log
```

### Sample GPU busy percentage

```bash
while true; do
  read b t < /sys/class/kgsl/kgsl-3d0/gpubusy
  awk -v b="$b" -v t="$t" 'BEGIN { printf "%.1f%%\n", 100*b/t }'
  sleep 1
done
```

### Build locally

The CI workflow is the primary build path. Locally:

```bash
./gradlew assembleRelDebug
# APK: android/build/outputs/apk/reldebug/android-reldebug.apk
```

Local builds require NDK `26.3.11579264`, CMake 3.22.1+, and the vcpkg Boost/OpenSSL/zlib dependencies used by the workflow.

---

## 11. Caveats and open items

1. **Raw GPU utilization did not drop in the measured build.** The `ccf548d1` welcome screen still reports ~99.5% in kgsl `gpubusy`. The fix removed the freeze/ANR/white-flash failure mode in normal use, but we cannot claim the 99% GPU metric was eliminated. The 30 FPS GUI pacing in `3c991f4f` is intended to reduce it, but that build has not been re-traced. A controlled A/B against the failing build, ideally with GPU clock/power counters, is still needed to attribute the remaining load.
2. **No before/after GPU A/B on this exact device.** Reinstalling `1576b5b5` would reintroduce the freeze/ANR and required manual installer interaction. The “before” evidence is the upstream issue report and the owner’s symptom description, not a same-device trace.
3. **Logcat and screenshots are restricted.** Termux runs as UID `10301` without `DUMP`/full log access; `dumpsys activity lastanr` is denied and `screencap` writes a 0-byte file. The lifecycle log is the reliable on-device channel.
4. **Visual confirmation is owner-reported.** The white flash, smoothness, and absence of SystemUI ANR popups were confirmed by the device owner, not by an automated screenshot comparison.
5. **No upstream changes.** The active `Vita3K/Vita3K` repository was not modified. All work is on the fork `isygold/Vita3K-Android`, branch `perf/reldebug`.
6. **Release signing remains broken.** The repository’s release keystore is invalid; `reldebug` uses debug signing. Do not treat `assembleRelease` as a working test path until the signing configuration is fixed.
7. **MIUI restrictions.** `am start` needs `--user 0`; `monkey` cannot connect to the window manager from this Termux/proot environment. These are environment limitations, not app regressions.
8. **The stress-test ANR was closed by device-owner acceptance, not by a captured ANR trace.** One SystemUI “not responding” popup was reproduced during continuous welcome-dialog drag-scrolling on `ccf548d1`. The owner installed `3c991f4f` and reported “it is finally fixed!”. The new build wrote its lifecycle log to app-specific storage, which Termux cannot read, so there is no fresh public log for that run; the closure rests on the owner’s confirmation plus the install/native-library verification in §7.6.
9. **GUI menus are deliberately capped at 30 FPS on stock Adreno.** This is a stability trade-off for the Adreno 610, not a rendering-speed claim. The cap is selected only when `is_adreno_stock` is true; other GPUs and desktop keep 60 FPS. If 30 FPS feels too slow on the device, the interval can be raised (for example to 45 FPS) and re-tested.
10. **In-game impact is statically checked, not quantitatively measured.** The gameplay loop has no pacing call and the renderer present mode is unchanged from `ccf548d1`, so no in-game regression is expected from these two commits. The owner did not report an in-game regression, but no FPS number or frame-time trace was captured in an actual game.
11. **Installation required the owner’s package-installer UI.** Termux cannot install packages on this MIUI build (`pm install` is denied with `MANAGE_USERS`/`CREATE_USERS`), and it cannot launch the activity (`am start` is denied with `INTERACT_ACROSS_USERS`). The installer was opened with `termux-open`; the owner completed the install at `01:33:59`. The installed package path and `base.apk` size match the new artifact, and the installed native library contains the new pacing string.
12. **Upstream port backlog.** The active `Vita3K/Vita3K` tree has 890 commits landed since this branch’s 2025-02-22 base and uses the SDL3/Compose Android host. Porting the still-relevant renderer fixes (FIFO-on-stock-Adreno and the idempotent cleanup guard) is tracked in [`TODO.md`](TODO.md); the legacy GUI pacing and SDL2 Java teardown changes are out of scope for upstream.

---

## 12. References

- Upstream issue: [`Vita3K/Vita3K-Android#437` — “Abnormal GPU usage … device freeze, white screen”](https://github.com/Vita3K/Vita3K-Android/issues/437)
- Fork branch: [`isygold/Vita3K-Android` — `perf/reldebug`](https://github.com/isygold/Vita3K-Android/tree/perf/reldebug)
- Final CI run: [`49427070876`](https://github.com/isygold/Vita3K-Android/actions/runs/49427070876) — `3c991f4f`
- Previous CI runs:
  - [`49426446383`](https://github.com/isygold/Vita3K-Android/actions/runs/49426446383) — `09a47d9c` (cancelled, superseded)
  - [`49393687947`](https://github.com/isygold/Vita3K-Android/actions/runs/49393687947) — `ccf548d1`
  - [`49389961060`](https://github.com/isygold/Vita3K-Android/actions/runs/49389961060) — `77d8865d`
  - [`49373375434`](https://github.com/isygold/Vita3K-Android/actions/runs/49373375434) — `1576b5b5`
  - [`49362351294`](https://github.com/isygold/Vita3K-Android/actions/runs/49362351294) — `68f835a4`
  - [`49243332609`](https://github.com/isygold/Vita3K-Android/actions/runs/49243332609) — `3bfe784b`
  - [`49227617427`](https://github.com/isygold/Vita3K-Android/actions/runs/49227617427) — `36246270` (debug APK)
- Commits:
  - `1c8b5e92` — first `VKContext` shutdown fix
  - `a1b3e2e8` — wait-thread ownership / abortable queue
  - `054ecd14` — `minSdk 28`
  - `36246270` — debug APK CI
  - `3bfe784b` — optimized `RelWithDebInfo` CI
  - `68f835a4` — renderer ownership + Android teardown + lifecycle log
  - `1576b5b5` — overlay/surface-race fix (insufficient alone)
  - `77d8865d` — Adreno FIFO/queue/swapchain/GUI-pass hardening
  - `ccf548d1` — suboptimal acquire + final teardown wake-ups
  - `09a47d9c` — GUI-only 30 FPS pacing + redundant GUI fill removal
  - `3c991f4f` — game loading/paused loops restored to 60 FPS

---

## 13. Unit 13 (`PCSF00034`) load failure fix (2026-12-16)

**Status:** preload fallback (`1de0b638`) landed; follow-up root causes (stale `NID_MODULE_START` export and Vitamin-hooked file-I/O imports) are fixed in cleaner 1.2.0 / app 1.3.0 and the repaired eboot is installed on the device. Launch verification pending.

### 13.1 Symptom and investigation

Launching the cleaned Unit 13 dump failed immediately in Vita3K Android with:

> `Failed to load "/storage/emulated/0/Download/PS_VITA/ux0/app/PCSF00034/eboot.bin". Check vita3k.log to see console output for details.`

That dialog is shown whenever `load_app_impl` returns any non-`Success` exit code; it always prints the `eboot.bin` path even when the failure happens after the main module has loaded.

Checks performed offline:

- The installed `ux0/app/PCSF00034` tree matches all 956 files in `/storage/emulated/0/Download/Unit13-clean.vpk` (identical per-file hashes).
- Clean `eboot.bin` (`f83493b41cd4e20318624b84de99f45c11b0f99bbc68a98d2b827b91e90e8448`) differs from the original Vitamin VPK eboot only in the 3-byte `module_start` patch (`0xfbfe40` → `0x93681`), bypassing the Vitamin stub.
- The clean eboot is a valid `ET_SCE_EXEC` SELF with two plaintext (encryption `2`) `PT_LOAD` segments, and its module info import table parses cleanly. Its `SceProcessParam` has `process_preload_disabled` (offset `0x24`) = `0`, so preloads were not disabled.
- Unit 13's `sce_module/` contains only `libfios3.suprx` and `libult.suprx`; it does **not** ship `libc.suprx` or `libfios2.suprx`. All 56 `SceFios3` function NIDs imported by the eboot exist in both the app's `libfios3.suprx` and the firmware's `vs0/sys/external/libfios2.suprx` exports, so the NIDs are covered by the LLE firmware module once it is loaded.

### 13.2 Root cause

In `vita3k/interface.cpp` (`load_app_impl`), the preload helper used a single directory-level `is_app` flag:

```cpp
const auto is_app = fs::exists(module_app_path) && !fs::is_empty(module_app_path);
...
if (load_from_app)
    lib_load_list.emplace_back(fmt::format("app0:sce_module/{}.suprx", name));
else
    lib_load_list.emplace_back(fmt::format("vs0:sys/external/{}.suprx", name));
```

`libc` and `libfios2` were added with `load_from_app = is_app`. Because Unit 13 has a non-empty `sce_module/`, Vita3K queued `app0:sce_module/libc.suprx` and `app0:sce_module/libfios2.suprx`. Neither file exists in Unit 13, so `load_module` returned `SCE_ERROR_ERRNO_ENOENT` and `load_app_impl` aborted with `FileNotFound` before the game ever started. Games without `sce_module/` (for example Limbo, `PCSE00268`, which has no `sce_module/` and preloads the same modules from `vs0`) were unaffected.

Upstream Vita3K later fixed the same class of bug by checking each preload file individually and falling back to firmware.

### 13.3 Fix

Commit [`1de0b638`](https://github.com/isygold/Vita3K-Android/commit/1de0b638) — *Fall back to firmware preload modules when app0 lacks them* — changes the preload helper to:

- test `app0:sce_module/<name>.suprx` when app copies are preferred (`load_from_app`);
- fall back to `vs0:sys/external/<name>.suprx` when the app copy is absent but the firmware copy exists;
- skip the entry entirely when neither copy exists.

`libc` and `libfios2` pass `load_from_app = true`; other preloads remain firmware-only as before. No other behavior was changed; the input VPK and installed files were not modified.

### 13.4 Build and artifacts

- CI run: [`49876587245`](https://github.com/isygold/Vita3K-Android/actions/runs/49876587245) — **success** (Gradle + upload artifact).
- Artifact: `vita3k-1de0b638-reldebug.apk`
- Device copy: `/storage/emulated/0/Download/vita3k-1de0b638-reldebug.apk`
- Size: `31771744` bytes
- SHA-256: `2b66a8fd4bf5e13c922041c0cd3409c14436005a9c580f53321b600f16ea9429`

### 13.5 Verification

Offline verification confirms the code change and the APK artifact/hash above. Device launch of Unit 13 with build `1de0b638` is the pending confirmation step; update this section with the owner's result once the device test is reported.

### 13.6 Diagnostic instrumentation (`195a6a6a`) and log evidence

The first clean output (only `module_start` patched; eboot SHA-256 `f83493b41cd4e20318624b84de99f45c11b0f99bbc68a98d2b827b91e90e8448`) still failed after the preload fix. Build `195a6a6a` — *Mirror Android logs to Download and add loading watchdog* — mirrors logs to `/storage/emulated/0/Download/vita3k.log` and emits a 15-second watchdog dump (loading stage and guest threads with entry/pc/sp) while loading is stuck.

- CI run: [`49902410949`](https://github.com/isygold/Vita3K-Android/actions/runs/49902410949) — **success**
- Artifact: `vita3k-195a6a6a-reldebug.apk`
- Device copy: `/storage/emulated/0/Download/vita3k-195a6a6a-reldebug.apk`
- Size: `31775136` bytes
- SHA-256: `1802d4fdd69534c2120532ba0cf9cad03003ba0c649b76bc5531bad9eb60122b`

The captured log (`Dec 16 22:51`–`22:53`, local time) showed:

```
[22:51:20.789] |I| [load_module]: Loading module "app0:sce_module/steroid.suprx"
[22:51:20.789] |E| [load_module]: Failed to read module file app0:sce_module/steroid.suprx
...
[22:51:25.940] |I| [export_sceClibPrintf]: sceFiosInitialize: Unsupported paramsSize (88, most recent is 116).
[22:51:26.005] |W| [operator()]: Unimplemented sceKernelChangeThreadVfpException import called.
[22:51:26.123] |E| [MemoryRead]: Invalid read of uint32_t at address: 0x0
PC: 0x00000000,   SP: 0x801224c0,   LR: 0x810d98a3
r0 : 0x8211d378   r6 : 0x00000000
r1 : 0x0deadbee   r7 : 0x8211d2ac
...
[22:51:49.427] |W| [operator()]:   thread 0x00000006 'PCSF00034' status=run entry=0x81fbfe41 pc=0x00000000 sp=0x801224c0
```

The watchdog thread entry `0x81fbfe41` is the stale `NID_MODULE_START` export value, not `0x81093681`: the loader therefore still entered the Vitamin stub even though `module_start` itself had been repointed. Offline analysis of the caller at LR `0x810d98a3` and the import stub slots found the crash chain `0x81d92d30` (`sceIoDopen`) -> Vitamin thunk `ldr ip, [0x8213ef14]` -> 0 -> `bx ip` -> PC 0.

### 13.7 Second root cause: Vitamin I/O hooks and stale main export

Vitamin does not only insert the `steroid.suprx` loader stub. For five `SceAppUtil`/`SceLibKernel` file-I/O imports it also:

1. overwrites each imported function's original 16-byte stub slot with an ARM thunk (`movw`/`movt`/`ldr`/`bx` through a hook-table entry),
2. redirects the import-table entry to a shared dead stub slot (`0x81d92c50`) so Vita3K's ELF loader does not overwrite the injected thunks,
3. leaves `steroid.suprx` to fill the hook-table entries at runtime.

Unit 13's eboot has 39 import tables and exactly these five hooked imports:

| Library | Index | NID | Import | Old shared entry | Restored stub slot | Hook-table entry |
| --- | ---: | --- | --- | --- | --- | --- |
| SceAppUtil | 1 | `0x2db7be3b` | `sceAppUtilDrmOpen` | `0x81d92c50` | `0x81d90c20` | `0x8213ef08` |
| SceAppUtil | 4 | `0x6a140498` | `sceAppUtilDrmClose` | `0x81d92c50` | `0x81d90c50` | `0x8213ef0c` |
| SceLibKernel | 16 | `0x6c60ac61` | `sceIoOpen` | `0x81d92c50` | `0x81d92cb0` | `0x8213ef10` |
| SceLibKernel | 24 | `0xa9283dd0` | `sceIoDopen` | `0x81d92c50` | `0x81d92d30` | `0x8213ef14` |
| SceLibKernel | 26 | `0xbca5b623` | `sceIoGetstat` | `0x81d92c50` | `0x81d92d50` | `0x8213ef18` |

`0x81d92c50` is also the legitimate original stub slot of SceLibKernel index 10 (`__sce_aeabi_idiv0`); it is shared by 6 import entries before the fix and only by `__sce_aeabi_idiv0` after it, so that entry is left untouched.

Why both directions of the fix are required:

- The game's compiled calls target the original stub-slot addresses (`0x81d90c20`, `0x81d90c50`, `0x81d92cb0`, `0x81d92d30`, `0x81d92d50`), so restoring only the import-table entries would leave the injected thunk bytes in place; restoring only the bytes would be overwritten when Vita3K resolves the redirected import entries.
- The cleaner restores each import-table entry to its original contiguous 16-byte slot and writes the standard unresolved import stub (`0000e0e31eff2fe10000a0e100000000`; word 3 must be `0` because Vita3K's `load_func_imports` treats `stub[3]` as the variable-import reftable pointer) into that slot.
- The cleaner also repoints both `module_info.module_start` and the main `NID_MODULE_START` export (`0x935cd196`) at the real entry; keeping the export stale makes Vita3K enter the Vitamin stub despite `module_start` being patched.

### 13.8 Cleaner changes and verification

Python CLI `/root/vitamin-cleaner/vitamin_cleaner.py` (**1.2.0**):

- parses export records and reports `NID_MODULE_START` exports with their file offsets;
- parses import tables with entry-table file offsets, detects `movw`/`movt`/`ldr`/`bx` hook thunks in executable segments, resolves each redirected import's original contiguous stub slot (refusing ambiguous layouts), and plans the five restorations above;
- `patched_bytes()` now patches `module_start`, the main `NID_MODULE_START` export, hooked import-table entries, and hooked stub slots;
- validates before writing that the patched eboot no longer detects the Vitamin stub, has no stale `NID_MODULE_START` export, and has zero residual hook plans; repeats those checks after reopening the output archive.

Tests and verification:

- `selftest_limbo.py` updated to the v1.2 output hash `cb987d6191886eb7e92dd54b65f5d0a476902f2d05f61261764ba4844cf0c29e`; passes on `/storage/emulated/0/Download/Limbo-clean.vpk`. Limbo has no hooked imports, so only its main export was newly repointed (`0x812d96cd` -> `0x8115393d`; output differs from Vitamin-shaped input in 6 bytes total).
- New `selftest_hooks.py` builds a synthetic SELF with a redirected hooked import, ARM thunk, shared dead slot, and stale `NID_MODULE_START` export; it passes and verifies the entries, 16-byte stubs, export, and already-clean second run.
- `README.md` updated for hook/export restoration and the v1.2 hash.

Android app `/root/vitamin-cleaner-app` (**1.3.0**, `versionCode = 4`):

- commit [`f7b8573`](https://github.com/isygold/vitamin-cleaner/commit/f7b85739282e6b9267bfd0496f32dc152553921b) — *Restore Vitamin-hooked import stubs and NID_MODULE_START export* — ports the same export/import/hook detection, patching, and post-patch validation to `VitaminCleaner.kt`; adds a hooked-import JVM regression test (14 JVM tests total).
- Main CI run [`49947863244`](https://github.com/isygold/vitamin-cleaner/actions/runs/49947863244) — **success** (unit tests + APK).
- Release tag `v1.3.0` CI run [`49948294023`](https://github.com/isygold/vitamin-cleaner/actions/runs/49948294023) — **success**; GitHub release [`v1.3.0`](https://github.com/isygold/vitamin-cleaner/releases/tag/v1.3.0) publishes the APK.
- Device copy: `/storage/emulated/0/Download/vitamin-cleaner-1.3.0.apk`
- Size: `24506470` bytes
- SHA-256: `3cc3cc7e26a0dd5804aea1226f82ecd9f200dfd586ce0b11a918a01c82c18b55`

### 13.9 Repaired Unit 13 artifacts

Manual fixed eboot `/tmp/opencode/unit13-fixed2-eboot.bin`, produced by the v1.2 cleaner logic and matching the Python cleaner output byte-for-byte:

- Size: `18088004` bytes
- SHA-256: `762974a9cd430e03cdbe522d260e066333f86948ffaa2a8af78d240719ff07cc`
- Original Vitamin eboot SHA-256: `398626ccec25f276be6122896440be28b7844777e091913acb587424a0cca75b`
- Delta: 83 bytes in 22 ranges (5 restored stub slots, 5 import-entry redirects, `module_start` `0xfbfe40` -> `0x93681`, main `NID_MODULE_START` export `0x81fbfe41` -> `0x81093681`); post-patch hook plans = 0.
- Installed at `/storage/emulated/0/Download/PS_VITA/ux0/app/PCSF00034/eboot.bin`; matches the fixed2 hash.

Clean VPK rebuilt from the original split release `/storage/emulated/0/Download/MEGA Downloads/UN1T 13.zip` (installer VPK 305 files + `_ftp` 652 files, merged 957 entries including `steroid.suprx`):

- Merged Vitamin input: 896,203,897 bytes, SHA-256 `07629fa2efb557109939c740754e9079a272bd94368eaaf47f6499113ba73edd`
- Output `/storage/emulated/0/Download/Unit13-clean.vpk`: 896,688,548 bytes, SHA-256 `7ace403ddbc041fb8a547e8d5687fdb37dc92d8eeb47da257642f5cec7abaf32`
- 956 files, no `steroid.suprx`; `unzip -t` reports no errors; eboot SHA-256 matches fixed2.
- Compared with the previous clean VPK, only `eboot.bin` differs (956/956 file names identical, all other CRCs identical); the installed `PCSF00034` tree has all 956 files with matching sizes and the fixed2 eboot.

### 13.10 Pending device verification

The repaired eboot is installed and the diagnostic Vita3K build `195a6a6a` is installed. Launch Unit 13 and inspect `/storage/emulated/0/Download/vita3k.log`: expect the thread entry to be `0x81093681` instead of `0x81fbfe41` and no PC 0 crash from the Vitamin hook thunks. If startup still stalls, check the log for follow-up HLE issues already seen (`sceKernelChangeThreadVfpException` unimplemented and the `sceFiosInitialize` params-size warning) and update this section with the owner's result.

---

## Appendix A — Lifecycle log excerpt (`ccf548d1`, local time UTC+1)

```
2026-12-15 00:54:25.519 +17ms Emulator.onCreate begin
2026-12-15 00:54:26.972 +1466ms Emulator.onCreate end
2026-12-15 00:54:26.980 +1474ms Emulator.onStart
2026-12-15 00:54:26.987 +1481ms Emulator.onResume
2026-12-15 00:54:27.087 +1581ms EmuSurface.surfaceCreated
2026-12-15 00:55:00.625 +35120ms Emulator.onPause begin
2026-12-15 00:55:00.645 +35140ms Emulator.onPause end
2026-12-15 00:55:00.948 +35443ms EmuSurface.surfaceDestroyed
2026-12-15 00:55:01.079 +35573ms Emulator.onStop begin
2026-12-15 00:55:01.091 +35586ms Emulator.onStop end
2026-12-15 00:55:07.457 +41951ms Emulator.onStart
2026-12-15 00:55:07.465 +41958ms Emulator.onResume
2026-12-15 00:55:07.493 +41987ms EmuSurface.surfaceCreated
2026-12-15 00:55:59.971 +94470ms Emulator.onPause begin
2026-12-15 00:56:00.025 +94529ms Emulator.onPause end
2026-12-15 00:56:00.079 +94574ms EmuSurface.surfaceDestroyed
2026-12-15 00:56:00.150 +94644ms Emulator.onStop begin
2026-12-15 00:56:00.180 +94674ms Emulator.onStop end
```

The 00:54:25 cycle is a cold start to surface in **1,581 ms**; the 00:55:00 teardown completes in **466 ms**; resume to surface takes **36 ms**; the 00:55:59 teardown completes in **209 ms**.

## Appendix B — Raw GPU trace

One sample per second, `00:54:35`–`00:55:26`, while the app was in the foreground on the welcome/Select User screen. Values are `100 * busy / total` from `/sys/class/kgsl/kgsl-3d0/gpubusy`.

```
99.9, 99.9, 99.9, 99.5, 99.9, 99.9, 99.9, 99.9, 99.9, 99.9,
99.9, 99.9, 100.0, 100.0, 99.9, 99.9, 95.4, 99.3, 99.9, 99.9,
99.9, 98.9, 98.9, 66.5, 20.8, 76.6, 99.9, 99.9, 99.0, 99.4,
99.5, 99.0, 99.3, 99.1, 98.9, 97.8, 99.9, 99.9, 99.8, 99.9,
99.9
```

Samples 24–26 (66.5, 20.8, 76.6) coincide with the app leaving the foreground at `00:55:00.625` and returning at `00:55:07.457`. The two foreground segments average **99.58%** (n=23) and **99.41%** (n=15).

## Appendix C — GUI pacing call sites (`3c991f4f`)

```
$ grep -n -B2 -A2 "wait_for_frame_done" vita3k/main.cpp
340-        if (!emuenv.cfg.initial_setup) {
341-            while (!emuenv.cfg.initial_setup) {
342:                wait_for_frame_done(gui_frame_time);
...
405-        while (run_type == app::AppRunType::Unknown) {
406:            wait_for_frame_done(gui_frame_time);
...
534-        ZoneScopedN("Game loading");
535-        wait_for_frame_done(game_ui_frame_time);
...
560-        if (emuenv.kernel.is_threads_paused())
561-            wait_for_frame_done(game_ui_frame_time);
```

`gui_frame_time` is `1000.0 / 30.0` only when `emuenv.renderer->is_adreno_stock` is true inside `#ifdef __ANDROID__`; otherwise it is `1000.0 / 60.0`. `game_ui_frame_time` is always `1000.0 / 60.0`. The active gameplay branch (`main.cpp:557–600`) contains no `wait_for_frame_done` call.

Artifact verification:

```
$ unzip -p android-reldebug.apk lib/arm64-v8a/libVita3K.so | strings | grep -m1 "GUI frame pacing"
GUI frame pacing: {:.2f} ms per frame

$ sha256sum android-reldebug.apk
d2e3d11b1d2e876470c4a256c939136f2898e080c65d934c42372c823de672c2  android-reldebug.apk

$ stat -c '%s' android-reldebug.apk
31769372
```

## Appendix D — Commit hash rewrite map

On 2026-12-15 the 17 commits below were replayed onto `72cee295` (`upstream/android`) with the corrected author and committer. Every replayed commit has an identical tree to its original; only the author/committer identity and the resulting hash changed. The historical sections above and the CI artifact name keep the original hashes; use this table to resolve them to the current branch hashes.

| Original | Rewritten | Subject |
| --- | --- | --- |
| `1c8b5e92` | `989ebd36` | Fix GPU freeze/reboot on Adreno 610/Snapdragon 680: add shutdown flag and thread cleanup in VKContext |
| `d4b82072` | `32037699` | Update upload-artifact action from v3 to v4 |
| `126b067f` | `ba82644a` | Update NDK version from 26 to 25 for compatibility |
| `372ef081` | `5d3a16a7` | Fix NDK version to 26.1.10909125 for Gradle plugin compatibility |
| `3e1623ca` | `5959f950` | Remove ndkVersion let Gradle SDK manager handle NDK |
| `054ecd14` | `77c0cf20` | Raise minSdk to 28 for Boost getrandom support |
| `a1b3e2e8` | `2cce09ae` | Fix Vulkan GPU wait thread shutdown |
| `36246270` | `a182235b` | Build and upload debug APK in Android CI |
| `3bfe784b` | `c3913400` | Build optimized RelWithDebInfo APK for performance testing |
| `68f835a4` | `abd5bc9a` | Fix renderer wait-thread ownership and Android exit teardown |
| `1576b5b5` | `da8d7403` | Fix GUI white flash: remove overlay SurfaceView and race |
| `77d8865d` | `845e49c8` | Fix Adreno white screen and Vulkan queue hazards |
| `ccf548d1` | `51953230` | Fix suboptimal acquire and finish teardown wakeups |
| `09a47d9c` | `f22ee7f3` | Pace GUI-only frames on stock Adreno |
| `3c991f4f` | `7ee049a0` | Keep game loading and paused loops at 60 FPS |
| `c2a0a2d1` | `f5842726` | Document Adreno GUI pacing and in-game scope |
| `d6a98b8b` | `0064c9f0` | Mark 3c991f4f verified fixed on device |

The corrected identity is `AGBOOLA ISRAEL OLUWAGBOGO <israelagboola53@gmail.com>`. The `android` branch now points at `a182235b` (the rewritten `36246270`); `perf/reldebug` carries the replayed performance commits plus the note commit that adds this appendix. CI run IDs, APK bytes, and the `vita3k-3c991f4f-reldebug.apk` artifact name are unchanged.

## 2026-12-20 — J-STARS stale clean came from app 1.2.0, not 1.3.0

The stale `J-STARS ... -clean.vpk` had a 3-byte-only patch (eboot SHA-256
`aef296d2c0a4c2689be1f091b38863ca0501b90f46bb26e5adcb5983837178a1`): only
`module_start` was rewritten, while the `NID_MODULE_START` export still pointed
at `0x814f4945` and both `SceLibKernel` hook imports still redirected through
the removed `steroid.suprx` table.

The installed app at the time was byte-identical to `vitamin-cleaner-1.2.0.apk`
(SHA-256 `03be5055ad7583c4ce6476aa7d0cbe06a6ac3a72c5d9955071315769325fab23`),
not the 1.3.0 release. App 1.3.1 (`5bd9aef`) restores every export aimed at the
loader stub and validates that no export or hook redirect survives before it
writes the output. The corrected J-STARS patch remains the verified 37-byte
change with eboot SHA-256
`3b622b600c056b9c101c561e3e12589f9632246a2fba9dfba05bbb226fa474d1`.

App 1.3.1's exact `VitaminCleaner.kt` (commit `5bd9aef`, compiled against the
JVM on device) cleaned the original J-STARS VPK end to end: 138 entries,
`module_start` `0x4f4484` -> `0x25f559`, entry `0x8125fa19`, no stub, export
`0x8125fa19`, zero hook redirects. Output eboot SHA-256
`3b622b600c056b9c101c561e3e12589f9632246a2fba9dfba05bbb226fa474d1`; output
VPK SHA-256 `f1790bede4986791d19e43479fadec4555295bba35e37a242b1f6115676970e6`.
It replaced the stale `-clean.vpk` in Downloads; the APK
`vitamin-cleaner-1.3.1.apk` (SHA-256
`8af66a30606d46f426b9cedb929a4b37aac6381bf8affd1da5622bbccc70d527`) is ready
for installation.

## 2026-12-20 — Unit13 verified on `23929c32` (FIOS fix)

User confirmed Unit13 (`PCSF00034`) ran successfully on Vita3K v0.2.0
`3637-23929c32-isygold/perf/reldebug`. The installed emulator APK matches the
built artifact (`5e54869ae6e8f4e13a11a41c1113e653bcf0a2066007d1e43659c1e6b76a0636`).
The installed Unit13 tree is byte-identical to `Unit13-clean.vpk` (956 files),
so the clean VPK payload is verified too.

`vita3k_lifecycle.log` records the Unit13 surface from `01:02:21.294` to
`01:05:30.293` (+188.999 s). The captured `vita3k.log` showed Unit13 loading
`app0:/run/s4/ngp/global_resources/*` and had no crash/`PC=0` signature; that
detailed log was overwritten by a new emulator launch at `01:05:34` before
archival. The successful run is user-confirmed, and the session evidence
remains in `vita3k_lifecycle.log`.

App 1.3.1 is also installed on the device; the installed APK matches
`vitamin-cleaner-1.3.1.apk` (`8af66a30606d46f426b9cedb929a4b37aac6381bf8affd1da5622bbccc70d527`).

## 2026-12-21 — Vitamin Cleaner 1.4.1 updater verified; 1.4.2 adds legacy notice

User confirmed the signed in-app update from 1.4.0 to 1.4.1 installed in place
and that percentage progress appeared in both the notification and the in-app
progress card. This closes the signed-updater verification.

`v1.4.2` (`06d96c6`, versionCode 8) is a wording-only release: the README and
app intro now state that NoNpDrm/FAGDec are preferred, that `.vpk` is only an
archive container, and that the cleaner repairs existing Vitamin dumps only
and cannot fix corruption introduced during dumping. CI runs `50713546262`
(main) and `50713927961` (tag) passed.

- Release: https://github.com/isygold/vitamin-cleaner/releases/tag/v1.4.2
- APK: `vitamin-cleaner-1.4.2.apk`, 18,427,285 bytes
- SHA-256: `76630ed7aad49d2decb64c1a5d36b7159c3fc15ff9b0843d93fa2cb8201c0fa2`
- Signer certificate SHA-256: `FE:BF:85:02:F5:98:0C:82:1E:FF:EF:3C:99:5A:E0:B9:D3:29:D2:3A:6F:97:70:5C:81:D1:89:95:96:78:DD:78` (matches 1.4.0/1.4.1)
- Device copy: `/storage/emulated/0/Download/vitamin-cleaner-1.4.2.apk`

## 2026-12-21 — Redmi Note 11 FIFO fix ported to current upstream and PR opened

The active `Vita3K/Vita3K` tree already contains the separate stock-Adreno
render pass, serialized queue access, image-indexed present semaphores,
`eSuboptimalKHR` acquire handling, abortable/joined GPU wait thread, and
swapchain rebuild logic. The remaining piece was forcing FIFO presentation on
stock Adreno instead of preferring mailbox.

Fork `isygold/Vita3K`, branch `fix/android-stock-adreno-fifo`, commit `3ebf4de`
(on upstream `084de54`) changes only `ScreenRenderer::setup()`: stock Adreno
selects `VK_PRESENT_MODE_FIFO_KHR`; Turnip and desktop keep the existing
mailbox > fifo_relaxed > fifo selection.

Fork CI run `50715812788` passed all jobs (Android + all desktop builds +
VitaAutotests). Android artifact `vita3k-3ebf4de76-android` (`app.apk`,
104,982,798 bytes, SHA-256
`0613653c3a1f0419eb07b3f7a9b17ca1f054efbea22117fe347383b4043a2723`) was
installed on the Redmi Note 11 (`2201117TG`, Snapdragon 680, Adreno 610). The
device owner reported it runs with no UI lag and no white screen; menus,
welcome-dialog scrolling, game launch, exit, and relaunch were exercised.

PR opened: https://github.com/Vita3K/Vita3K/pull/4750. The idempotent cleanup
guard was left out because current upstream cleanup call sites appear
single-shot; keep the PR minimal unless review/testing shows otherwise.

## 2026-12-26 — FIFO fix merged into upstream Vita3K

`Vita3K/Vita3K#4750` was approved by `EXtremeExploit` (`lgtm`) on 2026-12-24,
passed all upstream checks (Android, all desktop builds, Format Check, CodeQL,
VitaAutotests), and was merged by `nishinji` on 2026-12-25 at 10:12:10 UTC as
commit `d6cb4d7c929fd2f2c40328afbf19fe22921f391e`.

The merged change is one file, 22 insertions / 15 deletions:
`vita3k/renderer/src/vulkan/screen_renderer.cpp` uses
`VK_PRESENT_MODE_FIFO_KHR` when `state.is_adreno_stock` is true and preserves
the existing present-mode selection for Turnip and desktop.

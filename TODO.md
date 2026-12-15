# TODO

## Upstream port: Adreno 610 renderer fixes to `Vita3K/Vita3K`

**Status:** Backlog — owner will implement.
**Created:** 2026-12-15
**Owner:** AGBOOLA ISRAEL OLUWAGBOGO

`perf/reldebug` is based on `Vita3K/Vita3K-Android` at `72cee295` (2025-02-22), which is release-only and dormant. Active upstream is `Vita3K/Vita3K` (`0.2.1`, versionCode 21, compileSdk 37, NDK 30, SDL3 + Compose). 890 commits landed in `Vita3K/Vita3K` between the base date and 2026-12-15. Do not rebase the whole branch; port only the still-relevant renderer changes.

### Tasks

- [ ] Port FIFO-on-stock-Adreno present mode. Reference `845e49c8` (`vita3k/renderer/src/vulkan/screen_renderer.cpp`). Upstream still prefers mailbox first; keep the non-stock path unchanged.
- [ ] Port the idempotent `cleaned_up` guard to `VKState::cleanup()` and `ScreenRenderer::cleanup()`. Reference `51953230` (`state.h`, `renderer.cpp`, `screen_renderer.cpp`).
- [ ] Confirm upstream already handles `VK_ERROR_SUBOPTIMAL_KHR` as a successful acquire and aborts/joins the GPU wait thread; do not duplicate.
- [ ] Build against current master and install on the Redmi Note 11 (`2201117TG`, Adreno 610).
- [ ] Verify: menus/game launch show no white flash or SystemUI ANR; game runs; teardown and relaunch twice with no Vulkan double-destroy; in-game FPS unchanged.
- [ ] Open a PR only after owner review. Never push directly to `Vita3K/Vita3K`.

### Out of scope

- 30 FPS GUI pacing: upstream menus are Compose and do not run the Vulkan GUI loop.
- Legacy SDL2 Java teardown/lifecycle log: replaced by the SDL3 + Compose host.
- Splash/window background: upstream already uses `#111111` and a v31 splash.

### References

- `PROGRESS_LOG.md` §7.5–7.6 and §11
- `perf/reldebug` at `19bd2081`
- Upstream: https://github.com/Vita3K/Vita3K

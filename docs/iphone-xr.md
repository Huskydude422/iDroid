# iPhone XR on iOS 18.7.12 (experimental)

A second phone target beside the iPhone 14: the iPhone XR (`iPhone11,8`, board N841AP, A12 /
T8020) on iOS 18.7.12 (22H390). It is listed in the guide and Settings as **iPhone XR** and keeps
its own root in `files/xr/`, so the iPhone 14 is not touched.

## What is in place

| Part | Where |
| --- | --- |
| The IPSW and the members the app downloads (device tree `DeviceTree.n841ap.im4p`, OS cryptex `094-32062-046.dmg.aea`, System `094-31934-046.dmg.aea`), from the IPSW's BuildManifest and ZIP directory | `tools/fwprep/install.go` (`xrDevice`), `app/.../Device.java` (`XR`), `docker/fetch-firmware.py` |
| What iBoot would fill in (chip `0x8020`, board `0x0C`, serial, model numbers), the phone's fuse state, `display-scale` 2 | `tools/fwprep/registry.go` (`xrFills`, `xrAdded`) |
| The identity ikernel answers as: 828 x 1792 at 326 ppi, @2x, `CPUFAMILY_ARM_VORTEX_TEMPEST`, Darwin 24.6.0 | `tools/fwprep/identity.go` (`phoneChips`, `darwinRelease`) and the `display_scale`, `cpu_family`, `os_release` keys of `kernel/identity.h` |
| No code patches of the iPhone 14's on this cache: they are 24B156's addresses | `patchesByBuild` in `tools/fwprep/cache.go` |

`kern.version`'s build stamp is only of the right form (the firmware's own is in its kernelcache,
which is not installed).

## What is not yet

- **The shared cache's code patches.** `patchesByBuild["22H390"]` is empty. Without the two
  QuartzCore patches the window server has no CPU fallback, so the XR needs the GPU host (the
  Mali-G720's driver is above `metal2vulkan`'s floor). The other patches of `codePatches` fix
  boot-time stalls and crashes of iOS 27; whether iOS 18 needs any of them is found by booting.
  Find each in 22H390's cache, then add it to the list and run `fwprep cache -patch-only DIR`.
- **The kernel's answers to iOS 18.** `ikernel` was checked against iOS 27's libraries; layouts
  that changed (IOKit user clients, `apple80211`, the workqueue ring) show up as failures in a boot
  log (`--log missing`).
- **The phone-only features** (camera profile D27, Sileo, the Home Screen display setting, the
  microphone, motion) are left to the iPhone 14, as for the iPad.

## On a POCO X8 Pro (Dimensity 8500-Ultra, Mali-G720 MC8, 8 GB)

- **Screen.** The phone's 2756 x 1268 panel is 19.5:9, the XR's 1792 x 828 within a fraction of
  a percent: iOS fills it with next to no bars. The guest's refresh rate is the panel's, as for
  every device (Settings can lower it).
- **CPU.** `gpu-host` reads the clusters from `cpufreq` and pins its frame threads to the fast
  ones ([gpu/soc-cpu-placement.md](gpu/soc-cpu-placement.md)); nothing of the SoC's is tabled.
- **GPU.** ARM's own driver is above `metal2vulkan`'s floor without PanVK, but reports neither
  `logicOp` nor `dualSrcBlend` (gpu/README.md). On the Mali-G615 the missing `dualSrcBlend`
  refuses backboardd's `fixed_frag_lph_cph` pipeline, which restarts iOS when an app is closed
  from the app switcher (#472). Expect the same here until the translator lowers dual-source
  blending; a boot log's `gpu-host:` lines say which pipelines were refused.
- **Memory.** 8 GB is the amount xrDroid recommends.

## GitHub Actions on a fork

The Mac jobs (`apk.yml`'s `ios`, `test.yml`'s `guest-build`) run on GitHub's hosted
`xcode-27` image (Apple Silicon only; a busy pool can leave a job unstarted, and a re-run is the
answer), or on the runner named by the repository variable `MAC_RUNNER`, with its newest Xcode
where it has no `XCODE_VERSION`. The guest tests need the iOS 27 SDK: an older Xcode does not
build them. The
iOS-side programs and the Metal bundle are built for iOS 18 there; one that does not build so is
built for 27, with a warning in the run (it then does not load on the XR). Without the
`ANDROID_KEYSTORE` secret the APK is signed with a key made for the run.

## Building for it

The iOS helpers are built for iOS 27 by default, and dyld refuses a binary built for a newer
system. Build them for iOS 18 (they still run on 27), on a Mac:

```sh
IOS_MIN=18.0 scripts/build-installer.sh
IOS_MIN=18.0 scripts/build-audio.sh
IOS_MIN=18.0 scripts/build-dns.sh
IOS_MIN=18.0 scripts/build-location.sh
IOS_MIN=18.0 scripts/build-gpu.sh bundle
scripts/build.sh && scripts/build-apk.sh
```

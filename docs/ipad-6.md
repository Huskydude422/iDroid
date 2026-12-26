# iPad (6th generation) on iPadOS 17.7.12 (experimental)

The iPad of the 6th generation, Wi-Fi (`iPad7,5`, board J71bAP, A10 / T8010) on iPadOS 17.7.12
(21H472). The guide and Settings list it as **iPad (6th generation)**; its root is in
`files/pad6/`. As the first iPhone SE's, its programs are plain arm64: the Metal bundle and
iDroid's own daemons are the `-ios15` builds (`scripts/build-gpu.sh bundle-ios15`,
`scripts/build-guest-ios15.sh`).

## As an iPad

- **Screen.** 1536 pixels (768 pt at 2x) wide, as its own, and as tall as gives it the shape of
  the phone's screen, less Android's navigation bar where that is kept (`PhoneDisplay.padPanel`,
  passed as `--panel`). On a tablet's screen it stays 1536 x 2048.
- **No home button.** Its registry has the button type of the devices without one, so it has the
  home indicator and its swipes: go home, switch apps, unlock.

## With an iPhone's interface

**iPhone interface** in Settings -> Display and graphics (the app passes `--phone-interface
--artwork-subtype 2556 --phone-display 828x1792@2`, or the subtype and screen chosen in **Device
subtype**, see [below](#device-subtypes)). iPadOS is the same system as iOS, with the
interface of both; this makes it take itself for an iPhone's everywhere but in its model's name,
which About shows:

| What asks | What answers |
| --- | --- |
| MobileGestalt's device class: UIKit's idiom, SpringBoard, apps of the system's and others | A patch of libMobileGestalt in the cache's `idroid-subtype` (`subtype` in `tools/fwprep/cache.go`), made in each process's copy where ikernel has the option |
| CoreFoundation's `NAME~iphone.EXT` and `KEY~iphone` | A patch in the same file |
| Files an iPad's firmware has under `~ipad` alone, and the iPhone's key layouts | Links under their plain names (`tools/fwprep/phoneinterface.go`) |
| String tables (`.loctable`) with an iPad's languages alone (`en~ipad`) | The same text under the plain language (`en`), worded for an iPhone (the same file) |
| The device tree's `product` node: artwork, Slide Over, Split View, Picture in Picture, Reachability | `kernel/iokit.cpp` |
| The screen and the Dynamic Island | The iPhone XR's 414 x 896 pt at 2x (the firmware's pictures are for 2x), with the iPhone 15 Pro's artwork subtype, unless another is chosen |

`locationd`, the audio server (`audiomxd`) and `corespeechd` stay an iPad's (`identity::keeps_pad`):
the first uses the motion sensors it takes an iPhone to have without asking whether they are there,
the second has no routes for an iPhone it does not know and left sound with no output, and the third,
Siri's microphone, crashed measuring its sound for an iPhone's Health. Each interface has a
Home Screen layout of its own, which changes with the switch. Apps an iPad does not come with
(Phone, Calculator, Compass, Wallet, Watch) are not in its firmware, and so not on its Home Screen.

## Device subtypes

The choice is the same on the iPhone XR (iOS 18.7.12), and in `PhoneDisplay.Subtype`. The number is
the height of an iPhone's screen in pixels. Those offered are the ones the firmware tests for
(UIKit's `UISApplicationSupportDisplayEdgeInfo`, SpringBoard's `SBHScreenTypeLookup`):

| Subtype | iPhones | Screen | iPadOS 17 | iOS 18 |
| --- | --- | --- | --- | --- |
| 1792 | XR, 11 | 414 x 896 pt at 2x | yes | yes, its own |
| 2556 | 14 Pro, 15, 15 Pro, 16 | 414 x 896 pt at 2x | yes, the default | yes |
| 2796 | 14 Pro Max, 15 Plus, 15 Pro Max, 16 Plus | 414 x 896 pt at 2x | yes | yes |
| 2622, 2868 | 16 Pro, 16 Pro Max | 414 x 896 pt at 2x | not known to it | yes |
| 2436 | X, XS, 11 Pro | 375 x 812 pt at 3x | yes | yes |
| 2688 | XS Max, 11 Pro Max | 414 x 896 pt at 3x | yes | yes |
| 2532 | 12, 12 Pro, 13, 13 Pro, 14 | 390 x 844 pt at 3x | yes | yes |
| 2778 | 12 Pro Max, 13 Pro Max, 14 Plus | 428 x 926 pt at 3x | yes | yes |

- **A Dynamic Island** has one status bar for all widths (`STUIStatusBarVisualProvider_DynamicSplit`),
  so these keep the XR's screen, which has fewer pixels. ikernel makes it a pixel shorter, or iOS
  takes it for an XR's and draws a red debug bar.
- **A notch** has a status bar for each iPhone (`..._Split1170` and the like), found by the screen's
  width in pixels and the notch's size. These have the iPhone's own screen, and ikernel leaves it as
  it is (`identity::shorten_display`).
- **The iPhone 12 mini and 13 mini** (2340) are not offered: they draw 1125 x 2436 pixels and show
  them on 1080 x 2340, which ikernel's display does not do.

## What iOS 17 and the A10 needed

- dyld takes the first version of the shared cache's dynamic region (`dyld_data    v0`).
- On an A10 the window server draws at vertical blank interrupts, which ikernel's display does not
  give; a cache patch has it run by its timer, as on every later chip.
- Its in-place copies are raster order groups. Few Android GPUs can order them: the app sets
  `M2V_UNORDERED_RASTER_GROUPS` for the GPU's host ([gpu/README.md](../gpu/README.md)).
- Its swaps name no GPU events. It asks the display for each one instead (`SwapWait`) before it
  draws again into one of its two surfaces, which ikernel answered at once: the screen's copy
  could then hold the next frame half drawn. ikernel now answers once the swap has been copied
  (`swap_wait` in `kernel/iokit.cpp`), and the GPU's host waits for the frame's own command
  buffer where nothing names it. Two threads recording one frame lost backgrounds as well: the
  app sets `REIMS_VGPU_ONE_WALK` ([gpu/README.md](../gpu/README.md)).
- Siri answers on the device, without Apple's servers, which refuse it: `AFDeviceSupportsSiriUOD`
  says no for an A10 and is patched (`pad6CodePatches` in `tools/fwprep/cache.go`), and iPadOS then
  fetches the files itself (about 600 MB for US English). Those requests need the restore version
  the firmware leaves blank (`fillRestoreVersion`), and iOS 17 an account with an identifier
  (`seedSiriAccount`). Hold the lock button. Questions only the servers can answer fail.
- A photo as wallpaper is saved as HEIC, which needs an HEVC encoder this system has none of, and
  read back by the JPEG hardware once it is saved as JPEG. Four patches (`pad6CodePatches`) save
  JPEG and PNG and read with CMPhoto's software decoder.
- The camera is the phone's, through the same Camera2 provider as iOS 26's (`guest/camera`), built
  for arm64 (`scripts/build-guest-ios15.sh`). iOS 17 has no `cameracaptured`: `mediaserverd` loads
  the plugin of the camera driver it finds in IOKit, the A10's `AppleH9CamIn`, whose
  `H9ISP.mediacapture` is in the cache. fwprep publishes the camera under that class, and a cache
  patch makes its plugin `ISP.mediacapture`, the provider, which has a factory under H9ISP's name.
  The profile is J71b's (back and front; no ultra wide). iOS 17 takes each camera's tuning from
  J71b's `CameraSetup.plist` by its module's IDs: fwprep gives the streams a `ModuleInfo` with the
  sensor of the port's `DefaultSensorIDs` and the lens, actuator and integrator of its first
  characterized module. It sets each output's frame handlers on their own.
- The microphone (Settings, Hardware and permissions) is one channel: an iPad's recording routes
  (`j71b_top_mic_general`) refuse two (`guest/audio`).
- `announced` (HomePod's Intercom) ends once or twice after a start: the call service it registers
  with is one iDroid leaves out. Nothing else uses it.
- WebKit reserves 38 GiB of addresses in one piece (`kGuestHiIos17` in `kernel/vm.h`).

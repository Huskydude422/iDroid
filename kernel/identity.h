// SPDX-License-Identifier: GPL-3.0-or-later

// Which device the firmware in the root is for: what sysctl and the framebuffer report.
// fwprep writes it beside the IOKit registry (/System/Library/Caches/idroid/identity, lines
// of key=value) from the device tree and the root's SystemVersion.plist; a root without
// the file is the phone's (iPhone14,7 on iOS 27.2.1), as every root was before there was one.
#pragma once
#include <cstdint>

namespace idroid::identity {

struct Identity {
  char machine[32] = "iPhone14,7";      // hw.machine, hw.product
  char board[32] = "D27AP";             // hw.model, hw.target
  char target_type[32] = "D27";         // hw.targettype
  char hostname[32] = "iPhone";
  char os_build[32] = "24B156";         // kern.osversion
  char os_version[32] = "27.2.1";       // kern.osproductversion
  char os_release[32] = "27.2.0";       // kern.osrelease (Darwin's version)
  char kern_version[192] =
      "Darwin Kernel Version 27.2.0: Tue Oct 13 21:26:30 PDT 2026; root:xnu-13432.42.3~28/RELEASE_ARM64_T8110";
  // hw.cpufamily and the commpage's: CPUFAMILY_ARM_BLIZZARD_AVALANCHE (A15), from XNU's
  // public mach/machine.h. An A12 root says CPUFAMILY_ARM_VORTEX_TEMPEST (0x07d34b9f).
  uint32_t cpu_family = 0xda33d83d;
  // hw.cpusubtype and the host's: CPU_SUBTYPE_ARM64E (2), or CPU_SUBTYPE_ARM64_V8 (1) for an
  // older chip's firmware, whose code is plain arm64 (an iPhone SE's A9), as XNU reports ARMv8.
  uint32_t cpu_subtype = 2;
  uint32_t panel_width = 1170, panel_height = 2532, panel_ppi = 460;
};

// Optional iOS device model identifier override (e.g. "iPhone16,2", "iPad16,6") for this boot.
bool configure_device_model(const char* model);
bool model_overridden();
// Drops MobileGestalt's cache when display geometry, Dynamic Island, the artwork subtype
// (--artwork-subtype, 0: none), or an active --device-model override changes from the previous boot. Unmodified iPad boots are left untouched unless an
// earlier override marker must be cleared. Returns true when the cache/marker was updated.
bool sync_mobilegestalt_mode(const char* root, unsigned width, unsigned height, bool dynamic_island,
                             uint32_t subtype = 0);
// Optional phone display for this boot. The dimensions are backing pixels.
bool configure_display(const char* spec);
// The display one pixel shorter, for --artwork-subtype: iOS 18 takes the status bar of a screen
// it knows (414 x 896 pt, an iPhone XR's) by its size, which has none for another iPhone's
// artwork subtype (a red debug bar instead), and that of any other screen by the subtype alone.
// Left as it is where it is that iPhone's own screen, whose height in pixels the subtype is.
void shorten_display(uint32_t subtype);
// The iPad of the 6th generation with an iPhone's interface (--phone-interface): phone() is true
// for it, while machine and the rest of the identity stay the iPad's. fwprep's patches of its cache
// (idroid-subtype) and IOKit's product node (kernel/iokit.cpp) tell the firmware.
extern bool g_phone_interface;
// Whether path is a program that stays an iPad's with an iPhone's interface: locationd, which
// takes an iPhone to have the motion sensors of one (a barometer) and uses them unasked, and the
// audio server, whose routes are the hardware's: on an iPhone it does not know, each change of
// route ends at a category it has none for ('cbkg'), and sound can stay with the device it
// starts on, before the speaker is there (Null_Device). corespeechd (Siri's microphone) measures
// what it records for an iPhone's Health, whose names an iPad's libraries lack, and crashes.
bool keeps_pad(const char* path);
// The points' scale: the identity's display_scale (an iPhone XR's 2), else 3, or this boot's display's.
unsigned display_scale();

// Read once a process, from the root set at start.
const Identity& get();
// Whether the root is a phone's (the firmware iDroid was made for), a watch's, an Apple TV's, or a Mac's.
bool phone();
bool watch();
bool homeview();
bool tv();  // tvOS family, including HomeView
bool mac();
// Whether the root's system is iOS, a phone's or an iPad's (iPadOS): what the two have in
// common and a watch's has not (launchd's personas).
bool ios();
// Darwin's major version (kern.osrelease's first number): 24 for iOS 18, 27 for iOS 27.
unsigned darwin_major();
// Whether path is the program that hosts the audio HAL and its drivers (guest/audio): audiomxd
// from iOS 16 (Darwin 22), mediaserverd before it.
bool audio_server(const char* path);

}  // namespace idroid::identity

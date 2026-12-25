#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
#
# The iPhone SE (1st generation)'s iOS 15 copies of iDroid's own guest programs: its processor
# runs arm64 (not arm64e), and iOS 15's dyld refuses a program made for a newer system or with
# the chained fixups of one (and its libobjc lacks what a newer deployment target calls, such
# as objc_claimAutoreleasedReturnValue). The same sources as build-location.sh, build-dns.sh,
# build-installer.sh, build-notify.sh, build-audio.sh, build-gamepad.sh and build-camera.sh, built again into
# build/guest-ios15 (daemons/, audio/iDroidAudio.driver, gamepad/GamepadOutput.plugin, camera/), which
# build-apk.sh packs as the -ios15 assets GuestFiles installs for the SE in place of the others.
# Each is built on its own: one that fails is left out (the SE goes without it) with a warning.
set -u
cd "$(dirname "$0")/.."
O=build/guest-ios15
rm -rf "$O" && mkdir -p "$O/daemons" "$O/audio" "$O/gamepad"
CC="xcrun -sdk iphoneos clang -arch arm64 -miphoneos-version-min=15.0"
failed=""

piece() { # name command...
  name=$1; shift
  if ! "$@"; then
    echo "build-guest-ios15.sh: $name did not build for iOS 15"
    failed="$failed $name"
  fi
}

location() {
  $CC -O1 -Wall -fobjc-arc -framework Foundation -framework CoreLocation -framework ExternalAccessory \
    guest/location/idroid-location.m -o "$O/daemons/idroid-location" &&
  codesign -f -s - --entitlements guest/location/entitlements.plist "$O/daemons/idroid-location"
}
dns() {
  $CC -O1 -Wall -fblocks -framework CoreFoundation -framework SystemConfiguration \
    guest/dns/idroid-dns.c -o "$O/daemons/idroid-dns" &&
  codesign -f -s - --entitlements guest/dns/idroid-dns.entitlements "$O/daemons/idroid-dns"
}
installd() {
  $CC -O1 -Wall -fobjc-arc -framework Foundation guest/installer/idroid-installd.m \
    -o "$O/daemons/idroid-installd" &&
  codesign -f -s - --entitlements guest/installer/entitlements.plist "$O/daemons/idroid-installd"
}
pkgclient() {
  $CC -O1 -Wall guest/installer/idroid-pkgclient.c -o "$O/daemons/idroid-pkgclient" &&
  codesign -f -s - "$O/daemons/idroid-pkgclient"
}
mapsnapshot() {
  $CC -Os -fobjc-arc -Wall -dynamiclib -install_name /usr/libexec/idroid-map-snapshot.dylib \
    -framework Foundation guest/maps/MapSnapshot.m -o "$O/daemons/idroid-map-snapshot.dylib" &&
  codesign -f -s - "$O/daemons/idroid-map-snapshot.dylib"
}
sensors() {
  $CC -Os -fobjc-arc -Wall -dynamiclib -install_name /usr/libexec/idroid-sensors.dylib \
    -framework Foundation -framework CoreLocation -framework UIKit -framework CoreMotion \
    guest/panel/Motion.m -o "$O/daemons/idroid-sensors.dylib" &&
  codesign -f -s - "$O/daemons/idroid-sensors.dylib"
}
notify() {
  $CC -O1 -Wall -fobjc-arc -Wl,-U,_xpc_endpoint_copy_listener_port_4sim -Wl,-U,_bootstrap_register \
    -framework Foundation -framework UserNotifications \
    guest/notify/idroid-notify.m guest/notify/link.m guest/notify/mirror.m -o "$O/daemons/idroid-notify" &&
  codesign -f -s - --entitlements guest/notify/entitlements.plist "$O/daemons/idroid-notify"
}
audio() {
  D="$O/audio/iDroidAudio.driver"
  mkdir -p "$D"
  IOS_HEADERS=$(xcrun --sdk iphoneos --show-sdk-path)/System/Library/Frameworks/CoreAudio.framework/Headers
  EXTRA=""
  if [ ! -f "$IOS_HEADERS/AudioServerPlugIn.h" ]; then  # as build-audio.sh
    MAC_HEADERS=$(xcrun --sdk macosx --show-sdk-path)/System/Library/Frameworks/CoreAudio.framework/Headers
    mkdir -p "$O/hal-headers/CoreAudio"
    for h in AudioServerPlugIn.h AudioHardwareBase.h; do ln -sf "$MAC_HEADERS/$h" "$O/hal-headers/CoreAudio/$h"; done
    EXTRA="-idirafter $O/hal-headers"
  fi
  # shellcheck disable=SC2086
  # IDROID_AUDIO_TAP: iOS 15's server takes no speaker without a tap stream (guest/audio).
  $CC $EXTRA -DIDROID_AUDIO_TAP=1 -O1 -Wall -Wno-unused-parameter -bundle -framework CoreFoundation -framework CoreAudio -lobjc \
    guest/audio/idroid_audio.c -o "$D/iDroidAudio" &&
  codesign -f -s - "$D/iDroidAudio" &&
  cp guest/audio/Info.plist "$D/Info.plist"
}
gamepad() {
  P="$O/gamepad/GamepadOutput.plugin"
  mkdir -p "$P"
  plutil -convert binary1 -o "$P/Info.plist" guest/gamepad/Info.plist &&
  $CC -Os -fobjc-arc -bundle -framework Foundation -framework IOKit -Wl,-undefined,dynamic_lookup \
    guest/gamepad/Output.m -o "$P/GamepadOutput" &&
  codesign -f -s - "$P"
}

# The camera provider (build-camera.sh's) for the 6th generation iPad's iOS 17, whose capture
# server (mediaserverd) loads it in place of the A10's own (tools/fwprep/cache.go). Its H.264
# encoder is registered there as well.
camera() {
  mkdir -p "$O/camera"
  $CC -O2 -dynamiclib -Wl,-not_for_dyld_shared_cache -fno-objc-arc -fno-objc-msgsend-selector-stubs \
    -framework Foundation -framework CoreMedia -framework CoreVideo -framework Accelerate \
    -framework CoreFoundation -framework VideoToolbox -Wl,-U,_BWCMSampleBufferCreateCopyWithNewPixelBuffer \
    -Wl,-U,_CMBaseObjectGetDerivedStorage,-U,_CMDerivedObjectCreate \
    -Wl,-U,_FigCaptureDeviceGetClassID,-U,_FigCaptureStreamGetClassID \
    -Wl,-install_name,/System/Library/MediaCapture/ISP.mediacapture \
    guest/camera/provider.m guest/camera/preview-layer.m guest/camera/encoder.m -o "$O/camera/ISP.mediacapture" &&
  codesign -f -s - "$O/camera/ISP.mediacapture"
}

for p in location dns installd pkgclient mapsnapshot sensors notify audio gamepad camera; do piece $p $p; done
# A piece that did not build leaves nothing half made behind.
[ -f "$O/audio/iDroidAudio.driver/iDroidAudio" ] || rm -rf "$O/audio/iDroidAudio.driver"
[ -f "$O/gamepad/GamepadOutput.plugin/GamepadOutput" ] || rm -rf "$O/gamepad/GamepadOutput.plugin"
[ -f "$O/camera/ISP.mediacapture" ] || rm -rf "$O/camera"
rm -rf "$O/hal-headers"
ls -lR "$O"
[ -z "$failed" ] || echo "build-guest-ios15.sh: not built:$failed"

#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later

# Builds the daemon that shows Android's notifications in iOS (guest/notify, arm64e, iOS SDK)
# into build/guest-notify/idroid-notify, ad hoc signed with its entitlements. The app puts it
# into the root's /usr/libexec at every boot (GuestFiles) and fwprep registers its job.
# It is built and signed beside its place and put there only once both are done: a binary
# without its entitlements could post nothing.
set -eu
cd "$(dirname "$0")/.."
O=build/guest-notify
mkdir -p "$O"
T="$O/idroid-notify.new"
rm -f "$T"
trap 'rm -f "$T"' EXIT
xcrun -sdk iphoneos clang -arch arm64e -miphoneos-version-min="${IOS_MIN:-27.0}" -O1 -Wall -fobjc-arc \
  -Wl,-U,_xpc_endpoint_copy_listener_port_4sim -Wl,-U,_bootstrap_register \
  -framework Foundation -framework UserNotifications \
  guest/notify/idroid-notify.m guest/notify/link.m guest/notify/mirror.m -o "$T"
codesign -f -s - --entitlements guest/notify/entitlements.plist "$T"
mv "$T" "$O/idroid-notify"
ls -l "$O/idroid-notify"

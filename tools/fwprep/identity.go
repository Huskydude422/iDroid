// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"

	"github.com/blacktop/go-plist"
)

// The device ikernel answers as (kernel/identity.h), where the root's firmware is not the
// phone's: the device tree's model, board and target type, the system version of the root,
// and the panel. A phone's root has no such file, and ikernel answers as it always has.
const identityFile = "identity"

const phoneModel = "iPhone14,7"

// The built-in panels, in pixels and pixels an inch, by model (Apple's published sizes).
var panels = map[string][3]int{
	"HomeAccessory17,1": {1088, 1088, 220},
	"AppleTV14,1":       {3840, 2160, 160},
	"Watch7,1":          {352, 430, 326}, "Watch7,3": {352, 430, 326}, // Series 9, 41 mm
	"Watch7,2": {396, 484, 326}, "Watch7,4": {396, 484, 326}, // Series 9, 45 mm
	"Watch7,5":       {410, 502, 338},   // Ultra 2
	"MacBookAir10,1": {2560, 1600, 227}, // MacBook Air 13" M1
	// iPad mini (6th generation)
	"iPad14,1": {1488, 2266, 326}, "iPad14,2": {1488, 2266, 326},
	"iPad7,5":    {1536, 2048, 264}, // iPad (6th generation), at @2x (768 x 1024 points)
	"iPhone11,8": {828, 1792, 326},  // iPhone XR, at @2x (414 x 896 points)
	"iPhone8,4":  {640, 1136, 326},  // iPhone SE (1st generation), at @2x (320 x 568 points)
}

// What else differs on an older iPhone or iPad than the iPhone 14 and its iPad mini: the points' scale, and its chip's
// CPU family (XNU's public mach/machine.h: CPUFAMILY_ARM_VORTEX_TEMPEST for the A12).
var phoneChips = map[string]struct {
	scale  int
	family uint32
	soc    string // the kernel's RELEASE_ARM64_ suffix
}{
	"iPhone11,8": {2, 0x07d34b9f, "T8020"},
	// CPUFAMILY_ARM_TWISTER (the A9).
	"iPhone8,4": {2, 0x92fb37c8, "S8000"},
	// CPUFAMILY_ARM_HURRICANE (the A10).
	pad6Device: {2, 0x67ceee93, "T8010"},
}

// darwinRelease is the Darwin version an iOS version runs on, for kern.osrelease and
// kern.version: iOS 18.x is Darwin 24.x (18.6 and later are 24.6.0), iOS 17.x Darwin 23.x (17.6
// and later 23.6.0), iOS 15.x Darwin 21.x (15.6 and later 21.6.0). "" for any other, which
// keeps ikernel's own (the phone's).
func darwinRelease(ios string) string {
	var major, minor int
	if n, _ := fmt.Sscanf(ios, "%d.%d", &major, &minor); n < 1 {
		return ""
	}
	switch major {
	case 18:
		return fmt.Sprintf("24.%d.0", min(minor, 6))
	case 17:
		return fmt.Sprintf("23.%d.0", min(minor, 6))
	case 15:
		return fmt.Sprintf("21.%d.0", min(minor, 6))
	}
	return ""
}

// writeIdentity writes or removes the identity beside the registry in dir, which is
// System/Library/Caches/idroid of a root (or of a directory with nothing else in it).
func writeIdentity(dir string, dt *dtNode) error {
	path := filepath.Join(dir, identityFile)
	m, _ := dt.prop("model")
	model := cstr(m)
	if model == "" || model == phoneModel {
		if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
			return err
		}
		return nil
	}
	c, _ := dt.prop("compatible")
	t, _ := dt.prop("target-type")
	lines := []string{"machine=" + model, "board=" + cstr(c), "target_type=" + cstr(t)}
	if strings.HasPrefix(model, "Watch") {
		lines = append(lines, "hostname=Apple-Watch")
	} else if model == "HomeAccessory17,1" {
		lines = append(lines, "hostname=HomeView")
	} else if strings.HasPrefix(model, "AppleTV") {
		lines = append(lines, "hostname=Apple-TV")
	} else if strings.HasPrefix(model, "Mac") {
		lines = append(lines, "hostname=Mac")
	}
	if strings.HasPrefix(model, "iPad") {
		lines = append(lines, "hostname=iPad")
	}
	var sv systemVersion
	root := filepath.Join(dir, "../../../..")
	if b, err := os.ReadFile(filepath.Join(root, "System/Library/CoreServices/SystemVersion.plist")); err == nil {
		if _, err := plist.Unmarshal(b, &sv); err == nil {
			lines = append(lines, "os_version="+sv.ProductVersion, "os_build="+sv.ProductBuildVersion)
		}
	}
	if chip, ok := phoneChips[model]; ok {
		lines = append(lines, fmt.Sprintf("display_scale=%d", chip.scale), fmt.Sprintf("cpu_family=%#x", chip.family))
		if rel := darwinRelease(sv.ProductVersion); rel != "" {
			// The release is the system's; the build stamp is not this firmware's own (that is
			// in its kernelcache, which is not installed), only its form and its chip.
			lines = append(lines, "os_release="+rel, fmt.Sprintf(
				"kern_version=Darwin Kernel Version %s: Thu Jan  1 00:00:00 PST 2026; root:xnu/RELEASE_ARM64_%s", rel, chip.soc))
		}
	}
	// A plain arm64 cache (an A9's or A10's firmware): the CPU is ARMv8, not ARMv8E. XNU's cpu_init picks
	// the subtype from the CPU's architecture, CPU_SUBTYPE_ARM64_V8 (1) for ARMv8; it never
	// reports CPU_SUBTYPE_ARM64_ALL. With 0, Procursus's firmware tool names the CPU's
	// sub-architecture "arm64", like its architecture, and writes cy+cpu.arm64 to dpkg's status
	// twice, which dpkg then refuses to read.
	if cacheMainIn(filepath.Join(root, "private/preboot/Cryptexes/OS", iosCacheDir)) == cacheMainArm64 ||
		cacheMainIn(filepath.Join(root, iosCacheDir)) == cacheMainArm64 {
		lines = append(lines, "cpu_subtype=1")
	}
	if p, ok := panels[model]; ok {
		lines = append(lines, fmt.Sprintf("panel_width=%d", p[0]), fmt.Sprintf("panel_height=%d", p[1]),
			fmt.Sprintf("panel_ppi=%d", p[2]))
	}
	return writeFileAtomic(path, []byte(strings.Join(lines, "\n")+"\n"))
}

// The system's SystemVersion.plist fields fwprep reads.
type systemVersion struct {
	ProductVersion      string
	ProductBuildVersion string
}

// systemMajor is the major version of the iOS installed at root (0 when unknown).
func systemMajor(root string) int {
	var sv systemVersion
	b, err := os.ReadFile(filepath.Join(root, "System/Library/CoreServices/SystemVersion.plist"))
	if err != nil {
		return 0
	}
	if _, err := plist.Unmarshal(b, &sv); err != nil {
		return 0
	}
	major, _ := strconv.Atoi(strings.SplitN(sv.ProductVersion, ".", 2)[0])
	return major
}

var releaseBuild = regexp.MustCompile(`^([0-9]+)([A-Z])([0-9]+)$`)

// restoreVersion is a release's build number as RestoreVersion.plist has it: 19H422 is
// 19.8.422.0.0. Empty for any other build number (a beta's ends in a letter).
func restoreVersion(build string) string {
	m := releaseBuild.FindStringSubmatch(build)
	if m == nil {
		return ""
	}
	return fmt.Sprintf("%s.%d.%s.0.0", m[1], m[2][0]-'A'+1, m[3])
}

// fillRestoreVersion writes the system's restore version where the firmware left it blank for
// the restore to fill in, as 21H472's does (19H422 comes with its own). mobileassetd sends it
// with every request for an automatic asset, as RestoreVersion,RestoreBuildGroup, and with none
// Apple's server refuses them all: 400, "Invalid RestoreVersion in the request". Siri's files are
// among them. The OS cryptex has its own, which is read as well.
func fillRestoreVersion(root string) error {
	return errors.Join(fillRestoreVersionIn(root),
		fillRestoreVersionIn(filepath.Join(root, "private/preboot/Cryptexes/OS")))
}

func fillRestoreVersionIn(system string) error {
	dir := filepath.Join(system, "System/Library/CoreServices")
	path := filepath.Join(dir, "RestoreVersion.plist")
	b, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		return nil
	} else if err != nil {
		return err
	}
	var rv map[string]any
	if _, err := plist.Unmarshal(b, &rv); err != nil {
		return err
	}
	if s, _ := rv["RestoreVersion"].(string); s != "" {
		return nil
	}
	if b, err = os.ReadFile(filepath.Join(dir, "SystemVersion.plist")); err != nil {
		return err
	}
	var sv systemVersion
	if _, err := plist.Unmarshal(b, &sv); err != nil {
		return err
	}
	v := restoreVersion(sv.ProductBuildVersion)
	if v == "" {
		return nil
	}
	if rv == nil {
		rv = map[string]any{}
	}
	rv["RestoreVersion"], rv["RestoreBuildGroup"], rv["RestoreLongVersion"] = v, "0", v+",0"
	if b, err = plist.Marshal(rv, plist.XMLFormat); err != nil {
		return err
	}
	return writeFileAtomic(path, b)
}

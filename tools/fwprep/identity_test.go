// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// An iPhone XR's root says what ikernel answers as: its panel at @2x, the A12's CPU family and
// iOS 18's Darwin release. The phone's root has no identity at all.
func TestIdentityOfAnXR(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, "System/Library/Caches/idroid")
	sv := filepath.Join(root, "System/Library/CoreServices")
	for _, d := range []string{dir, sv} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	plist := `<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict>` +
		`<key>ProductBuildVersion</key><string>22H390</string>` +
		`<key>ProductVersion</key><string>18.7.12</string></dict></plist>`
	if err := os.WriteFile(filepath.Join(sv, "SystemVersion.plist"), []byte(plist), 0o644); err != nil {
		t.Fatal(err)
	}
	tree := func(model, board, target string) *dtNode {
		return &dtNode{props: []dtProp{
			{name: "model", value: []byte(model + "\x00")},
			{name: "compatible", value: []byte(board + "\x00" + model + "\x00AppleARM\x00")},
			{name: "target-type", value: []byte(target + "\x00")},
		}}
	}
	if err := writeIdentity(dir, tree("iPhone11,8", "N841AP", "N841")); err != nil {
		t.Fatal(err)
	}
	b, err := os.ReadFile(filepath.Join(dir, identityFile))
	if err != nil {
		t.Fatal(err)
	}
	got := string(b)
	for _, want := range []string{
		"machine=iPhone11,8\n", "board=N841AP\n", "target_type=N841\n",
		"os_version=18.7.12\n", "os_build=22H390\n",
		"panel_width=828\n", "panel_height=1792\n", "panel_ppi=326\n",
		"display_scale=2\n", "cpu_family=0x7d34b9f\n", "os_release=24.6.0\n",
		"RELEASE_ARM64_T8020\n",
	} {
		if !strings.Contains(got, want) {
			t.Errorf("identity has no %q:\n%s", want, got)
		}
	}
	if err := writeIdentity(dir, tree(phoneModel, "D27AP", "D27")); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(dir, identityFile)); !os.IsNotExist(err) {
		t.Errorf("the phone's root kept an identity: %v", err)
	}
}

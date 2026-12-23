// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestPlainName(t *testing.T) {
	for name, want := range map[string]string{
		"apple-logo@2x~ipad.png": "apple-logo@2x.png", "Main~ipad.nib": "Main.nib", "dir~ipad": "dir",
		"a.png": "", "a~iphone.png": "", "a~ipadpro.png": "", "~ipad.png": "",
	} {
		if got := plainName(name); got != want {
			t.Errorf("plainName(%q) = %q, not %q", name, got, want)
		}
	}
}

func TestSyncInterface(t *testing.T) {
	root := t.TempDir()
	for _, d := range []string{registryDir, springBoardDir} {
		if err := os.MkdirAll(filepath.Join(root, d), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	icons := filepath.Join(root, springBoardDir, "IconState.plist")
	sync := func(phone bool, want string) {
		t.Helper()
		if err := syncInterface(root, phone); err != nil {
			t.Fatal(err)
		}
		if b, _ := os.ReadFile(icons); string(b) != want {
			t.Fatalf("phone %v: the layout is %q, not %q", phone, b, want)
		}
	}
	put := func(s string) {
		t.Helper()
		if err := os.WriteFile(icons, []byte(s), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	put("pad")
	sync(false, "pad")
	sync(true, "")
	put("phone")
	sync(true, "phone")
	sync(false, "pad")
	sync(true, "phone")
}

func TestLinkPhoneResources(t *testing.T) {
	root := t.TempDir()
	put := func(rel string) {
		t.Helper()
		p := filepath.Join(root, rel)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte(rel), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	put(registryDir + "/identity")
	b := "System/Library/Frameworks/A.framework/"
	for _, n := range []string{"alone~ipad.png", "both~ipad.png", "both.png", "own~ipad.png", "own~iphone.png"} {
		put(b + n)
	}
	put("Library/Wallpaper/Lake~ipad.collection/x.plist")
	put("System/Library/PrivateFrameworks/TextInputUI.framework/KBLayouts_iPad.dat")
	for range 2 {
		if err := linkPhoneResources(root); err != nil {
			t.Fatal(err)
		}
	}
	if got, err := os.ReadFile(filepath.Join(root, b, "alone.png")); err != nil || string(got) != b+"alone~ipad.png" {
		t.Errorf("alone.png is %q (%v)", got, err)
	}
	if got, _ := os.ReadFile(filepath.Join(root, b, "both.png")); string(got) != b+"both.png" {
		t.Errorf("both.png was replaced: %q", got)
	}
	if _, err := os.Stat(filepath.Join(root, "System/Library/PrivateFrameworks/TextInputUI.framework/KBLayouts_iPhone.dat")); err != nil {
		t.Error(err)
	}
	for _, n := range []string{b + "own.png", "Library/Wallpaper/Lake.collection"} {
		if _, err := os.Lstat(filepath.Join(root, n)); err == nil {
			t.Errorf("%s was made", n)
		}
	}
}

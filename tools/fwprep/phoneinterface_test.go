// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"testing"

	"github.com/blacktop/go-plist"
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

func TestPhoneTable(t *testing.T) {
	in := map[string]any{
		"en~ipad": map[string]any{"A": "Your iPad runs iPadOS, not iPad Pro", "N": map[string]any{"one": "%d iPad"}},
		"fr":      map[string]any{"A": "un"}, "fr~ipad": map[string]any{"A": "iPad"},
		"LocProvenance": map[string]any{"en~ipad": 1},
	}
	b, err := plist.Marshal(in, plist.BinaryFormat)
	if err != nil {
		t.Fatal(err)
	}
	out, err := phoneTable(b, "A.bundle/T.loctable")
	if err != nil || out == nil {
		t.Fatalf("no table: %v", err)
	}
	var got map[string]any
	if _, err := plist.Unmarshal(out, &got); err != nil {
		t.Fatal(err)
	}
	en, _ := got["en"].(map[string]any)
	if en["A"] != "Your iPhone runs iOS, not iPad Pro" {
		t.Errorf("en: %q", en["A"])
	}
	if n, _ := en["N"].(map[string]any); n["one"] != "%d iPhone" {
		t.Errorf("en, a plural: %v", en["N"])
	}
	if pad, _ := got["en~ipad"].(map[string]any); pad["A"] != "Your iPad runs iPadOS, not iPad Pro" {
		t.Errorf("the iPad's own text changed: %v", pad["A"])
	}
	if fr, _ := got["fr"].(map[string]any); fr["A"] != "un" {
		t.Errorf("a plain language was replaced: %v", fr["A"])
	}
	if again, err := phoneTable(out, "A.bundle/T.loctable"); err != nil || again != nil {
		t.Errorf("a table done before is done again (%v)", err)
	}
	// What an iPhone's keyboard page has more, in every language without it.
	name := "KeyboardSettings.bundle/Keyboard.loctable"
	if out, err = phoneTable(out, name); err != nil || out == nil {
		t.Fatalf("no keyboard table: %v", err)
	}
	got = nil
	if _, err := plist.Unmarshal(out, &got); err != nil {
		t.Fatal(err)
	}
	for _, lang := range []string{"en", "fr"} {
		if l, _ := got[lang].(map[string]any); l["REACHABLE_KEYBOARD"] != "One-Handed Keyboard" {
			t.Errorf("%s: %v", lang, l["REACHABLE_KEYBOARD"])
		}
	}
	if pad, _ := got["en~ipad"].(map[string]any); pad["REACHABLE_KEYBOARD"] != nil {
		t.Error("the iPad's own table got an iPhone's row")
	}
	if again, err := phoneTable(out, name); err != nil || again != nil {
		t.Errorf("the keyboard table is done again (%v)", err)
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

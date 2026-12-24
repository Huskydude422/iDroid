// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"

	"github.com/blacktop/go-plist"
)

func TestSeedSiriAccount(t *testing.T) {
	root := t.TempDir()
	path := filepath.Join(root, assistantPrefs)
	version := func(v string) {
		dir := filepath.Join(root, "System/Library/CoreServices")
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
		if err := writePlist(filepath.Join(dir, "SystemVersion.plist"), map[string]any{"ProductVersion": v}); err != nil {
			t.Fatal(err)
		}
	}
	seed := func() []byte {
		if err := seedSiriAccount(root); err != nil {
			t.Fatal(err)
		}
		b, _ := os.ReadFile(path)
		return b
	}
	version("17.7.12")
	if seed() != nil {
		t.Fatal("written without a Data volume")
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	version("18.7.12")
	if seed() != nil {
		t.Fatal("iOS 18 needs none")
	}
	version("17.7.12")
	if err := writePlist(path, map[string]any{"Country Code": "US"}); err != nil {
		t.Fatal(err)
	}
	first := seed()
	var got map[string]any
	if _, err := plist.Unmarshal(first, &got); err != nil {
		t.Fatal(err)
	}
	accounts, _ := got["Accounts"].(map[string]any)
	active, _ := got["Active Account"].(string)
	account, _ := accounts[active].(map[string]any)
	assistant, _ := account["Assistant Identifier"].(string)
	speech, _ := account["Speech Identifier"].(string)
	if got["Country Code"] != "US" || len(accounts) != 1 || len(assistant) != 36 || len(speech) != 36 || assistant == speech {
		t.Fatalf("%v", got)
	}
	if !bytes.Equal(first, seed()) {
		t.Fatal("an account that is there is kept")
	}
}

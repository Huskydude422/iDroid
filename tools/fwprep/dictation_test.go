// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"testing"

	"github.com/blacktop/go-plist"
)

func readDictationPrefs(t *testing.T, root string) map[string]any {
	t.Helper()
	raw, err := os.ReadFile(filepath.Join(root, dictationPrefs))
	if err != nil {
		t.Fatal(err)
	}
	prefs := map[string]any{}
	if _, err := plist.Unmarshal(raw, &prefs); err != nil {
		t.Fatal(err)
	}
	return prefs
}

func TestSeedDictationStatus(t *testing.T) {
	// No file yet: made, with an empty status.
	root := t.TempDir()
	if err := seedDictationStatus(root); err != nil {
		t.Fatal(err)
	}
	status, ok := readDictationPrefs(t, root)[dictationStatusKey].(map[string]any)
	if !ok || len(status) != 0 {
		t.Fatalf("status = %#v, want an empty dictionary", status)
	}

	// The file's other keys stay; a status the daemon wrote is kept.
	root = t.TempDir()
	path := filepath.Join(root, dictationPrefs)
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := writePlist(path, map[string]any{"Allow Explicit Content": true}); err != nil {
		t.Fatal(err)
	}
	if err := seedDictationStatus(root); err != nil {
		t.Fatal(err)
	}
	prefs := readDictationPrefs(t, root)
	if prefs["Allow Explicit Content"] != true {
		t.Errorf("other keys lost: %#v", prefs)
	}
	written := map[string]any{"en-US": map[string]any{"Installed": true}}
	prefs[dictationStatusKey] = written
	if err := writePlist(path, prefs); err != nil {
		t.Fatal(err)
	}
	if err := seedDictationStatus(root); err != nil {
		t.Fatal(err)
	}
	status, _ = readDictationPrefs(t, root)[dictationStatusKey].(map[string]any)
	if _, ok := status["en-US"]; !ok {
		t.Errorf("daemon's status replaced: %#v", status)
	}
}

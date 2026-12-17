// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"

	"github.com/blacktop/go-plist"
)

// The keyboard's dictation key asks AssistantServices whether offline dictation is
// available for its language. The answer comes from the "Offline Dictation Status"
// dictionary in com.apple.assistant.support (language -> asset status), which Siri's
// daemon writes once the speech assets have told it their state. Here there are no speech
// assets to ask (MobileAsset cannot lock com.apple.siri.understanding), so on iOS 18 the
// key is never written. While it is missing AssistantServices reads it again on every
// check and reports each time that dictation's availability changed. The keyboard then
// rebuilds its dock, which checks again: about 90 rounds a second, keeping the app's main
// thread busy for as long as the keyboard shows (typing crawls).
//
// An empty dictionary is what the daemon would write with no language installed: no
// offline dictation, and the answer stays put. It is seeded only when the key is missing,
// so a value the daemon writes later is kept.
const (
	dictationPrefs     = "private/var/mobile/Library/Preferences/com.apple.assistant.support.plist"
	dictationStatusKey = "Offline Dictation Status"
)

func seedDictationStatus(root string) error {
	if isMac(root) {
		return nil
	}
	path := filepath.Join(root, dictationPrefs)
	prefs := map[string]any{}
	raw, err := os.ReadFile(path)
	if err == nil {
		if _, err = plist.Unmarshal(raw, &prefs); err != nil {
			return err
		}
	} else if !os.IsNotExist(err) {
		return err
	}
	if _, ok := prefs[dictationStatusKey]; ok {
		return nil
	}
	prefs[dictationStatusKey] = map[string]any{}
	out, err := plist.Marshal(prefs, plist.BinaryFormat)
	if err != nil {
		return err
	}
	if err = os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return writeFileAtomic(path, out)
}

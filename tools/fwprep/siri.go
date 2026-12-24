// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"

	"github.com/blacktop/go-plist"
)

const assistantPrefs = "private/var/mobile/Library/Preferences/com.apple.assistant.plist"

// seedSiriAccount gives assistantd the account it makes when Siri signs up with Apple's server,
// which refuses this device. On iOS 17 every request carries the account's identifier, those
// answered on the device too: without one assistantd drops them ("assistantId is empty, can't
// create message") and Siri says that something went wrong. The identifiers are random and mean
// nothing to the server. assistantd takes them from here into the keychain. iOS 18 answers
// without an account, and iOS 15 has no Siri on the device for the ones run here.
func seedSiriAccount(root string) error {
	if systemMajor(root) != 17 {
		return nil
	}
	path := filepath.Join(root, assistantPrefs)
	if _, err := os.Stat(filepath.Dir(path)); os.IsNotExist(err) {
		return nil // no Data volume yet
	}
	prefs := map[string]any{}
	raw, err := os.ReadFile(path)
	if err == nil {
		if _, err = plist.Unmarshal(raw, &prefs); err != nil {
			return err
		}
	} else if !os.IsNotExist(err) {
		return err
	}
	accounts, _ := prefs["Accounts"].(map[string]any)
	if len(accounts) > 0 {
		return nil
	}
	var id [3]string
	for i := range id {
		if id[i], err = randomUUID(); err != nil {
			return err
		}
	}
	prefs["Accounts"] = map[string]any{id[0]: map[string]any{
		"Assistant Identifier": id[1], "Speech Identifier": id[2],
	}}
	prefs["Active Account"] = id[0]
	out, err := plist.Marshal(prefs, plist.BinaryFormat)
	if err != nil {
		return err
	}
	return writeFileAtomic(path, out)
}

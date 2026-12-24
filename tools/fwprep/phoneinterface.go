// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"

	"github.com/blacktop/go-plist"
)

// The iPad of the 6th generation with an iPhone's interface (ikernel's --phone-interface). An
// iPad's firmware has only an iPad's variant of what comes in one for each kind of device
// (NAME~ipad.EXT, and no NAME~iphone.EXT), which a process that takes itself for an iPhone's
// does not look for. Where there is no plain NAME.EXT either, a link of that name gives it the
// iPad's: CFBundle takes a plain name on every device, after the device's own variant, so what
// an iPad finds stays the same.

const phoneResourcesStamp = "phone-resources.version"
const phoneResourcesVersion = "4\n" // 2: phoneFiles; 3: the string tables; 4: phoneOnlyText

// What an iPhone's Settings ask of a table that an iPad's has no text for in any language, in
// iDroid's own words: the keyboard's page has rows an iPad's leaves out. In English, but for
// what a language has.
var phoneOnlyText = map[string]map[string]string{
	"KeyboardSettings.bundle/Keyboard.loctable": {
		"KEYBOARD_ALLOW_PADDLE":  "Character Preview",
		"REACHABLE_KEYBOARD":     "One-Handed Keyboard",
		"REACHABLE_OPTION_NONE":  "Off",
		"REACHABLE_OPTION_LEFT":  "Left",
		"REACHABLE_OPTION_RIGHT": "Right",
		"REACHABLE_EXPLANATION":  "Moves the keys to one side, within reach of the thumb that types.",
	},
}

// An iPad's English that says what is not so on an iPhone, by the same tables.
var phoneOwnEnglish = map[string]map[string]string{
	"KeyboardSettings.bundle/Keyboard.loctable": {"Continuous_Path": "Slide to Type"},
}

// Files of an iPhone's under names of their own, and the iPad's that serves for each. The iPad's
// keyboards have the iPhone's layouts among them, for its floating keyboard.
var phoneFiles = map[string]string{
	"System/Library/PrivateFrameworks/TextInputUI.framework/KBLayouts_iPhone.dat": "KBLayouts_iPad.dat",
}

// Where the system keeps its bundles, its removable apps' containers among them.
var phoneResourceDirs = []string{"Applications", "System/Library", "Library", "usr/lib", "usr/share",
	"private/var/containers/Bundle/Application", "private/preboot/Cryptexes/OS/System", "private/preboot/Cryptexes/App"}

// SpringBoard keeps one Home Screen, laid out for the screen and the grid it has: the iPad's six
// widget columns are no iPhone's four. Each interface has a layout of its own: at a change the
// one in use is set aside beside itself, and the other's comes back, or none, for SpringBoard
// to make its default.
const (
	springBoardDir     = "private/var/mobile/Library/SpringBoard"
	interfaceStamp     = "interface"
	interfaceAsideInfx = ".idroid-"
)

func syncInterface(root string, phone bool) error {
	now, other := "pad", "phone"
	if phone {
		now, other = other, now
	}
	stamp := filepath.Join(root, registryDir, interfaceStamp)
	was := "pad" // a root from before the stamp
	if b, err := os.ReadFile(stamp); err == nil {
		was = strings.TrimSpace(string(b))
	}
	if was != now {
		dir := filepath.Join(root, springBoardDir)
		entries, err := os.ReadDir(dir)
		if err != nil && !os.IsNotExist(err) {
			return err
		}
		// Those in use first: a layout must not be written over the one it replaces.
		for _, e := range entries {
			n := e.Name()
			if strings.Contains(n, interfaceAsideInfx) || !strings.HasPrefix(n, "IconState") && !strings.HasPrefix(n, "DesiredIconState") {
				continue
			}
			if err := os.Rename(filepath.Join(dir, n), filepath.Join(dir, n+interfaceAsideInfx+other)); err != nil {
				return err
			}
		}
		for _, e := range entries {
			if n, ok := strings.CutSuffix(e.Name(), interfaceAsideInfx+now); ok {
				if err := os.Rename(filepath.Join(dir, e.Name()), filepath.Join(dir, n)); err != nil {
					return err
				}
			}
		}
	}
	return writeFileAtomic(stamp, []byte(now+"\n"))
}

// phoneWords is an iPad's text for an iPhone: "iPad" and "iPadOS" are "iPhone" and "iOS" in every
// language, but in the name of a model (iPad Pro, which is none of an iPhone's).
func phoneWords(s string) string {
	if !strings.Contains(s, "iPad") {
		return s
	}
	var out strings.Builder
	for {
		at := strings.Index(s, "iPad")
		if at < 0 {
			out.WriteString(s)
			return out.String()
		}
		out.WriteString(s[:at])
		s = s[at+len("iPad"):]
		rest := strings.TrimLeft(strings.TrimPrefix(s, "\u00a0"), " ")
		switch {
		case strings.HasPrefix(s, "OS"):
			out.WriteString("i")
		case strings.HasPrefix(rest, "Pro") || strings.HasPrefix(rest, "Air") || strings.HasPrefix(rest, "mini"):
			out.WriteString("iPad")
		default:
			out.WriteString("iPhone")
		}
	}
}

func phoneText(v any) any {
	switch t := v.(type) {
	case string:
		return phoneWords(t)
	case map[string]any:
		out := make(map[string]any, len(t))
		for k, e := range t {
			out[k] = phoneText(e)
		}
		return out
	case []any:
		out := make([]any, len(t))
		for i, e := range t {
			out[i] = phoneText(e)
		}
		return out
	}
	return v
}

// phoneTable adds to a string table (.loctable: a property list with a dictionary of strings for
// each language) the languages it has for an iPad alone ("en~ipad"), under their plain names
// ("en"), which CFBundle takes on a device with no variant of its own, and phoneOnlyText's by the
// table's name (its bundle and file). nil where there is nothing to add.
func phoneTable(b []byte, name string) ([]byte, error) {
	if !bytes.Contains(b, []byte("~ipad")) {
		return nil, nil
	}
	var table map[string]any
	if _, err := plist.Unmarshal(b, &table); err != nil {
		return nil, err
	}
	added := false
	for k, v := range table {
		lang, ok := strings.CutSuffix(k, "~ipad")
		if !ok || table[lang] != nil || table[lang+"~iphone"] != nil {
			continue
		}
		table[lang] = phoneText(v)
		added = true
	}
	for lang, v := range table {
		words, ok := v.(map[string]any)
		if !ok || lang == "LocProvenance" || strings.Contains(lang, "~") {
			continue
		}
		for k, text := range phoneOnlyText[name] {
			if words[k] == nil {
				words[k], added = text, true
			}
		}
		if lang == "en" || strings.HasPrefix(lang, "en_") {
			for k, text := range phoneOwnEnglish[name] {
				if words[k] != text {
					words[k], added = text, true
				}
			}
		}
	}
	if !added {
		return nil, nil
	}
	return plist.Marshal(table, plist.BinaryFormat)
}

// phoneTables does so for the tables at paths, on every core: there are thousands.
func phoneTables(paths []string) error {
	next := make(chan string)
	var wg sync.WaitGroup
	var mu sync.Mutex
	var failed error
	for range runtime.NumCPU() {
		wg.Go(func() {
			for path := range next {
				b, err := os.ReadFile(path)
				if err == nil {
					if b, err = phoneTable(b, filepath.Base(filepath.Dir(path))+"/"+filepath.Base(path)); err == nil && b != nil {
						err = writeFileAtomic(path, b)
					}
				}
				if err != nil {
					mu.Lock()
					failed = errors.Join(failed, &fs.PathError{Op: "phone table", Path: path, Err: err})
					mu.Unlock()
				}
			}
		})
	}
	for _, p := range paths {
		next <- p
	}
	close(next)
	wg.Wait()
	return failed
}

// plainName is NAME.EXT for NAME~ipad.EXT, or "" for any other name.
func plainName(name string) string {
	at := strings.LastIndex(name, "~ipad")
	if at <= 0 {
		return ""
	}
	if rest := name[at+len("~ipad"):]; rest != "" && rest[0] != '.' {
		return ""
	}
	return name[:at] + name[at+len("~ipad"):]
}

// linkPhoneResources makes those links, once a root.
func linkPhoneResources(root string) error {
	stamp := filepath.Join(root, registryDir, phoneResourcesStamp)
	if b, err := os.ReadFile(stamp); err == nil && string(b) == phoneResourcesVersion {
		return nil
	}
	var failed error
	var tables []string
	for _, rel := range phoneResourceDirs {
		err := filepath.WalkDir(filepath.Join(root, rel), func(path string, d fs.DirEntry, err error) error {
			if err != nil {
				if os.IsNotExist(err) || d != nil && d.IsDir() {
					return fs.SkipDir
				}
				return err
			}
			if d.Type().IsRegular() && strings.HasSuffix(path, ".loctable") {
				tables = append(tables, path)
			}
			plain := plainName(d.Name())
			// A directory of an iPad's (a wallpaper collection) is one of a list, and would be in it twice.
			if plain == "" || !d.Type().IsRegular() {
				return nil
			}
			dir := filepath.Dir(path)
			for _, other := range []string{plain, strings.Replace(d.Name(), "~ipad", "~iphone", 1)} {
				if _, err := os.Lstat(filepath.Join(dir, other)); err == nil {
					return nil
				}
			}
			if err := os.Symlink(d.Name(), filepath.Join(dir, plain)); err != nil && !os.IsExist(err) {
				failed = errors.Join(failed, err)
			}
			return nil
		})
		if err != nil && !os.IsNotExist(err) {
			failed = errors.Join(failed, err)
		}
	}
	failed = errors.Join(failed, phoneTables(tables))
	for rel, pad := range phoneFiles {
		link := filepath.Join(root, rel)
		if _, err := os.Stat(filepath.Join(filepath.Dir(link), pad)); err != nil {
			continue
		}
		if err := os.Symlink(pad, link); err != nil && !os.IsExist(err) {
			failed = errors.Join(failed, err)
		}
	}
	if failed != nil {
		return failed
	}
	return writeFileAtomic(stamp, []byte(phoneResourcesVersion))
}

// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
)

// The iPad of the 6th generation with an iPhone's interface (ikernel's --phone-interface). An
// iPad's firmware has only an iPad's variant of what comes in one for each kind of device
// (NAME~ipad.EXT, and no NAME~iphone.EXT), which a process that takes itself for an iPhone's
// does not look for. Where there is no plain NAME.EXT either, a link of that name gives it the
// iPad's: CFBundle takes a plain name on every device, after the device's own variant, so what
// an iPad finds stays the same.

const phoneResourcesStamp = "phone-resources.version"
const phoneResourcesVersion = "2\n" // 2: phoneFiles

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
	for _, rel := range phoneResourceDirs {
		err := filepath.WalkDir(filepath.Join(root, rel), func(path string, d fs.DirEntry, err error) error {
			if err != nil {
				if os.IsNotExist(err) || d != nil && d.IsDir() {
					return fs.SkipDir
				}
				return err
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

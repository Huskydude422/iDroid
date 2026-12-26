// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"github.com/blacktop/go-plist"
)

type cameraLens struct {
	Width, Height                       int
	MaxFrameRate                        int
	PixelSize, FocalLength, LensFNumber *float64
	HasAutoFocus                        *bool
}

func lensMaxFrameRate(rate int) int {
	if rate >= 60 {
		return 60
	}
	return 30
}

// The phone's capture profile (board D27). The guest provider reads this path on every device.
const cameraProfile = "System/Library/PrivateFrameworks/CMCapture.framework/D27/AVCaptureSession.plist"

// The iPad's (iPad14,1, board J310), which CMCapture itself reads there.
const padCameraProfile = "System/Library/PrivateFrameworks/CMCapture.framework/J310/AVCaptureSession.plist"

// The 6th generation iPad's (iPad7,5, board J71b), on iOS 17: a back and a front camera.
const pad6CameraProfile = "System/Library/PrivateFrameworks/CMCapture.framework/J71b/AVCaptureSession.plist"

// The iPhone XR's (iPhone11,8, board N841): a back and a front camera, as D27's are named.
const xrCameraProfile = "System/Library/PrivateFrameworks/CMCapture.framework/N841/AVCaptureSession.plist"

// boardCameraProfile is the root's own capture profile: an iPad's or the iPhone XR's where the
// root has one, else D27's. The configured profile is written there and, for the guest
// provider, at cameraProfile.
func boardCameraProfile(root string) string {
	for _, rel := range []string{padCameraProfile, pad6CameraProfile, xrCameraProfile} {
		if _, err := os.Stat(filepath.Join(root, rel)); err == nil {
			return filepath.Join(root, rel)
		}
	}
	return filepath.Join(root, cameraProfile)
}

// The lens names the app's inventory uses, and what the guest provider makes of each: the stream
// byte its open of the kernel's device sends the app (iDroidStream) and the Fig port type its
// stream answers (iDroidPortType). "Back Ultra Wide Camera" is the back camera at its widest zoom
// ratio (the app's CameraLink.widestZoom); its D27 device is the profile's ultra wide one.
const ultraWideCamera = "Back Ultra Wide Camera"

// An iPad's only front camera (Center Stage), which becomes the "Front Camera".
const padFrontCamera = "Front Ultra Wide Camera"

var cameraLensKinds = map[string]struct {
	stream int
	port   string
}{
	"Back Camera":   {5, "PortTypeBack"},
	ultraWideCamera: {6, "PortTypeBackSuperWide"},
	"Front Camera":  {7, "PortTypeFront"},
}

// profileLensName is the inventory's name of the D27 profile device `unique`, or "" for none: the
// wide lenses by their own names, and the ultra wide one by any name that says so.
func profileLensName(unique string) string {
	switch unique {
	case "Back Camera", "Front Camera", ultraWideCamera:
		return unique
	}
	folded := strings.ToLower(strings.ReplaceAll(unique, " ", ""))
	if strings.HasPrefix(folded, "back") && (strings.Contains(folded, "ultrawide") || strings.Contains(folded, "superwide")) &&
		!strings.Contains(folded, "dual") && !strings.Contains(folded, "triple") {
		return ultraWideCamera
	}
	return ""
}

func cameraCmd(args []string) error {
	withMic := len(args) == 4 && args[3] == "-microphone"
	if len(args) != 3 && !withMic {
		return fmt.Errorf("camera needs ROOT PROVIDER CAPABILITIES.json [-microphone]")
	}
	var lenses map[string]cameraLens
	inventory, err := os.ReadFile(args[2])
	if err != nil {
		return err
	}
	if err := json.Unmarshal(inventory, &lenses); err != nil {
		return err
	}
	for name, lens := range lenses {
		if _, known := cameraLensKinds[name]; !known || lens.Width <= 0 || lens.Height <= 0 ||
			lens.Width > 4096 || lens.Height > 4096 || lens.Width*lens.Height > 4096*3072 || (lens.Width|lens.Height)&1 != 0 {
			return fmt.Errorf("unsupported camera %q geometry %dx%d", name, lens.Width, lens.Height)
		}
	}
	root := args[0]
	// An iPad or iPhone XR root has its own board's profile (and, after this, our D27 copy of it).
	path := boardCameraProfile(root)
	original := path + ".idroid-original"
	source, err := os.ReadFile(original)
	if os.IsNotExist(err) {
		source, err = os.ReadFile(path)
		if err == nil {
			err = writeFileAtomic(original, source)
		}
	}
	if err != nil {
		return err
	}
	profile, err := configureCameraProfile(source, lenses, withMic)
	if err != nil {
		return err
	}
	if path == filepath.Join(root, pad6CameraProfile) {
		if profile, err = addSensorIDs(profile, filepath.Join(filepath.Dir(path), "CameraSetup.plist")); err != nil {
			return err
		}
	}
	module, err := os.ReadFile(args[1])
	if err != nil {
		return err
	}
	if len(module) == 0 {
		return fmt.Errorf("empty camera provider")
	}
	target := filepath.Join(root, "System/Library/MediaCapture/ISP.mediacapture")
	if err = os.MkdirAll(filepath.Dir(target), 0755); err != nil {
		return err
	}
	if err = writeCameraFile(target, module); err != nil {
		return err
	}
	if err = writeCameraFile(path, profile); err != nil {
		return err
	}
	if provided := filepath.Join(root, cameraProfile); provided != path {
		if err = os.MkdirAll(filepath.Dir(provided), 0755); err != nil {
			return err
		}
		if err = writeCameraFile(provided, profile); err != nil {
			return err
		}
	}
	if err = defaultCameraEncoding(root); err != nil {
		return err
	}
	// The D27 guest selects robust panorama without a working robust processor.
	// Its high-resolution result then lacks CropRect and Camera crashes on stop.
	// Use the standard assembler for the bridged stream (on an iPhone: not the iPads).
	if path != filepath.Join(root, padCameraProfile) && path != filepath.Join(root, pad6CameraProfile) &&
		lenses["Back Camera"].Width > 0 {
		if err = seedCameraPreference(root, "com.apple.act.plist", "robustPano.enable", false); err != nil {
			return err
		}
	}
	return publishCameraServices(filepath.Join(root, registryDir, registryFile),
		cameraDriverClass(path == filepath.Join(root, pad6CameraProfile)))
}

// cameraDriverClass is the class of the camera's IOKit service: AppleCamera on iOS 26; on the 6th
// generation iPad's iOS 17, the A10's camera driver, AppleH9CamIn, by which its CMCapture picks
// the plugin to load (cache.go's patch makes that plugin the provider).
func cameraDriverClass(pad6 bool) string {
	if pad6 {
		return "AppleH9CamIn"
	}
	return "AppleCamera"
}

func configureCameraProfile(source []byte, lenses map[string]cameraLens, withMic bool) ([]byte, error) {
	var profile map[string]any
	if _, err := plist.Unmarshal(source, &profile); err != nil {
		return nil, err
	}
	devices, _ := profile["AVCaptureDevices"].([]any)
	var active []any
	var microphone map[string]any
	seen := map[string]bool{}
	// The back camera's preset names, which the ultra wide device takes where it has none.
	backPresets := map[string]any{}
	hasFront := false
	for _, entry := range devices {
		device, _ := entry.(map[string]any)
		switch unique, _ := device["uniqueName"].(string); unique {
		case "Microphone":
			microphone = device
		case "Back Camera":
			multi, _ := device["MultiStream"].(map[string]any)
			backPresets, _ = multi["AVCaptureSessionPresets"].(map[string]any)
		case "Front Camera":
			hasFront = true
		}
	}
	for _, entry := range devices {
		device, _ := entry.(map[string]any)
		unique, _ := device["uniqueName"].(string)
		name := profileLensName(unique)
		if unique == padFrontCamera && !hasFront {
			// Presented as the phone's front camera: under its own name, with the phone's port
			// type, iPadOS never opened it. Its distortion correction is the Apple ISP's.
			name = "Front Camera"
			device["uniqueName"] = name
			delete(device, "geometricDistortionCorrection")
			delete(device, "GeometricDistortionCorrectionExpandsImageDimensions")
		}
		lens, ok := lenses[name]
		if !ok || seen[name] {
			continue
		}
		seen[name] = true
		multi, _ := device["MultiStream"].(map[string]any)
		presets, _ := multi["AVCaptureSessionPresets"].(map[string]any)
		if len(presets) == 0 && name == ultraWideCamera {
			// D27's ultra wide device has no presets of its own (an S24 Ultra's firmware): it
			// takes the back camera's names, each set to this lens's own format below.
			presets = map[string]any{}
			for p := range backPresets {
				presets[p] = map[string]any{}
			}
		}
		if len(presets) == 0 {
			if name == ultraWideCamera { // optional: only this lens is left out
				fmt.Fprintf(os.Stderr, "camera: %s has no D27 session presets; left out\n", name)
				delete(seen, name)
				continue
			}
			return nil, fmt.Errorf("%s has no D27 session presets", name)
		}
		format := fmt.Sprintf("%dx%d", lens.Width, lens.Height)
		maxFPS := lensMaxFrameRate(lens.MaxFrameRate)
		video := format
		formats := map[string]any{"Common": map[string]any{}, format: map[string]any{
			"Width": lens.Width, "Height": lens.Height, "CaptureStreamFormat": format, "MaxFrameRateOverride": 30}}
		if lens.Width >= 1280 && lens.Height >= 720 {
			video = "720p30"
			formats[video] = map[string]any{"Width": 1280, "Height": 720, "CaptureStreamFormat": format, "MaxFrameRateOverride": maxFPS}
		}
		for p := range presets {
			if p == "Common" {
				continue
			}
			f := video
			presetMaxFPS := 30
			if strings.Contains(p, "Photo") {
				f = format
			} else {
				// Keep the physical stream across resolution changes, but give
				// each explicit preset its own output geometry (#2658, #3452).
				for _, size := range [][2]int{{640, 480}, {1920, 1080}, {3840, 2160}} {
					w, h := size[0], size[1]
					key := fmt.Sprintf("%dx%d", w, h)
					if strings.HasSuffix(p, key) && lens.Width >= w && lens.Height >= h {
						f = key
						formats[f] = map[string]any{"Width": w, "Height": h, "CaptureStreamFormat": format, "MaxFrameRateOverride": maxFPS}
						break
					}
				}
				if p == "AVCaptureSessionPresetHigh60" {
					presetMaxFPS = maxFPS
				}
			}
			presets[p] = map[string]any{"DeviceFormat": f, "MinFrameRate": 15, "MaxFrameRate": presetMaxFPS}
		}
		// ARKit world tracking selects a 4:3 MultiCam-capable back-camera format
		// (1920x1440 or 1440x1080 at 30 fps) from AVCaptureDeviceFormats.
		if name == "Back Camera" {
			for _, size := range [][2]int{{1920, 1440}, {1440, 1080}} {
				w, h := size[0], size[1]
				if lens.Width < w || lens.Height < h {
					continue
				}
				key := fmt.Sprintf("%dx%d", w, h)
				if existing, ok := formats[key].(map[string]any); ok {
					existing["MultiCamSupported"] = true
				} else {
					formats[key] = map[string]any{
						"Width":                w,
						"Height":               h,
						"CaptureStreamFormat":  format,
						"MaxFrameRateOverride": 30,
						"MultiCamSupported":    true,
					}
				}
			}
		}
		if _, ok := device["visionDataDeliverySupported"]; ok {
			device["visionDataDeliverySupported"] = false
		}
		device["stillImageNoiseReductionAndFusionScheme"] = 0
		device["MultiStream"] = map[string]any{"AVCaptureSessionPresets": presets, "AVCaptureDeviceFormats": formats,
			"FigCaptureStreamFormats": map[string]any{format: map[string]any{"SensorWidth": lens.Width, "SensorHeight": lens.Height, "MaxFrameRate": maxFPS}}}
		if lens.HasAutoFocus != nil {
			device["hasAutoFocus"] = *lens.HasAutoFocus
			if !*lens.HasAutoFocus {
				device["smoothAutoFocusSupported"] = false
			}
		}
		props := map[string]any{}
		for key, value := range map[string]*float64{"PixelSize": lens.PixelSize, "FocalLength": lens.FocalLength, "LensFNumber": lens.LensFNumber} {
			if value != nil {
				props[key] = *value
			}
		}
		device["iDroidLensProperties"] = props
		kind := cameraLensKinds[name]
		device["iDroidStream"] = kind.stream
		device["iDroidPortType"] = kind.port
		active = append(active, device)
	}
	// The ultra wide lens is optional: a profile without its device keeps the other two.
	want := len(lenses)
	if _, wide := lenses[ultraWideCamera]; wide && !seen[ultraWideCamera] {
		fmt.Fprintf(os.Stderr, "camera: the D27 profile has no ultra wide device; %s left out\n", ultraWideCamera)
		want--
	}
	if len(active) == 0 || len(active) != want {
		return nil, fmt.Errorf("no matching D27 profile for the available lenses")
	}
	// Camera needs the firmware audio presets to create its AVCaptureDeviceInput.
	// With no HAL input, advertising it stalls video capture at audio session startup.
	if withMic && microphone != nil {
		active = append(active, microphone)
	}
	profile["AVCaptureDevices"] = active
	// Trim the firmware's large initial camera memory pools and turn off Apple-ISP/Neural
	// effects (Portrait blur/lighting, SemanticRendering, SoftISP, SmartCamera) that the
	// Camera2 NV12 passthrough never uses, so cameracaptured fits alongside iOS on 8 GB
	// phones without pinning hundreds of megabytes or prewarming unused compute shaders.
	if common, ok := profile["AVCaptureDeviceCommonSettings"].(map[string]any); ok {
		if _, ok := common["initialMemoryPoolSizeDistributionsMB"].(map[string]any); ok {
			common["initialMemoryPoolSizeDistributionsMB"] = map[string]any{
				"Default": 8, "RealTime": 24, "WriteCombine": 4,
			}
		}
		for _, k := range []string{
			"BackgroundBlurSupported", "BackgroundReplacementSupported",
			"ReactionEffectsSupported", "StudioLightingSupported",
			"smartCameraSupported", "softISPSupported",
			"livePhotoVitalityScoringSupported", "objectDetectionSupported",
			"faceTrackingSupported", "visionDataDeliverySupported",
		} {
			if _, ok := common[k]; ok {
				common[k] = false
			}
		}
		for _, k := range []string{"SemanticRenderingVersion", "SWFRVersion", "DCProcessorVersion"} {
			if _, ok := common[k]; ok {
				common[k] = 0
			}
		}
	}
	return plist.Marshal(profile, plist.BinaryFormat)
}

// addSensorIDs gives each camera of a profile its stream's ModuleInfo, which the provider answers
// from iDroidLensProperties: the ID of the board's own sensor of its port (CameraSetup.plist's
// DefaultSensorIDs, as "0x0229"), and the lens, actuator and integrator of the first module its
// tuning characterizes (0 where it has none; the focus ID is the actuator's). iOS 17's CMCapture takes the sensor's tuning, which
// it cannot do without, from CameraSetup.plist by that ID ("sensorIDDictionary != NULL"), and its
// motion processing wants the others ("lensIDcf && actuatorIDcf && integratorIDcf"), and finds its
// focal length by them only with a focus ID beside them.
func addSensorIDs(profile []byte, setupPath string) ([]byte, error) {
	raw, err := os.ReadFile(setupPath)
	if err != nil {
		return nil, err
	}
	var setup struct {
		TuningParameters map[string]any
	}
	if _, err := plist.Unmarshal(raw, &setup); err != nil {
		return nil, err
	}
	defaults, _ := setup.TuningParameters["DefaultSensorIDs"].(map[string]any)
	var p map[string]any
	if _, err := plist.Unmarshal(profile, &p); err != nil {
		return nil, err
	}
	devices, _ := p["AVCaptureDevices"].([]any)
	for _, entry := range devices {
		device, _ := entry.(map[string]any)
		port, _ := device["iDroidPortType"].(string)
		id, ok := defaults[port].(string)
		if port == "" || !ok {
			continue
		}
		var sensor uint64
		if _, err := fmt.Sscanf(id, "0x%x", &sensor); err != nil {
			return nil, fmt.Errorf("sensor ID %q of %s: %v", id, port, err)
		}
		module := map[string]any{"sensorID": sensor, "ModuleLensID": uint64(0), "ModuleActuatorID": uint64(0),
			"ModuleIntegratorID": uint64(0)}
		tunings, _ := setup.TuningParameters[port].(map[string]any)
		tuning, _ := tunings[id].(map[string]any)
		if modules, _ := tuning["FocalLengthCharacterization"].([]any); len(modules) > 0 {
			first, _ := modules[0].(map[string]any)
			for key, name := range map[string]string{"ModuleLensID": "LensID", "ModuleActuatorID": "ActuatorID",
				"ModuleIntegratorID": "IntegratorID"} {
				if ids, _ := first[name].([]any); len(ids) > 0 {
					if v, ok := ids[0].(uint64); ok {
						module[key] = v
					}
				}
			}
		}
		module["ModuleFocusID"] = module["ModuleActuatorID"]
		props, _ := device["iDroidLensProperties"].(map[string]any)
		if props == nil {
			props = map[string]any{}
		}
		props["ModuleInfo"] = module
		device["iDroidLensProperties"] = props
	}
	return plist.Marshal(p, plist.BinaryFormat)
}

func writeCameraFile(path string, data []byte) error {
	old, err := os.ReadFile(path)
	if err == nil && bytes.Equal(old, data) {
		return nil
	}
	if err != nil && !os.IsNotExist(err) {
		return err
	}
	return writeFileAtomic(path, data)
}

// The D27 software capture path can encode JPEG. Only seed the default when
// the guest user has not already selected a capture format.
func defaultCameraEncoding(root string) error {
	return seedCameraPreference(root, "com.apple.camera.plist", "CAMUserPreferenceCaptureEncodingBehavior", 1)
}

func seedCameraPreference(root, file, key string, value any) error {
	path := filepath.Join(root, "private/var/mobile/Library/Preferences", file)
	prefs := map[string]any{}
	raw, err := os.ReadFile(path)
	if err == nil {
		if _, err = plist.Unmarshal(raw, &prefs); err != nil {
			return err
		}
	} else if !os.IsNotExist(err) {
		return err
	}
	if _, ok := prefs[key]; ok {
		return nil
	}
	prefs[key] = value
	if key == "CAMUserPreferenceCaptureEncodingBehavior" {
		// CameraUI otherwise migrates Most Compatible back to High Efficiency
		// on first launch, requesting a file type the software encoder lacks.
		prefs["CAMUserPreferenceDidPerformSpatialOverCaptureHighEfficiencyUpgrade"] = true
	}
	out, err := plist.Marshal(prefs, plist.BinaryFormat)
	if err != nil {
		return err
	}
	if err = os.MkdirAll(filepath.Dir(path), 0755); err != nil {
		return err
	}
	return writeFileAtomic(path, out)
}

func publishCameraServices(path, driver string) error {
	tree, err := readRegistry(path)
	if err != nil {
		return err
	}
	_, children, _ := registryNodes(tree)
	for _, child := range children {
		platform, services, _ := registryNodes(child)
		class, _ := platform.get("class")
		if class != vStr("AppleARMPE") {
			continue
		}
		ids := &ids{maxRegistryID(tree) + 1}
		for _, s := range cameraServices(ids, driver) {
			idx := -1
			for i, entry := range services {
				node, _, _ := registryNodes(entry)
				cls, _ := node.get("class")
				if cls == vStr(s.class) {
					id, _ := node.get("id")
					v, ok := id.(vNum)
					if !ok {
						return fmt.Errorf("invalid %s service ID", s.class)
					}
					s.id = uint64(v)
					idx = i
					break
				}
			}
			if idx < 0 {
				services = append(services, nodeValue(s))
			} else {
				services[idx] = nodeValue(s)
			}
		}
		platform.set("children", services)
		return writeCameraFile(path, serializeRegistry(tree))
	}
	return fmt.Errorf("camera registry has no AppleARMPE")
}

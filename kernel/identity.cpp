// SPDX-License-Identifier: GPL-3.0-or-later

#include "identity.h"

#include <fcntl.h>
#include <unistd.h>

#include <cstdio>
#include <initializer_list>
#include <cstdlib>
#include <cstring>

#include "path.h"

namespace idroid::identity {

bool g_phone_interface = false;

namespace {

Identity g_id;
bool g_loaded = false;
unsigned g_scale = 3;

void set(char* dst, size_t cap, const char* v) { snprintf(dst, cap, "%s", v); }

void apply(const char* k, const char* v) {
  if (!*v) return;
  if (!strcmp(k, "machine")) set(g_id.machine, sizeof g_id.machine, v);
  else if (!strcmp(k, "board")) set(g_id.board, sizeof g_id.board, v);
  else if (!strcmp(k, "target_type")) set(g_id.target_type, sizeof g_id.target_type, v);
  else if (!strcmp(k, "hostname")) set(g_id.hostname, sizeof g_id.hostname, v);
  else if (!strcmp(k, "os_build")) set(g_id.os_build, sizeof g_id.os_build, v);
  else if (!strcmp(k, "os_version")) set(g_id.os_version, sizeof g_id.os_version, v);
  else if (!strcmp(k, "os_release")) set(g_id.os_release, sizeof g_id.os_release, v);
  else if (!strcmp(k, "kern_version")) set(g_id.kern_version, sizeof g_id.kern_version, v);
  else if (!strcmp(k, "cpu_family")) g_id.cpu_family = static_cast<uint32_t>(strtoul(v, nullptr, 0));
  else if (!strcmp(k, "cpu_subtype")) g_id.cpu_subtype = static_cast<uint32_t>(strtoul(v, nullptr, 0));
  else if (!strcmp(k, "panel_width")) g_id.panel_width = static_cast<uint32_t>(atoi(v));
  else if (!strcmp(k, "panel_height")) g_id.panel_height = static_cast<uint32_t>(atoi(v));
  else if (!strcmp(k, "panel_ppi")) g_id.panel_ppi = static_cast<uint32_t>(atoi(v));
  else if (!strcmp(k, "display_scale") && (atoi(v) == 2 || atoi(v) == 3)) g_scale = static_cast<unsigned>(atoi(v));
}

}  // namespace

const Identity& get() {
  if (g_loaded) return g_id;
  g_loaded = true;
  char hp[path::kMax];
  if (path::resolve("/System/Library/Caches/idroid/identity", true, hp) != 0) return g_id;
  int fd = open(hp, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return g_id;
  char buf[2048];
  ssize_t n = read(fd, buf, sizeof buf - 1);
  close(fd);
  if (n <= 0) return g_id;
  buf[n] = 0;
  for (char* line = buf; line && *line;) {
    char* nl = strchr(line, '\n');
    if (nl) *nl = 0;
    if (char* eq = strchr(line, '=')) {
      *eq = 0;
      apply(line, eq + 1);
    }
    line = nl ? nl + 1 : nullptr;
  }
  if (!g_id.panel_width || !g_id.panel_height || !g_id.panel_ppi) {
    Identity phone;
    g_id.panel_width = phone.panel_width, g_id.panel_height = phone.panel_height, g_id.panel_ppi = phone.panel_ppi;
  }
  return g_id;
}

unsigned display_scale() {
  get();  // the identity's scale, before any display of this boot's replaces it
  return g_scale;
}

bool configure_display(const char* spec) {
  if (!phone()) return false;
  // PhoneDisplay rounds to even points from the stock aspect through 21:9, or 22.5:9 when the
  // app's Immersive setting is on. Its WIDTHS are these with its XR_WIDTHS, the iPhone XR's 375,
  // 390, 414 and 428 (PhoneDisplayTest and tests/host/identitytest.cpp check both sides).
  unsigned w, h, scale;
  if (sscanf(spec, "%4ux%4u@%1u", &w, &h, &scale) != 3) return false;
  for (unsigned points : {320u, 346u, 360u, 375u, 390u, 406u, 414u, 428u, 460u, 520u}) {
    if ((scale == 2 || scale == 3) && w == points * scale && h % (2 * scale) == 0 &&
        h >= 2 * ((points * 422 + 195) / 390) * scale && h <= 2 * ((points * 5 + 2) / 4) * scale) {
      char mode[32];
      snprintf(mode, sizeof mode, "%ux%u@%u", w, h, scale);
      if (strcmp(spec, mode)) continue;
      g_id.panel_width = w;
      g_id.panel_height = h;
      g_id.panel_ppi = (460 * w + 585) / 1170;
      g_scale = scale;
      return true;
    }
  }
  return false;
}

void shorten_display(uint32_t subtype) {
  get();
  if (g_id.panel_height != subtype) --g_id.panel_height;
}

bool keeps_pad(const char* path) {
  return g_phone_interface &&
         (!strcmp(path, "/usr/libexec/locationd") || audio_server(path) ||
          !strcmp(path, "/System/Library/PrivateFrameworks/CoreSpeech.framework/corespeechd"));
}

bool phone() { return g_phone_interface || strncmp(get().machine, "iPhone", 6) == 0; }
bool homeview() { return strcmp(get().machine, "HomeAccessory17,1") == 0; }
bool tv() {
  return strncmp(get().machine, "AppleTV", 7) == 0 || homeview();
}
bool watch() { return strncmp(get().machine, "Watch", 5) == 0; }
bool mac() { return strncmp(get().machine, "Mac", 3) == 0; }

bool ios() { return phone() || strncmp(get().machine, "iPad", 4) == 0; }

unsigned darwin_major() { return static_cast<unsigned>(atoi(get().os_release)); }

bool audio_server(const char* path) {
  return !strcmp(path, ios() && darwin_major() < 22 ? "/usr/sbin/mediaserverd" : "/usr/libexec/audiomxd");
}

}  // namespace idroid::identity

// SPDX-License-Identifier: GPL-3.0-or-later

// IOSurface.framework's shared events (IOSurfaceSharedEvent): a 64-bit value that only goes up,
// which any process holding the event's port sets, reads, waits for or asks to be told of. The
// system's neural networks (Espresso) make one for every network they run.
//
// The calls and their arguments are as IOSurface.framework makes them of its IOSurfaceRoot
// connection: methods 36 (create), 38 (look up a port), 39 (tell a listener at a value), 40 (add
// a listener, asynchronous) and 41 (remove one); traps 6 (wait) and 7 (signal).
#pragma once
#include <cstddef>
#include <cstdint>

namespace idroid::surface_event {

// Before the first fork: the events are every process's.
void init();

// Event options, as -supportsRollback and -supportsLowLatencySignalAndWait read them.
inline constexpr uint64_t kRollback = 1;

// Whether method() answers this selector of IOSurfaceRoot's.
constexpr bool is_method(uint32_t selector) {
  return selector == 36 || selector == 38 || selector == 39 || selector == 41;
}
// Returns an IOReturn. out has room for out_count words.
int32_t method(uint32_t selector, const uint64_t* in, size_t in_count, uint64_t* out, size_t out_count);

// Method 40: messages for this listener go to wake_port with these references, of which
// refs[2] (the callback's refcon) is the name the listener goes by in methods 39 and 41.
inline constexpr uint32_t kAddListener = 40;
int32_t add_listener(uint32_t wake_port, const uint64_t refs[8]);

// Trap 6: waits for the event of this port to reach value.
int32_t wait(uint32_t port, uint64_t value, uint64_t timeout_ms);
// Trap 7.
int32_t signal(uint32_t port, uint64_t value);

// The last send right to an event's port is gone (under the IPC lock).
void port_gone(uint64_t event);

}  // namespace idroid::surface_event

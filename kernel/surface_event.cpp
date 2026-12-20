// SPDX-License-Identifier: GPL-3.0-or-later

#include "surface_event.h"

#include <time.h>
#include <unistd.h>

#include <atomic>
#include <cstring>
#include <vector>

#include "ipc.h"
#include "shm.h"
#include "signals.h"

namespace idroid::surface_event {
namespace {

constexpr int32_t kIOReturnNoMemory = static_cast<int32_t>(0xe00002bd);
constexpr int32_t kIOReturnBadArgument = static_cast<int32_t>(0xe00002c2);
constexpr int32_t kIOReturnUnsupported = static_cast<int32_t>(0xe00002c7);
constexpr int32_t kIOReturnTimeout = static_cast<int32_t>(0xe00002d6);
constexpr int32_t kIOReturnAborted = static_cast<int32_t>(0xe00002eb);

// In the shared arena, which every process maps at one address: the framework reads `value`
// where it lies.
struct Event {
  std::atomic<uint64_t> value;
  std::atomic<uint32_t> changes;  // what waiters sleep on
  uint32_t refs;                  // the port's, and each waiter's (Table::lock)
  bool port;                      // has one still
  uint64_t id, options;
  Event* next;
};

struct Listener {
  uint64_t wake;  // ipc::wake_port_hold's key
  uint64_t refs[8];
  int32_t pid;  // the host's: whose names refs[2] is one of
  Listener* next;
};

// Method 39's: tell `listener` when the event is at `value`.
struct Pending {
  Event* event;
  Listener* listener;
  uint64_t value, object, block;  // object and block are the caller's own
  Pending* next;
};

// The lock is a leaf: no IPC call is made under it, and the IPC lock may be held outside it.
struct Table {
  shm::Lock lock;
  Event* events;
  Listener* listeners;
  Pending* pending;
  uint64_t last_id;
};
Table* g = nullptr;

// The message IOKit answers an asynchronous call with (IOKit/OSMessageNotification.h): an
// OSNotificationHeader64 and an IOAsyncCompletionContent, whose arguments follow its 32-bit
// result unpadded.
constexpr uint32_t kOSNotificationMessageID = 53;
constexpr uint32_t kIOAsyncCompletionNotificationType = 150;
struct __attribute__((packed)) Completion {
  uint32_t content_size, notification_type;
  uint64_t refs[8];
  int32_t result;
  uint64_t args[3];  // the block, and what the framework calls it with: the event and its value
};
static_assert(sizeof(Completion) == 100);

struct Due {
  uint64_t wake;
  Completion message;
};

template <typename T, typename F>
void remove_if(T** at, F which) {
  while (T* n = *at) {
    if (which(*n)) {
      *at = n->next;
      shm::free(n);
    } else {
      at = &n->next;
    }
  }
}

// Under the lock: the event of a port's data, if there still is one.
Event* find(uint64_t data) {
  for (Event* e = g->events; e; e = e->next)
    if (reinterpret_cast<uint64_t>(e) == data) return e;
  return nullptr;
}

void unref(Event* e) {
  if (--e->refs) return;
  remove_if(&g->events, [&](Event& x) { return &x == e; });
}

bool of_port(uint32_t port, uint64_t* data) {
  return g && ipc::kobject_of(port, data) == mig::Kobj::kIoSurfaceEvent;
}

Completion completion(const Pending& p, uint64_t value) {
  Completion c{};
  c.content_size = sizeof c.result + sizeof c.args;
  c.notification_type = kIOAsyncCompletionNotificationType;
  memcpy(c.refs, p.listener->refs, sizeof c.refs);
  c.args[0] = p.block;
  c.args[1] = p.object;
  c.args[2] = value;
  return c;
}

// Under the lock: takes the event's notifications that are due off the list.
void take_due(Event* e, std::vector<Due>* due) {
  const uint64_t now = e->value.load(std::memory_order_acquire);
  remove_if(&g->pending, [&](Pending& p) {
    if (p.event != e || p.value > now) return false;
    due->push_back({p.listener->wake, completion(p, now)});
    return true;
  });
}

void send(const std::vector<Due>& due) {
  for (const Due& d : due)
    ipc::wake_port_send(d.wake, kOSNotificationMessageID, &d.message, sizeof d.message);
}

// Takes off the listeners `which` picks, with what they wait for.
template <typename F>
bool drop_listeners(F which) {
  std::vector<uint64_t> wakes;
  {
    shm::Hold h(g->lock);
    remove_if(&g->pending, [&](Pending& p) { return which(*p.listener); });
    remove_if(&g->listeners, [&](Listener& l) {
      if (!which(l)) return false;
      wakes.push_back(l.wake);
      return true;
    });
  }
  for (uint64_t w : wakes) ipc::wake_port_drop(w);
  return !wakes.empty();
}

// The listeners of processes that have ended.
void sweep() {
  std::vector<uint64_t> wakes;
  {
    shm::Hold h(g->lock);
    for (Listener* l = g->listeners; l; l = l->next) wakes.push_back(l->wake);
  }
  for (uint64_t w : wakes)
    if (!ipc::wake_port_alive(w)) drop_listeners([&](const Listener& l) { return l.wake == w; });
}

int64_t now_ns() {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec * 1000000000ll + t.tv_nsec;
}

int32_t create(uint64_t options, uint64_t* out) {
  Event* e = shm::make<Event>();
  if (!e) return kIOReturnNoMemory;
  e->refs = 1;
  e->port = true;
  e->options = options;
  {
    shm::Hold h(g->lock);
    e->id = ++g->last_id;
    e->next = g->events;
    g->events = e;
  }
  const uint32_t port = ipc::kobject_port(mig::Kobj::kIoSurfaceEvent, reinterpret_cast<uint64_t>(e));
  if (!port) {
    port_gone(reinterpret_cast<uint64_t>(e));
    return kIOReturnNoMemory;
  }
  out[0] = port;
  out[1] = reinterpret_cast<uint64_t>(&e->value);
  return 0;
}

int32_t notify(uint64_t listener, uint64_t data, uint64_t value, uint64_t object, uint64_t block) {
  std::vector<Due> due;
  {
    shm::Hold h(g->lock);
    Event* e = find(data);
    Listener* l = g->listeners;
    while (l && (l->pid != getpid() || l->refs[2] != listener)) l = l->next;
    if (!e || !l) return kIOReturnBadArgument;
    Pending* p = shm::make<Pending>();
    if (!p) return kIOReturnNoMemory;
    *p = {e, l, value, object, block, nullptr};
    Pending** at = &g->pending;  // at the end: those of one value are told in their order
    while (*at) at = &(*at)->next;
    *at = p;
    take_due(e, &due);  // the value may be there already
  }
  send(due);
  return 0;
}

}  // namespace

void init() {
  if (g) return;
  g = shm::make<Table>();
  ipc::g_surface_event_gone = port_gone;
}

int32_t method(uint32_t selector, const uint64_t* in, size_t in_count, uint64_t* out, size_t out_count) {
  if (!g) return kIOReturnUnsupported;
  uint64_t data;
  switch (selector) {
    case 36:  // create(options) -> port, where the value is
      if (in_count != 1 || out_count < 2) return kIOReturnBadArgument;
      return create(in[0], out);
    case 38: {  // look up(port) -> (not read), where the value is, trace id, options
      if (in_count != 1 || out_count < 4 || !of_port(static_cast<uint32_t>(in[0]), &data))
        return kIOReturnBadArgument;
      shm::Hold h(g->lock);
      const Event* e = find(data);
      if (!e) return kIOReturnBadArgument;
      out[0] = in[0];
      out[1] = reinterpret_cast<uint64_t>(&e->value);
      out[2] = e->id;
      out[3] = e->options;
      return 0;
    }
    case 39:  // tell at a value(port, listener, the event object, the block, value)
      if (in_count != 5 || !of_port(static_cast<uint32_t>(in[0]), &data)) return kIOReturnBadArgument;
      return notify(in[1], data, in[4], in[2], in[3]);
    case 41:  // remove a listener(listener)
      if (in_count != 1) return kIOReturnBadArgument;
      return drop_listeners([&](const Listener& l) { return l.pid == getpid() && l.refs[2] == in[0]; })
                 ? 0 : kIOReturnBadArgument;
    default:
      return kIOReturnUnsupported;
  }
}

int32_t add_listener(uint32_t wake_port, const uint64_t refs[8]) {
  if (!g) return kIOReturnUnsupported;
  sweep();
  const uint64_t wake = ipc::wake_port_hold(wake_port);
  if (!wake) return kIOReturnBadArgument;
  Listener* l = shm::make<Listener>();
  if (!l) {
    ipc::wake_port_drop(wake);
    return kIOReturnNoMemory;
  }
  l->wake = wake;
  memcpy(l->refs, refs, sizeof l->refs);
  l->pid = getpid();
  shm::Hold h(g->lock);
  l->next = g->listeners;
  g->listeners = l;
  return 0;
}

int32_t wait(uint32_t port, uint64_t value, uint64_t timeout_ms) {
  uint64_t data;
  if (!of_port(port, &data)) return kIOReturnBadArgument;
  Event* e;
  {
    shm::Hold h(g->lock);
    e = find(data);
    if (!e) return kIOReturnBadArgument;
    ++e->refs;
  }
  // A timeout past what nanoseconds count is for ever.
  const bool forever = timeout_ms > static_cast<uint64_t>(INT64_MAX) / 2000000;
  const int64_t deadline = forever ? 0 : now_ns() + static_cast<int64_t>(timeout_ms) * 1000000;
  int32_t result = 0;
  while (true) {
    const uint32_t seen = e->changes.load(std::memory_order_acquire);
    if (e->value.load(std::memory_order_acquire) >= value) break;
    if (thread_ending()) { result = kIOReturnAborted; break; }
    const int64_t left = forever ? -1 : deadline - now_ns();
    if (!forever && left <= 0) { result = kIOReturnTimeout; break; }
    shm::wait(&e->changes, seen, left);
  }
  shm::Hold h(g->lock);
  unref(e);
  return result;
}

int32_t signal(uint32_t port, uint64_t value) {
  uint64_t data;
  if (!of_port(port, &data)) return kIOReturnBadArgument;
  std::vector<Due> due;
  {
    shm::Hold h(g->lock);
    Event* e = find(data);
    if (!e) return kIOReturnBadArgument;
    // Only an event made for it goes back.
    if (value > e->value.load(std::memory_order_relaxed) || (e->options & kRollback))
      e->value.store(value, std::memory_order_release);
    shm::wake_all(&e->changes);
    take_due(e, &due);
  }
  send(due);
  return 0;
}

void port_gone(uint64_t event) {
  if (!g) return;
  shm::Hold h(g->lock);
  Event* e = find(event);
  if (!e || !e->port) return;
  e->port = false;
  remove_if(&g->pending, [&](Pending& p) { return p.event == e; });
  unref(e);
}

}  // namespace idroid::surface_event

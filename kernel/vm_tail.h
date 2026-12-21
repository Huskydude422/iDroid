// SPDX-License-Identifier: GPL-3.0-or-later

// The zero tail of a read-only shared file mapping, filled only when it is read.
//
// XNU's pages are 16 KiB: past a file's end, the rest of its last page reads as zeros. On a host
// with 4 KiB pages Linux raises SIGBUS there instead, so do_mmap (bsd.cpp) puts zero pages on that
// tail (vm::private_file_tail). For a private mapping it does so at once. A shared one is filled
// only when read, because the file may grow into the tail: searchd appends to a Spotlight journal
// that it reads through such a mapping. Zero pages put there at once would hide what is written,
// and searchd stopped on the record it read as zeros. Until read, the tail keeps the file's pages.
#pragma once
#include <atomic>
#include <cerrno>
#include <cstdint>
#include <sys/mman.h>

namespace idroid::vm {

namespace tail_detail {
struct SharedTail {
  std::atomic<uint64_t> lo{0};  // 0: free; 1: being filled in; else published (written last)
  std::atomic<uint64_t> hi{0};
  std::atomic<int> prot{0};
};
inline SharedTail g_shared_tails[64];
}  // namespace tail_detail

// Drops the tails in [addr, addr+len): unmapped or mapped over.
inline void forget_shared_tails(uint64_t addr, uint64_t len) {
  for (auto& t : tail_detail::g_shared_tails) {
    uint64_t lo = t.lo.load(std::memory_order_acquire);
    if (lo <= 1) continue;
    if (lo < addr + len && t.hi.load(std::memory_order_relaxed) > addr)
      t.lo.compare_exchange_strong(lo, 0, std::memory_order_acq_rel);
  }
}

// Records the tail [lo, hi) of a mapping with host protection prot. False when the table is full:
// then the caller fills the tail at once.
inline bool note_shared_tail(uint64_t lo, uint64_t hi, int prot) {
  forget_shared_tails(lo, hi - lo);
  for (auto& t : tail_detail::g_shared_tails) {
    uint64_t expected = 0;
    if (!t.lo.compare_exchange_strong(expected, 1, std::memory_order_acq_rel)) continue;
    t.hi.store(hi, std::memory_order_relaxed);
    t.prot.store(prot, std::memory_order_relaxed);
    t.lo.store(lo, std::memory_order_release);
    return true;
  }
  return false;
}

// For a SIGBUS (BUS_ADRERR) at addr: puts a zero page at addr's host page when it is in a recorded
// tail (still past the file's end, or Linux would not have raised it). True if the access can go
// again. Async-signal-safe.
inline bool fill_shared_tail(uint64_t addr, uint64_t host_page) {
  for (auto& t : tail_detail::g_shared_tails) {
    uint64_t lo = t.lo.load(std::memory_order_acquire);
    if (lo <= 1 || addr < lo || addr >= t.hi.load(std::memory_order_relaxed)) continue;
    void* page = reinterpret_cast<void*>(addr & ~(host_page - 1));
    const int saved = errno;
    const bool ok = mmap(page, host_page, t.prot.load(std::memory_order_relaxed),
                         MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED, -1, 0) != MAP_FAILED;
    errno = saved;
    return ok;
  }
  return false;
}

}  // namespace idroid::vm

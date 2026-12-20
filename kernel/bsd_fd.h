// SPDX-License-Identifier: GPL-3.0-or-later

// File-descriptor BSD calls (kernel/bsd_fd.cpp), kept apart from the arm64 trap layer
// so tests/host can run them.
#pragma once
#include <cstddef>
#include <cstdint>

namespace idroid::bsd_fd {

// getdirentries64(2): reads fd's directory entries into out (cap bytes), each packed as
// Darwin's struct dirent (64-bit inode). base, when given, is set to the directory
// offset the block starts at - XNU's basep, which libc's telldir cookies are fixed up
// from. Returns the byte count, or -1 with *err a Darwin errno.
int64_t getdirentries64(int fd, uint8_t* out, size_t cap, int64_t* base, int* err);

// One entry of a block getdirentries64 returned. `name` points into the block and is
// terminated there.
struct Listed {
  uint64_t ino;
  uint16_t namlen;
  const char* name;
};

// Reads the entry at *at in a block of used bytes and moves *at past it: the calls that keep
// what a listing names (openbyid_np's object ids) read the same block this module packed, and
// so the layout is read here, once. False when the block ends (*at reaches used) or the
// record cannot be one of ours.
bool listed_at(const uint8_t* block, size_t used, size_t* at, Listed* out);

// Is this entry the folder itself or its parent? They are every folder's first two, and a
// path built from one names a folder other than the one the listing is of.
bool listed_is_dot(const Listed& e);

// fcntl F_PREALLOCATE's fstore_t (Darwin's sys/fcntl.h).
struct Store {
  uint32_t flags;
  int32_t from;  // 3: the end of the file, offset 0 (F_PEOFPOSMODE); 4: a place on the volume
  int64_t offset, length;
  int64_t allocated;  // out: the bytes set aside
};

// Sets whole blocks aside past the last one the file has, whose size stays. Returns a Darwin
// errno. The caller has checked that fd is open for writing.
int preallocate(int fd, Store* store);

// Reads size bytes of 16-bit samples from the microphone's pipe into out. A microphone always
// has sound to give, and never perfect silence: iOS takes a run of zero samples for a gap in the
// recording and leaves it out, so that Siri, which listens for the pause after a request, would
// never hear one. Where the pipe has nothing, or zeros, the sample is a hiss too faint to hear
// (about -80 dB).
void read_microphone(int fd, void* out, size_t size);

}  // namespace idroid::bsd_fd

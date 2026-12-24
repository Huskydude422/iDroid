// SPDX-License-Identifier: GPL-3.0-or-later

// Files compressed by the file system (decmpfs, "HFS+ compression", which APFS keeps too).
//
// A program that writes one leaves the file empty, puts the compressed contents in the
// com.apple.decmpfs extended attribute or, when they are longer, in the resource fork (the
// com.apple.ResourceFork attribute), and sets UF_COMPRESSED; XNU decompresses on each read.
// AppleArchive writes MobileAsset's files this way without asking the volume whether it can.
// The host has no such files and bounds a file's attributes (4 KiB on f2fs and ext4), where
// a resource fork has no such limit. So:
//
// - a resource fork the host refuses is kept in a file of its own, beside the system's root
//   (dir()); the attribute user.idroid.fork names it and the file it is of. The compressed file
//   itself is never touched for it: its writer may find that compressing does not pay, write
//   the plain contents after all and then remove the fork. Deleting the file deletes it;
// - setting UF_COMPRESSED decompresses the file in place (`fwprep decmpfs`, whose decoders
//   these are: tools/fwprep/decmpfs.go) and leaves an ordinary file, without the attribute,
//   the fork or the flag. Its size and contents are what XNU would show.
//
// The file is decompressed in a helper with descriptors of its own: closing one of the process's
// releases its POSIX record locks on the file.
#pragma once
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <spawn.h>
#include <sched.h>
#include <stdio.h>
#include <sys/mman.h>
#include <sys/random.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <sys/xattr.h>
#include <unistd.h>

#include <algorithm>
#include <cstdint>
#include <cstring>

#include "path.h"
#include "proc.h"

namespace idroid::decmpfs {

inline constexpr char kAttr[] = "user.com.apple.decmpfs";
inline constexpr char kFork[] = "user.com.apple.ResourceFork";
inline constexpr char kForkMark[] = "user.idroid.fork";
inline constexpr uint32_t kCompressed = 0x20;  // UF_COMPRESSED (Darwin <sys/stat.h>)

inline bool has(const char* file, const char* name) { return getxattr(file, name, nullptr, 0) >= 0; }

// What kForkMark holds. A copy of the file has the attribute too, and another inode: not the fork.
struct Mark {
  uint64_t id, inode;
};

// The host path of a kept fork.
struct ForkPath {
  char s[path::kMax];
};
inline void dir(char* out, size_t size) { snprintf(out, size, "%s/../.ikernel-forks", path::root()); }
inline void fork_path(ForkPath* out, uint64_t id) {
  char d[path::kMax];
  dir(d, sizeof d);
  snprintf(out->s, sizeof out->s, "%s/%016llx", d, static_cast<unsigned long long>(id));
}

// The id of the fork put_fork keeps of the file, or 0; and the fork's size.
inline uint64_t kept_fork(const char* file, uint64_t* size = nullptr, ForkPath* at = nullptr) {
  Mark mark;
  struct stat st, fork;
  if (getxattr(file, kForkMark, &mark, sizeof mark) != sizeof mark || !mark.id || stat(file, &st) != 0 ||
      !S_ISREG(st.st_mode) || static_cast<uint64_t>(st.st_ino) != mark.inode)
    return 0;
  ForkPath p;
  fork_path(&p, mark.id);
  if (stat(p.s, &fork) != 0) return 0;
  if (size) *size = static_cast<uint64_t>(fork.st_size);
  if (at) *at = p;
  return mark.id;
}

// Runs fn in a helper sharing memory and not descriptors: 0 or a host errno.
template <typename F>
int in_helper(F& fn) {
  constexpr size_t kStack = 128 << 10;
  void* stack = mmap(nullptr, kStack, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  if (stack == MAP_FAILED) return errno;
  int pid = proc::clone_helper([](void* arg) -> int { return (*static_cast<F*>(arg))(); },
                               static_cast<char*>(stack) + kStack, CLONE_VM | CLONE_VFORK, &fn);
  int error = pid < 0 ? errno : 0;
  if (!error) {
    int status = 0, r;
    do r = proc::wait_helper(pid, &status); while (r < 0 && errno == EINTR);
    error = r < 0 ? errno : WIFEXITED(status) ? WEXITSTATUS(status) : EIO;
  }
  munmap(stack, kStack);
  return error;
}

// Writes size bytes of the resource fork at `position` into the file kept for it, with what the
// attribute has of it. False, with errno as it was, for something other than a file.
inline bool put_fork(const char* file, const void* data, size_t size, uint32_t position, int* error) {
  const int was = errno;
  struct stat st;
  if (stat(file, &st) != 0 || !S_ISREG(st.st_mode)) {
    errno = was;
    return false;
  }
  ForkPath p;
  const bool kept = kept_fork(file, nullptr, &p);
  Mark mark{0, static_cast<uint64_t>(st.st_ino)};
  if (!kept) {
    char d[path::kMax];
    dir(d, sizeof d);
    if (mkdir(d, 0700) != 0 && errno != EEXIST) { *error = errno; return true; }
    while (!mark.id)
      if (getrandom(&mark.id, sizeof mark.id, 0) < 0 && errno != EINTR) { *error = errno; return true; }
    fork_path(&p, mark.id);
  }
  const int fd = open(p.s, O_WRONLY | O_CLOEXEC | (kept ? 0 : O_CREAT | O_EXCL), 0600);
  if (fd < 0) { *error = errno; return true; }
  auto write_at = [&](const char* from, size_t n, off_t to) -> int {
    while (n) {
      const ssize_t w = pwrite(fd, from, n, to);
      if (w < 0 && errno == EINTR) continue;
      if (w <= 0) return w < 0 ? errno : EIO;
      from += w, to += w, n -= static_cast<size_t>(w);
    }
    return 0;
  };
  int e = 0;
  if (!kept) {
    char first[4096];
    const ssize_t n = getxattr(file, kFork, first, sizeof first);
    if (n > 0) e = write_at(first, static_cast<size_t>(n), 0);
    if (!e && n >= 0 && removexattr(file, kFork) != 0) e = errno;
  }
  if (!e) e = write_at(static_cast<const char*>(data), size, position);
  if (!e && !kept && setxattr(file, kForkMark, &mark, sizeof mark, 0) != 0) e = errno;
  close(fd);
  if (e && !kept) unlink(p.s);
  *error = e;
  return true;
}

// Reads a fork put_fork kept, as getxattr does: its size for no buffer, or the bytes from
// `position` on. -1 with errno ENODATA when none is kept.
inline ssize_t get_fork(const char* file, void* data, size_t size, uint32_t position) {
  uint64_t length;
  ForkPath p;
  if (!kept_fork(file, &length, &p)) {
    errno = ENODATA;
    return -1;
  }
  const uint64_t left = length > position ? length - position : 0;
  if (!data) return static_cast<ssize_t>(left);
  const int fd = open(p.s, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return -1;
  const size_t want = std::min<uint64_t>(size, left);
  size_t done = 0;
  int e = 0;
  while (done < want) {
    const ssize_t n = pread(fd, static_cast<char*>(data) + done, want - done,
                            static_cast<off_t>(position) + static_cast<off_t>(done));
    if (n < 0 && errno == EINTR) continue;
    if (n < 0) e = errno;
    if (n <= 0) break;
    done += static_cast<size_t>(n);
  }
  close(fd);
  if (e) {
    errno = e;
    return -1;
  }
  return static_cast<ssize_t>(done);
}

// Removes a fork put_fork kept: false when there is none.
inline bool remove_fork(const char* file) {
  ForkPath p;
  return kept_fork(file, nullptr, &p) && unlink(p.s) == 0 && removexattr(file, kForkMark) == 0;
}

// unlink(2) by way of `fn`, and the fork kept of the file with its last name.
template <typename F>
int unlink_with_fork(const char* file, F fn) {
  Mark mark;
  struct stat st;
  const bool marked = lgetxattr(file, kForkMark, &mark, sizeof mark) == sizeof mark && lstat(file, &st) == 0 &&
                      st.st_nlink == 1 && static_cast<uint64_t>(st.st_ino) == mark.inode;
  const int r = fn(file);
  if (marked && r == 0) {
    ForkPath p;
    fork_path(&p, mark.id);
    unlink(p.s);
  }
  return r;
}

// Whether setting the attribute `name` (the host's) fails with ENOTSUP, as on a file system without
// decmpfs. On macOS decmpfs's own does: AppleFSCompression writes it first, before it truncates the
// file and sets UF_COMPRESSED, so the refusal leaves the file whole (pkgbuild's BOM). iOS's
// AppleArchive goes on without it, and every file of a MobileAsset it unpacks is left empty (Siri's
// speech model, 408 MB), so there it is kept for expand().
inline bool refuses(const char* name, bool macos) { return macos && !strcmp(name, kAttr); }

// Before UF_COMPRESSED is set: decompresses a file that has the attribute and takes the flag
// out of `flags`. Any other file keeps the flag, as before. 0 or a host errno (the caller is
// told the file was not compressed, and not left with one that reads as empty).
inline int expand(const char* file, uint32_t* flags) {
  struct stat st;
  if (!(*flags & kCompressed) || stat(file, &st) != 0 || !S_ISREG(st.st_mode) || !has(file, kAttr)) return 0;
  char prog[path::kMax];
  if (!path::find_fwprep(prog, sizeof prog)) return ENOTSUP;
  ForkPath fork;
  const bool kept = kept_fork(file, nullptr, &fork);
  auto run = [&]() -> int {
    int fd = open(file, O_RDWR | O_CLOEXEC);
    if (fd < 0) return errno;
    posix_spawn_file_actions_t fa;
    posix_spawn_file_actions_init(&fa);
    posix_spawn_file_actions_adddup2(&fa, fd, 0);
    if (kept) posix_spawn_file_actions_addopen(&fa, 3, fork.s, O_RDONLY, 0);
    posix_spawn_file_actions_addopen(&fa, 1, "/dev/null", O_WRONLY, 0);
    posix_spawn_file_actions_addopen(&fa, 2, "/dev/null", O_WRONLY, 0);
    posix_spawnattr_t at;
    posix_spawnattr_init(&at);
    sigset_t none, all;
    sigemptyset(&none);
    sigfillset(&all);
    sigdelset(&all, SIGKILL);
    sigdelset(&all, SIGSTOP);
    posix_spawnattr_setsigmask(&at, &none);  // not the trap handler's blocked signals
    posix_spawnattr_setsigdefault(&at, &all);
    posix_spawnattr_setflags(&at, POSIX_SPAWN_SETSIGMASK | POSIX_SPAWN_SETSIGDEF);
    char* argv[] = {const_cast<char*>("fwprep"), const_cast<char*>("decmpfs"),
                    kept ? const_cast<char*>("-fork") : nullptr, nullptr};
    char* envp[] = {const_cast<char*>("PATH=/system/bin"), nullptr};
    pid_t pid;
    int r = posix_spawn(&pid, prog, &fa, &at, argv, envp);
    posix_spawn_file_actions_destroy(&fa);
    posix_spawnattr_destroy(&at);
    if (r != 0) return r;
    while (waitpid(pid, nullptr, 0) < 0 && errno == EINTR) {}
    return 0;
  };
  if (int e = in_helper(run)) return e;
  if (has(file, kAttr)) return EIO;  // it goes last, when the contents are there
  remove_fork(file);
  *flags &= ~kCompressed;
  return 0;
}

}  // namespace idroid::decmpfs
// SPDX-License-Identifier: GPL-3.0-or-later

// Host test of the files a guest compresses (kernel/decmpfs.h): a resource fork longer than
// the host keeps in an attribute is held in a file of its own, read and removed as the attribute
// would be, and leaves what is written to the file meanwhile; setting UF_COMPRESSED has fwprep (this program, run as it) decompress the file and
// takes the flag away; a file with no compressed contents keeps the flag, one fwprep cannot
// decompress is an error, and the process's record locks on the file stay.
//   scripts/test-host.sh
#include <dirent.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cerrno>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

#include "../../kernel/decmpfs.h"

namespace idroid {
uint32_t g_log_mask = 0;
char g_exe_path[1024];
void logf(const char* fmt, ...) {
  va_list ap;
  va_start(ap, fmt);
  vfprintf(stderr, fmt, ap);
  va_end(ap);
  fputc('\n', stderr);
}
[[noreturn]] void fatal(const char* fmt, ...) {
  va_list ap;
  va_start(ap, fmt);
  vfprintf(stderr, fmt, ap);
  va_end(ap);
  fputc('\n', stderr);
  abort();
}
}  // namespace idroid

using namespace idroid;
using decmpfs::Mark;

static int failures;

static void check(bool ok, const char* what) {
  if (!ok) {
    fprintf(stderr, "FAIL %s (errno %d)\n", what, errno);
    ++failures;
  } else {
    printf("ok %s\n", what);
  }
}

// As fwprep: the file on descriptor 0 becomes "plain", unless its attribute says "bad".
static int fake_fwprep() {
  char attr[16] = {};
  if (fgetxattr(0, decmpfs::kAttr, attr, sizeof attr) < 0 || !strncmp(attr, "bad", 3)) return 1;
  if (ftruncate(0, 0) || pwrite(0, "plain", 5, 0) != 5) return 1;
  return fremovexattr(0, decmpfs::kAttr) ? 1 : 0;
}

static std::string contents(const char* file) {
  std::string s(1 << 16, 0);
  int fd = open(file, O_RDONLY);
  ssize_t n = read(fd, s.data(), s.size());
  close(fd);
  s.resize(n > 0 ? static_cast<size_t>(n) : 0);
  return s;
}

int main(int argc, char** argv) {
  if (argc >= 2 && !strcmp(argv[1], "decmpfs")) return fake_fwprep();
  static char exe[1024];
  if (readlink("/proc/self/exe", exe, sizeof exe - 1) <= 0) return 1;
  path::g_fwprep = exe;

  const char* base = getenv("TMPDIR");
  char dir[1024];
  snprintf(dir, sizeof dir, "%s/decmpfstest-XXXXXX", base ? base : "/data/local/tmp");
  if (!mkdtemp(dir)) return 1;
  const std::string path = std::string(dir) + "/file", other = std::string(dir) + "/other";
  const char* file = path.c_str();
  const std::string root = std::string(dir) + "/root", kept = std::string(dir) + "/.ikernel-forks";
  mkdir(root.c_str(), 0700);
  path::set_root(root.c_str());
  auto forks = [&] {  // how many are kept
    int n = 0;
    if (DIR* d = opendir(kept.c_str())) {
      while (dirent* e = readdir(d)) n += e->d_name[0] != '.';
      closedir(d);
    }
    return n;
  };
  auto fresh = [&] {
    unlink(file);
    close(open(file, O_CREAT | O_RDWR, 0600));
  };

  std::string fork_data(20000, 0);
  for (size_t i = 0; i < fork_data.size(); ++i) fork_data[i] = static_cast<char>(i * 7);
  fresh();
  int e = -1;
  check(decmpfs::put_fork(file, fork_data.data(), 12000, 0, &e) && e == 0 &&
            decmpfs::put_fork(file, fork_data.data() + 12000, 8000, 12000, &e) && e == 0,
        "a long fork is kept, in two parts");
  std::string back(30000, 0);
  check(decmpfs::get_fork(file, nullptr, 0, 0) == 20000 &&
            decmpfs::get_fork(file, back.data(), back.size(), 0) == 20000 &&
            !memcmp(back.data(), fork_data.data(), 20000) &&
            decmpfs::get_fork(file, back.data(), 100, 19950) == 50 &&
            !memcmp(back.data(), fork_data.data() + 19950, 50),
        "and read back, whole and from a position");
  check(decmpfs::remove_fork(file) && contents(file).empty() && decmpfs::get_fork(file, nullptr, 0, 0) < 0 &&
            errno == ENODATA && !decmpfs::remove_fork(file),
        "and removed, leaving an empty file");
  check(forks() == 0, "and nothing else");
  check(setxattr(file, decmpfs::kFork, "start", 5, 0) == 0 && decmpfs::put_fork(file, "more", 4, 5, &e) &&
            e == 0 && contents(file).empty() && !decmpfs::has(file, decmpfs::kFork) &&
            decmpfs::get_fork(file, back.data(), back.size(), 0) == 9 && !memcmp(back.data(), "startmore", 9),
        "a fork begun in the attribute goes on in its file");

  // A writer that finds compressing does not pay (AppleArchive): the plain contents, then the
  // fork removed.
  int rewritten = open(file, O_WRONLY | O_TRUNC);
  check(write(rewritten, "new", 3) == 3 && decmpfs::kept_fork(file) && decmpfs::remove_fork(file) &&
            contents(file) == "new" && forks() == 0,
        "what is written to the file meanwhile stays");
  close(rewritten);

  check(decmpfs::put_fork(file, "fork", 4, 0, &e) && e == 0 && forks() == 1, "a file with contents has one too");
  link(file, other.c_str());
  Mark mark{};
  getxattr(file, decmpfs::kForkMark, &mark, sizeof mark);
  if (access(other.c_str(), F_OK) == 0) {
    check(decmpfs::unlink_with_fork(other.c_str(), unlink) == 0 && forks() == 1, "it stays while the file has a name");
  }
  close(open(other.c_str(), O_CREAT | O_RDWR, 0600));
  check(setxattr(other.c_str(), decmpfs::kForkMark, &mark, sizeof mark, 0) == 0 &&
            !decmpfs::kept_fork(other.c_str()) && decmpfs::unlink_with_fork(other.c_str(), unlink) == 0 && forks() == 1,
        "a copy of the file does not have it");
  check(decmpfs::unlink_with_fork(file, unlink) == 0 && forks() == 0, "and it goes with the file");
  fresh();
  FILE* f = fopen(other.c_str(), "w");
  fputs("text", f);
  fclose(f);

  uint32_t flags = 0x8020;
  setxattr(file, decmpfs::kAttr, "cmpf", 4, 0);
  decmpfs::put_fork(file, "fork", 4, 0, &e);
  struct flock lock = {};
  lock.l_type = F_WRLCK;
  int held = open(file, O_RDWR);
  fcntl(held, F_SETLK, &lock);
  check(decmpfs::expand(file, &flags) == 0 && flags == 0x8000 && !decmpfs::has(file, decmpfs::kAttr),
        "UF_COMPRESSED is taken away");
  // Before anything here opens the file again.
  pid_t child = ::fork();
  if (child == 0) {
    struct flock want = {};
    want.l_type = F_WRLCK;
    fcntl(open(file, O_RDWR), F_GETLK, &want);
    _exit(want.l_type == F_UNLCK ? 1 : 0);
  }
  int status = -1;
  waitpid(child, &status, 0);
  check(WIFEXITED(status) && WEXITSTATUS(status) == 0, "the process's record lock on the file stays");
  check(contents(file) == "plain" && forks() == 0, "and the file is decompressed, its fork gone");
  close(held);

  flags = 0x20;
  check(decmpfs::expand(other.c_str(), &flags) == 0 && flags == 0x20, "a file not compressed keeps the flag");
  fresh();
  setxattr(file, decmpfs::kAttr, "bad", 3, 0);
  check(decmpfs::expand(file, &flags) == EIO && flags == 0x20, "a file that cannot be decompressed is an error");

  check(decmpfs::refuses(decmpfs::kAttr, true) && !decmpfs::refuses(decmpfs::kAttr, false) &&
            !decmpfs::refuses(decmpfs::kFork, true),
        "only macOS is refused the compression's attribute");
  path::g_fwprep = "/nonexistent";
  check(decmpfs::expand(file, &flags) == ENOTSUP, "and so is having no fwprep");

  unlink(file);
  unlink(other.c_str());
  rmdir(kept.c_str());
  rmdir(root.c_str());
  rmdir(dir);
  if (failures) {
    fprintf(stderr, "decmpfstest: %d failed\n", failures);
    return 1;
  }
  printf("decmpfstest: all passed\n");
  return 0;
}

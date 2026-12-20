// SPDX-License-Identifier: GPL-3.0-or-later

#import "link.h"
#include <errno.h>
#include <pthread.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>

enum { kMaxLine = 1 << 20, kChunk = 65536 };

NSString* textOf(NSDictionary* message, NSString* key) {
  id value = message[key];
  return [value isKindOfClass:[NSString class]] ? value : @"";
}

BOOL truthOf(NSDictionary* message, NSString* key) {
  id value = message[key];
  return [value isKindOfClass:[NSNumber class]] && [value boolValue];
}

@implementation Link {
  pthread_mutex_t _lock;  // for _app, which tell: writes to from other threads
  int _app, _listener;
  void (^_joined)(void);
  void (^_taken)(NSDictionary*);
  void (^_ended)(void);
}

static void* acceptApps(void* link) {
  [(__bridge_transfer Link*)link run];
  return NULL;
}

- (BOOL)listenOn:(const char*)path
          joined:(void (^)(void))joined
           taken:(void (^)(NSDictionary*))taken
           ended:(void (^)(void))ended {
  pthread_mutex_init(&_lock, NULL);
  _app = -1;
  _joined = [joined copy];
  _taken = [taken copy];
  _ended = [ended copy];
  struct sockaddr_un address;
  memset(&address, 0, sizeof address);
  address.sun_family = AF_UNIX;
  strlcpy(address.sun_path, path, sizeof address.sun_path);
  unlink(path);
  _listener = socket(AF_UNIX, SOCK_STREAM, 0);
  if (_listener < 0 || bind(_listener, (struct sockaddr*)&address, sizeof address) != 0 ||
      chmod(path, 0600) != 0 || listen(_listener, 2) != 0) {
    NSLog(@"idroid-notify: no socket: %s", strerror(errno));
    return NO;
  }
  pthread_t thread;
  return pthread_create(&thread, NULL, acceptApps, (__bridge_retained void*)self) == 0;
}

- (void)setApp:(int)fd {
  pthread_mutex_lock(&_lock);
  _app = fd;
  pthread_mutex_unlock(&_lock);
}

- (void)run {
  for (;;) {
    int fd = accept(_listener, NULL, NULL);
    if (fd < 0) {
      if (errno == EINTR || errno == ECONNABORTED) continue;
      _exit(1);  // launchd starts it again
    }
    [self setApp:fd];
    @autoreleasepool {
      if (_joined) _joined();
      [self serve:fd];
    }
    [self setApp:-1];
    close(fd);
    @autoreleasepool {
      if (_ended) _ended();
    }
  }
}

- (void)serve:(int)fd {
  NSMutableData* pending = [NSMutableData data];
  char chunk[kChunk];
  for (;;) {
    ssize_t n = read(fd, chunk, sizeof chunk);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) return;
    @autoreleasepool {
      [pending appendBytes:chunk length:(NSUInteger)n];
      const char* bytes = pending.bytes;
      size_t start = 0, length = pending.length;
      for (const char* end; (end = memchr(bytes + start, '\n', length - start));) {
        size_t size = (size_t)(end - (bytes + start));
        id message = size ? [NSJSONSerialization JSONObjectWithData:[NSData dataWithBytes:bytes + start length:size]
                                                            options:0 error:NULL] : nil;
        if ([message isKindOfClass:[NSDictionary class]]) _taken(message);
        start += size + 1;
      }
      if (start) [pending replaceBytesInRange:NSMakeRange(0, start) withBytes:NULL length:0];
      if (pending.length > kMaxLine) return;  // not the app's: it ends the connection
    }
  }
}

- (BOOL)tell:(NSDictionary*)message {
  NSMutableData* line = [[NSJSONSerialization dataWithJSONObject:message options:0 error:NULL] mutableCopy];
  if (!line) return NO;
  [line appendBytes:"\n" length:1];
  const char* bytes = line.bytes;
  size_t left = line.length;
  pthread_mutex_lock(&_lock);
  while (_app >= 0 && left) {
    ssize_t n = write(_app, bytes, left);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) break;
    bytes += n;
    left -= (size_t)n;
  }
  pthread_mutex_unlock(&_lock);
  return left == 0;
}
@end

// SPDX-License-Identifier: GPL-3.0-or-later

// A Unix socket of idroid-notify's that the Android app connects to, one connection at a time:
// one JSON object a line, both ways.
#pragma once
#import <Foundation/Foundation.h>

@interface Link : NSObject
// Listens on path, which is the host's path in the root too: short enough for sun_path there.
// taken gets each object the app sends and ended runs after each connection, both on this
// link's own thread; joined runs there before a connection's first object. No if it cannot.
- (BOOL)listenOn:(const char*)path
          joined:(void (^)(void))joined
           taken:(void (^)(NSDictionary* message))taken
           ended:(void (^)(void))ended;
// Says it to the app that is connected, from any thread. No if there is none.
- (BOOL)tell:(NSDictionary*)message;
@end

// A message's text or truth under a key, whatever is there.
NSString* textOf(NSDictionary* message, NSString* key);
BOOL truthOf(NSDictionary* message, NSString* key);

// iOS's own notifications, shown by Android (mirror.m).
void startMirror(void);

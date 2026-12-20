// SPDX-License-Identifier: GPL-3.0-or-later

// iOS's notifications, shown by Android: the other way round from idroid-notify.m. The Android
// app (app/src/dev/idroid/panel/NotificationMirror.java) connects to kSocket while its switch is
// on, and only then does this observe SpringBoard's BulletinBoard, as the lock screen does
// (com.apple.bulletinboard.observer). It tells the app:
//
//   {"op":"icon","pkg":B,"png":BASE64}          before B's first notification, where it has one
//   {"op":"post","key":K,"pkg":B,"name":N,"title":T,"subtitle":S,"text":M,"when":MS,"quiet":BOOL,
//    "actions":[{"id":I,"title":T,"input":BOOL,"hint":T,"front":BOOL},...]}
//   {"op":"remove","key":K}
//
// and is told of a button pressed in Android, with what was typed, or of a tap:
//
//   {"op":"action","key":K,"id":I,"text":T}
//   {"op":"open","key":K}
//
// Those that came from Android (com.apple.idroid.*) are left out: they would go in circles.
// What notifications say goes to no log.
#import "link.h"
#include <dispatch/dispatch.h>
#include <dlfcn.h>

// Private interfaces, by the names in iOS 18.7's Objective-C runtime.
@interface BBAppearance : NSObject
- (NSString*)title;
@end

@interface BBAction : NSObject
- (NSString*)identifier;
- (BBAppearance*)appearance;
- (NSInteger)behavior;
- (NSDictionary*)behaviorParameters;
- (NSUInteger)activationMode;
- (BOOL)shouldDismissBulletin;
@end

@interface BBResponse : NSObject
- (void)setReplyText:(NSString*)text;
- (NSDictionary*)context;
- (void)setContext:(NSDictionary*)context;
@end

@interface BBBulletin : NSObject
- (NSString*)bulletinID;
- (NSString*)sectionID;
- (NSString*)sectionDisplayName;
- (NSString*)sectionBundlePath;
- (NSString*)title;
- (NSString*)subtitle;
- (NSString*)message;
- (NSDate*)date;
- (NSDate*)publicationDate;
- (NSUInteger)interruptionLevel;
- (NSArray*)supplementaryActions;
- (BBResponse*)responseForAction:(BBAction*)action;
@end

@interface BBObserver : NSObject
- (instancetype)initWithQueue:(dispatch_queue_t)queue;
- (void)setDelegate:(id)delegate;
- (void)setObserverFeed:(NSUInteger)feed;
- (void)requestNoticesBulletinsForAllSections;
- (void)sendResponse:(BBResponse*)response;
- (void)clearBulletins:(NSSet*)bulletins inSection:(NSString*)section;
- (void)invalidate;
@end

@interface LSApplicationWorkspace : NSObject
+ (instancetype)defaultWorkspace;
- (BOOL)openApplicationWithBundleID:(NSString*)identifier;
@end

@interface LSApplicationProxy : NSObject
+ (instancetype)applicationProxyForIdentifier:(NSString*)identifier;
- (NSString*)localizedName;
@end

@interface UIImage : NSObject
+ (UIImage*)_applicationIconImageForBundleIdentifier:(NSString*)identifier format:(int)format scale:(double)scale;
@end

static const char kSocket[] = "/private/var/mobile/Library/idroid-mirror.sock";
static NSString* const kFromAndroid = @"com.apple.idroid.";
enum {
  kFeeds = 0xFFFF,  // every feed: Notification Center's does not have Clock's timers and alarms
  kTextInput = 1,   // BBAction's behavior (UIUserNotificationActionBehaviorTextInput)
  kForeground = 0,  // its activation mode (UIUserNotificationActivationModeForeground)
  kPassive = 0,     // a bulletin's interruption level
  kHomeScreen = 2,  // the icon's format
};

@interface Mirror : NSObject
@end

@implementation Mirror {
  Link* _link;
  dispatch_queue_t _queue;  // everything below is used on it
  BBObserver* _observer;
  NSMutableDictionary* _shown;  // the bulletins Android has, by key
  NSMutableDictionary* _feeds;  // the feeds each is in, by key
  NSMutableSet* _icons;         // the apps whose icon was told
  NSDate* _since;
}

- (BOOL)start {
  _queue = dispatch_queue_create("dev.idroid.notify.mirror", NULL);
  _link = [[Link alloc] init];
  return [_link listenOn:kSocket
                  joined:^{ dispatch_async(self->_queue, ^{ [self observe]; }); }
                   taken:^(NSDictionary* message) { dispatch_async(self->_queue, ^{ [self answer:message]; }); }
                   ended:^{ dispatch_async(self->_queue, ^{ [self leave]; }); }];
}

- (void)observe {
  [self leave];
  dlopen("/System/Library/PrivateFrameworks/BulletinBoard.framework/BulletinBoard", RTLD_LAZY);
  Class observer = NSClassFromString(@"BBObserver");
  if (!observer) {
    NSLog(@"idroid-notify: this iOS has no BBObserver");
    return;
  }
  _shown = [NSMutableDictionary dictionary];
  _feeds = [NSMutableDictionary dictionary];
  _icons = [NSMutableSet set];
  _since = [NSDate date];
  _observer = [[observer alloc] initWithQueue:_queue];
  [_observer setDelegate:self];
  [_observer setObserverFeed:kFeeds];
  [_observer requestNoticesBulletinsForAllSections];
}

- (void)leave {
  [_observer setDelegate:nil];
  [_observer invalidate];
  _observer = nil;
  _shown = nil;
  _feeds = nil;
}

// What iOS calls the one that sent it: an app by its name, a part of iOS by its bundle's.
static NSString* nameOf(BBBulletin* bulletin) {
  NSString *app = [bulletin sectionID], *name = [bulletin sectionDisplayName];
  if (!name.length || [name isEqualToString:app]) {
    dlopen("/System/Library/Frameworks/CoreServices.framework/CoreServices", RTLD_LAZY);
    name = [[NSClassFromString(@"LSApplicationProxy") applicationProxyForIdentifier:app] localizedName];
  }
  if (!name.length || [name isEqualToString:app]) {
    NSString* path = [bulletin sectionBundlePath];
    NSBundle* bundle = path.length ? [NSBundle bundleWithPath:path] : nil;
    name = [bundle objectForInfoDictionaryKey:@"CFBundleDisplayName"] ?: [bundle objectForInfoDictionaryKey:@"CFBundleName"];
  }
  return name.length ? name : app;
}

// ---- from iOS -------------------------------------------------------------------------------------

// A bulletin comes once for each feed it is in, and leaves them one by one.
- (void)observer:(BBObserver*)observer addBulletin:(BBBulletin*)bulletin forFeed:(NSUInteger)feed {
  NSString* key = [bulletin bulletinID];
  if (!key || !_observer) return;
  NSUInteger had = [_feeds[key] unsignedIntegerValue];
  _feeds[key] = @(had | feed);
  if (!had) [self show:bulletin];
}

- (void)observer:(BBObserver*)observer modifyBulletin:(BBBulletin*)bulletin forFeed:(NSUInteger)feed {
  NSString* key = [bulletin bulletinID];
  if (!key || !_observer) return;
  _feeds[key] = @([_feeds[key] unsignedIntegerValue] | feed);
  if (_shown[key] != bulletin) [self show:bulletin];
}

- (void)observer:(BBObserver*)observer removeBulletin:(BBBulletin*)bulletin forFeed:(NSUInteger)feed {
  NSString* key = [bulletin bulletinID];
  if (!key) return;
  NSUInteger left = [_feeds[key] unsignedIntegerValue] & ~feed;
  if (left) {
    _feeds[key] = @(left);
    return;
  }
  [_feeds removeObjectForKey:key];
  if (!_shown[key]) return;
  [_shown removeObjectForKey:key];
  [_link tell:@{@"op" : @"remove", @"key" : key}];
}

- (void)show:(BBBulletin*)bulletin {
  NSString *key = [bulletin bulletinID], *app = [bulletin sectionID];
  if (!_observer || !key.length || !app.length || [app hasPrefix:kFromAndroid]) return;
  NSMutableArray* actions = [NSMutableArray array];
  for (BBAction* action in [bulletin supplementaryActions]) {
    NSString *name = [action identifier], *title = [[action appearance] title];
    if (!name.length || !title.length) continue;
    BOOL input = [action behavior] == kTextInput, front = [action activationMode] == kForeground;
    [actions addObject:@{@"id" : name, @"title" : title, @"input" : @(input),
                         @"hint" : input ? textOf([action behaviorParameters], @"UNActionTextInputPlaceholder") : @"",
                         @"front" : @(front)}];
  }
  NSDate* when = [bulletin date] ?: [bulletin publicationDate] ?: [NSDate date];
  NSDate* published = [bulletin publicationDate] ?: when;
  // What was there before the app joined is no news.
  BOOL quiet = [bulletin interruptionLevel] == kPassive || [published timeIntervalSinceDate:_since] < -1;
  _shown[key] = bulletin;
  [self tellIconOf:app];
  [_link tell:@{@"op" : @"post", @"key" : key, @"pkg" : app, @"name" : nameOf(bulletin),
                @"title" : [bulletin title] ?: @"", @"subtitle" : [bulletin subtitle] ?: @"",
                @"text" : [bulletin message] ?: @"", @"when" : @((long long)([when timeIntervalSince1970] * 1000)),
                @"quiet" : @(quiet), @"actions" : actions}];
}

- (void)tellIconOf:(NSString*)app {
  if ([_icons containsObject:app]) return;
  [_icons addObject:app];
  static NSData* (*png)(UIImage*);
  static dispatch_once_t once;
  dispatch_once(&once, ^{
    void* kit = dlopen("/System/Library/Frameworks/UIKit.framework/UIKit", RTLD_LAZY);
    if (kit) png = (NSData * (*)(UIImage*)) dlsym(kit, "UIImagePNGRepresentation");
  });
  Class image = NSClassFromString(@"UIImage");
  if (!png || ![image respondsToSelector:@selector(_applicationIconImageForBundleIdentifier:format:scale:)]) return;
  UIImage* icon = [image _applicationIconImageForBundleIdentifier:app format:kHomeScreen scale:3];
  NSData* data = icon ? png(icon) : nil;
  if (data.length) [_link tell:@{@"op" : @"icon", @"pkg" : app, @"png" : [data base64EncodedStringWithOptions:0]}];
}

// ---- from Android ---------------------------------------------------------------------------------

- (void)answer:(NSDictionary*)message {
  NSString *op = textOf(message, @"op"), *name = textOf(message, @"id");
  BBBulletin* bulletin = _shown[textOf(message, @"key")];
  if (!bulletin) return;
  if ([op isEqualToString:@"open"]) {
    dlopen("/System/Library/Frameworks/CoreServices.framework/CoreServices", RTLD_LAZY);
    if (![[NSClassFromString(@"LSApplicationWorkspace") defaultWorkspace] openApplicationWithBundleID:[bulletin sectionID]])
      NSLog(@"idroid-notify: %@ did not open", [bulletin sectionID]);
    [self clear:bulletin];
    return;
  }
  if (![op isEqualToString:@"action"]) return;
  for (BBAction* action in [bulletin supplementaryActions]) {
    if (![[action identifier] isEqualToString:name]) continue;
    BBResponse* response = [bulletin responseForAction:action];
    if ([action behavior] == kTextInput) {
      [response setReplyText:textOf(message, @"text")];
      // Where the UserNotifications side of SpringBoard looks for it.
      NSMutableDictionary* context = [[response context] mutableCopy] ?: [NSMutableDictionary dictionary];
      context[@"userResponseInfo"] = @{@"UIUserNotificationActionResponseTypedTextKey" : textOf(message, @"text")};
      [response setContext:context];
    }
    [_observer sendResponse:response];
    if ([action shouldDismissBulletin]) [self clear:bulletin];
    return;
  }
}

- (void)clear:(BBBulletin*)bulletin {
  [_observer clearBulletins:[NSSet setWithObject:bulletin] inSection:[bulletin sectionID]];
}
@end

void startMirror(void) {
  static Mirror* mirror;
  mirror = [[Mirror alloc] init];
  if (![mirror start]) NSLog(@"idroid-notify: no mirror of iOS's notifications");
}

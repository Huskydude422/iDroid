// SPDX-License-Identifier: GPL-3.0-or-later

// Android's notifications, shown by iOS. The Android app reads them
// (app/src/dev/idroid/panel/NotificationRelay.java) and writes one JSON object a line to
// kSocket. Each Android app is a notification source of its own: the Android app puts a bundle
// with its package name in its identifier, its name and its icon beside the firmware's own in
// /System/Library/UserNotifications/Bundles, where usernotificationsd looks a source up when
// it is first asked for (one whose identifier starts with com.apple., so they all do), and
// this daemon posts as that identifier.
//
//   {"op":"post","key":K,"pkg":P,"title":T,"subtitle":S,"text":B,"when":MS,"quiet":BOOL,
//    "actions":[{"id":I,"title":T,"auth":BOOL,"input":BOOL,"hint":T},...]}
//   {"op":"remove","key":K,"pkg":P}
//   {"op":"clear","pkg":P}
//
// and is told which of a notification's buttons was pressed in iOS, with what was typed for one
// that takes input:
//
//   {"op":"action","key":K,"pkg":P,"id":I,"text":T}
//
// iOS gives a press to the source's own service, com.apple.usernotifications.delegate.<P>
// (the bundle's UNDaemonShouldReceiveBackgroundResponses). A center's own delegate would listen
// there only with the name among the launchd job's MachServices, which cannot list the Android
// apps: this daemon registers one listener under each name itself.
//
// What notifications say goes to no log.
#import <Foundation/Foundation.h>
#import <UserNotifications/UserNotifications.h>
#import "link.h"
#include <dispatch/dispatch.h>
#include <mach/mach.h>
#include <pthread.h>
#include <signal.h>

// Private interfaces, by the names in iOS 18.7's Objective-C runtime.
@interface UNUserNotificationCenter (iDroid)
- (instancetype)initWithBundleIdentifier:(NSString*)identifier;
@end

@interface UNMutableNotificationContent (iDroid)
- (void)setDate:(NSDate*)date;
@end

@interface UNUserNotificationCenterDelegateService : NSObject
+ (NSString*)serviceNameForBundleIdentifier:(NSString*)identifier;
+ (NSXPCInterface*)serverInterface;
@end

@interface NSXPCListenerEndpoint (iDroid)
- (id)_endpoint;  // the xpc_endpoint_t
@end

// Exported by libxpc and libsystem, in no iOS header.
extern mach_port_t xpc_endpoint_copy_listener_port_4sim(id endpoint);
extern kern_return_t bootstrap_register(mach_port_t bootstrap, const char* name, mach_port_t service);
extern mach_port_t bootstrap_port;

static const char kSocket[] = "/private/var/mobile/Library/idroid-notify.sock";
static const int64_t kMenuCloses = 700 * NSEC_PER_MSEC;

static Link* gLink;

// How often a button was pressed on each notification that is still Android's. iOS takes a
// notification away once its press is answered, with whatever its app has posted in its place by
// then: so what comes after a press goes by another identifier.
static pthread_mutex_t gPressedLock = PTHREAD_MUTEX_INITIALIZER;
static NSCountedSet* gPressed;

static NSString* identifierOf(NSString* key) {
  pthread_mutex_lock(&gPressedLock);
  NSUInteger times = [gPressed countForObject:key];
  pthread_mutex_unlock(&gPressedLock);
  return times ? [NSString stringWithFormat:@"%@#%lu", key, (unsigned long)times] : key;
}

static void pressed(NSString* key) {
  pthread_mutex_lock(&gPressedLock);
  if (!gPressed) gPressed = [NSCountedSet set];
  [gPressed addObject:key];
  pthread_mutex_unlock(&gPressedLock);
}

// What usernotificationsd calls for every source (its UNUserNotificationCenterDelegateServiceProtocol).
@interface Presses : NSObject <NSXPCListenerDelegate>
@end

@implementation Presses
- (BOOL)listener:(NSXPCListener*)listener shouldAcceptNewConnection:(NSXPCConnection*)connection {
  connection.exportedInterface = [NSClassFromString(@"UNUserNotificationCenterDelegateService") serverInterface];
  connection.exportedObject = self;
  [connection resume];
  return YES;
}

- (void)didReceiveNotificationResponse:(UNNotificationResponse*)response
                   forBundleIdentifier:(NSString*)package
                 withCompletionHandler:(void (^)(void))done {
  NSString* action = response.actionIdentifier;
  id key = response.notification.request.content.userInfo[@"key"];
  // A tap on the notification itself and its dismissal are no buttons of Android's.
  if ([key isKindOfClass:[NSString class]] && ![action isEqualToString:UNNotificationDefaultActionIdentifier] &&
      ![action isEqualToString:UNNotificationDismissActionIdentifier]) {
    NSString* text = [response isKindOfClass:[UNTextInputNotificationResponse class]]
                         ? ((UNTextInputNotificationResponse*)response).userText : nil;
    NSString* identifier = response.notification.request.identifier;
    pressed(key);
    // iOS closes the notification's menu once this is answered, but leaves it open when the
    // list changes under it meanwhile, as what the Android app posts next does.
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, kMenuCloses), dispatch_get_main_queue(), ^{
      BOOL told = [gLink tell:@{@"op" : @"action", @"pkg" : package, @"key" : key, @"id" : action, @"text" : text ?: @""}];
      if (!told) NSLog(@"idroid-notify: a press did not reach the app");
      // One answered with text stays in the list otherwise.
      if (text)
        [[[UNUserNotificationCenter alloc] initWithBundleIdentifier:package]
            removeDeliveredNotificationsWithIdentifiers:@[identifier]];
    });
  }
  if (done) done();
}

- (void)didOpenApplicationForResponse:(UNNotificationResponse*)response forBundleIdentifier:(NSString*)package {
}

- (void)didChangeSettings:(id)settings forBundleIdentifier:(NSString*)package {
}
@end

// Has the presses of a source's buttons come here.
static void listenFor(NSString* package) {
  static Presses* presses;
  static NSXPCListener* listener;
  static mach_port_t port;
  Class service = NSClassFromString(@"UNUserNotificationCenterDelegateService");
  if (!listener) {
    presses = [[Presses alloc] init];
    listener = [NSXPCListener anonymousListener];
    listener.delegate = presses;
    [listener resume];
    if ([listener.endpoint respondsToSelector:@selector(_endpoint)])
      port = xpc_endpoint_copy_listener_port_4sim([listener.endpoint _endpoint]);
  }
  kern_return_t failed = !port || !service ? -1
      : bootstrap_register(bootstrap_port, [service serviceNameForBundleIdentifier:package].UTF8String, port);
  if (failed) NSLog(@"idroid-notify: %@: its buttons do nothing (%d)", package, failed);
}

// The center that posts as a package, made and allowed at its first notification.
static UNUserNotificationCenter* centerOf(NSString* package) {
  static NSMutableDictionary* centers;
  if (!centers) centers = [NSMutableDictionary dictionary];
  UNUserNotificationCenter* center = centers[package];
  if (center) return center;
  center = [[UNUserNotificationCenter alloc] initWithBundleIdentifier:package];
  if (!center) return nil;
  centers[package] = center;
  listenFor(package);
  // The source's bundle says not to ask the user (UNSuppressUserAuthorizationPrompt): the
  // relay was switched on in iDroid's settings. A no there stays one. What is posted before
  // the answer would be dropped.
  dispatch_semaphore_t answered = dispatch_semaphore_create(0);
  [center requestAuthorizationWithOptions:UNAuthorizationOptionAlert | UNAuthorizationOptionSound
                        completionHandler:^(BOOL granted, NSError* error) {
    if (!granted) NSLog(@"idroid-notify: %@ may not notify (%@ %ld)", package, error.domain, (long)error.code);
    dispatch_semaphore_signal(answered);
  }];
  dispatch_semaphore_wait(answered, dispatch_time(DISPATCH_TIME_NOW, 5 * NSEC_PER_SEC));
  return center;
}

// Each notification with buttons has a category of its own, with its key as the name: iOS takes
// a source's categories as one set, so the set is kept here.
static NSMutableDictionary* categoriesOf(NSString* package) {
  static NSMutableDictionary* all;
  if (!all) all = [NSMutableDictionary dictionary];
  NSMutableDictionary* own = all[package];
  if (!own) all[package] = own = [NSMutableDictionary dictionary];
  return own;
}

static void setCategory(NSString* package, NSString* key, NSArray* buttons) {
  NSMutableArray* actions = [NSMutableArray array];
  for (id button in buttons) {
    if (![button isKindOfClass:[NSDictionary class]]) continue;
    NSString *name = textOf(button, @"id"), *title = textOf(button, @"title");
    if (!name.length || !title.length) continue;
    UNNotificationActionOptions options =
        truthOf(button, @"auth") ? UNNotificationActionOptionAuthenticationRequired : UNNotificationActionOptionNone;
    [actions addObject:truthOf(button, @"input")
        ? [UNTextInputNotificationAction actionWithIdentifier:name title:title options:options
                                         textInputButtonTitle:title textInputPlaceholder:textOf(button, @"hint")]
        : [UNNotificationAction actionWithIdentifier:name title:title options:options]];
  }
  NSMutableDictionary* own = categoriesOf(package);
  UNNotificationCategory* before = own[key];
  if (actions.count ? [before.actions isEqualToArray:actions] : !before) return;
  if (actions.count)
    own[key] = [UNNotificationCategory categoryWithIdentifier:key actions:actions intentIdentifiers:@[]
                                                      options:UNNotificationCategoryOptionNone];
  else
    [own removeObjectForKey:key];
  [centerOf(package) setNotificationCategories:[NSSet setWithArray:own.allValues]];
}

static void post(NSDictionary* message, NSString* key, NSString* package) {
  UNMutableNotificationContent* content = [[UNMutableNotificationContent alloc] init];
  content.title = textOf(message, @"title");
  content.subtitle = textOf(message, @"subtitle");
  content.body = textOf(message, @"text");
  content.threadIdentifier = package;
  content.userInfo = @{@"key" : key};
  id when = message[@"when"];
  if ([when isKindOfClass:[NSNumber class]] && [when doubleValue] > 0 &&
      [content respondsToSelector:@selector(setDate:)])
    [content setDate:[NSDate dateWithTimeIntervalSince1970:[when doubleValue] / 1000]];
  if (truthOf(message, @"quiet")) content.interruptionLevel = UNNotificationInterruptionLevelPassive;
  id buttons = message[@"actions"];
  setCategory(package, key, [buttons isKindOfClass:[NSArray class]] ? buttons : nil);
  if (categoriesOf(package)[key]) content.categoryIdentifier = key;
  UNNotificationRequest* request = [UNNotificationRequest requestWithIdentifier:identifierOf(key) content:content trigger:nil];
  [centerOf(package) addNotificationRequest:request withCompletionHandler:^(NSError* error) {
    if (error) NSLog(@"idroid-notify: %@: not posted: %@ %ld", package, error.domain, (long)error.code);
  }];
}

static void handle(NSDictionary* message) {
  NSString *op = textOf(message, @"op"), *key = textOf(message, @"key"), *package = textOf(message, @"pkg");
  if (!package.length) return;
  if ([op isEqualToString:@"clear"]) {
    [centerOf(package) removeAllDeliveredNotifications];
    [categoriesOf(package) removeAllObjects];
    [centerOf(package) setNotificationCategories:[NSSet set]];
  } else if (!key.length) return;
  else if ([op isEqualToString:@"post"]) post(message, key, package);
  else if ([op isEqualToString:@"remove"]) {
    [centerOf(package) removeDeliveredNotificationsWithIdentifiers:@[identifierOf(key)]];
    setCategory(package, key, nil);
  }
}

int main(void) {
  signal(SIGPIPE, SIG_IGN);
  @autoreleasepool {
    if (![UNUserNotificationCenter instancesRespondToSelector:@selector(initWithBundleIdentifier:)]) {
      NSLog(@"idroid-notify: this iOS has no initWithBundleIdentifier:");
      return 0;  // (launchd starts it again only after a failure)
    }
    gLink = [[Link alloc] init];
    if (![gLink listenOn:kSocket joined:nil taken:^(NSDictionary* message) { handle(message); } ended:nil]) return 1;
    startMirror();
    // The main thread is for what iOS calls back with.
  }
  dispatch_main();
}

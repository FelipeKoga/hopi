#import "hopi_firebase.h"

#import <objc/runtime.h>
#import <os/lock.h>
#import <stdatomic.h>
#import <stdlib.h>
#import <string.h>

// void (id, SEL, NSString *, NSDictionary *) on arm64: what FirebaseAnalytics 8.0, 11.0 and 13.2 declare.
static const char *const kLogEventEncoding = "v32@0:8@16@24";

typedef void (*hopi_fa_log_event_imp)(id, SEL, NSString *, NSDictionary *);

// Written once, before the method is replaced.
static hopi_fa_observer gObserver;
static int gMaxEntries;
static int gMaxValues;
static int gMaxDepth;
static NSUInteger gMaxChars;

static os_unfair_lock gInstallLock = OS_UNFAIR_LOCK_INIT;
// The observed method, NULL until installed; under gInstallLock.
static Method gMethod;
static _Atomic(IMP) gPrevious;

// True while this thread is reading an event: a log call the app's own values make then is not observed.
static __thread bool gObserving;

#pragma mark - Snapshot

static NSString *hopi_fa_text(NSString *text) {
    return text.length > gMaxChars ? [text substringToIndex:gMaxChars + 1] : [text copy];
}

static id hopi_fa_value(id value, int depth, int *values_left);

static NSDictionary *hopi_fa_map(NSDictionary *source, int depth, int *values_left) {
    NSMutableDictionary *out = [NSMutableDictionary dictionary];
    int entries = 0;
    for (id key in source) {
        if (entries++ > gMaxEntries || (*values_left)-- <= 0) break;
        id value = source[key];
        if (value == nil) continue;
        NSString *name = [key isKindOfClass:NSString.class] ? key : [key description];
        out[hopi_fa_text(name)] = hopi_fa_value(value, depth + 1, values_left);
    }
    return out;
}

static NSArray *hopi_fa_list(NSArray *source, int depth, int *values_left) {
    NSMutableArray *out = [NSMutableArray array];
    int entries = 0;
    for (id value in source) {
        if (entries++ > gMaxEntries || (*values_left)-- <= 0) break;
        [out addObject:hopi_fa_value(value, depth + 1, values_left)];
    }
    return out;
}

static id hopi_fa_value(id value, int depth, int *values_left) {
    if ([value isKindOfClass:NSString.class]) return hopi_fa_text(value);
    if ([value isKindOfClass:NSNumber.class] || value == NSNull.null) return value;
    // A container at the depth limit stays as an empty one, which the receiver cuts and reports.
    if ([value isKindOfClass:NSDictionary.class]) return depth >= gMaxDepth ? @{} : hopi_fa_map(value, depth, values_left);
    if ([value isKindOfClass:NSArray.class]) return depth >= gMaxDepth ? @[] : hopi_fa_list(value, depth, values_left);
    // A pure Swift object need not implement NSObject's classForCoder. Sending that
    // selector can trap outside Objective-C exception handling. Inspect the class directly.
    Class cls = object_getClass(value);
    if ([value isKindOfClass:NSDate.class]) cls = NSDate.class;
    if ([value isKindOfClass:NSSet.class]) cls = NSSet.class;
    return [NSString stringWithFormat:@"<%@>", NSStringFromClass(cls)];
}

#pragma mark - Hook

/** Hands a snapshot to the observer. An exception from the app's values ends here: only Hopi's copy is lost. */
static void hopi_fa_observe(NSString *name, NSDictionary *parameters) {
    if (gObserving || ![name isKindOfClass:NSString.class]) return;
    gObserving = true;
    @autoreleasepool {
        @try {
            int values_left = gMaxValues + 1;
            BOOL readable = [parameters isKindOfClass:NSDictionary.class];
            gObserver(hopi_fa_text(name), readable ? hopi_fa_map(parameters, 0, &values_left) : @{});
        } @catch (...) {
        }
    }
    gObserving = false;
}

static void hopi_fa_log_event(id self, SEL selector, NSString *name, NSDictionary *parameters) {
    hopi_fa_observe(name, parameters);
    // Outside any @try: the SDK gets the caller's own arguments, and the caller the SDK's exceptions.
    ((hopi_fa_log_event_imp)atomic_load(&gPrevious))(self, selector, name, parameters);
}

#pragma mark - Installation

/** The class method `selector` that `cls` itself defines (not inherited), or NULL. Sends no message to `cls`. */
static Method hopi_fa_own_class_method(Class cls, SEL selector) {
    unsigned int count = 0;
    Method *methods = class_copyMethodList(object_getClass(cls), &count);
    Method found = NULL;
    for (unsigned int i = 0; i < count && found == NULL; i++) {
        if (method_getName(methods[i]) == selector) found = methods[i];
    }
    free(methods);
    return found;
}

bool hopi_fa_install(const char *class_name, int max_entries, int max_values, int max_depth, int max_chars, hopi_fa_observer observer) {
    Class cls = objc_getClass(class_name);
    if (cls == Nil) return false;
    Method method = hopi_fa_own_class_method(cls, sel_registerName("logEventWithName:parameters:"));
    const char *encoding = method != NULL ? method_getTypeEncoding(method) : NULL;
    if (encoding == NULL || strcmp(encoding, kLogEventEncoding) != 0) return false;

    os_unfair_lock_lock(&gInstallLock);
    if (gMethod == NULL) {
        gObserver = [observer copy];
        gMaxEntries = max_entries;
        gMaxValues = max_values;
        gMaxDepth = max_depth;
        gMaxChars = (NSUInteger)max_chars;
        // Read first for a call that arrives before method_setImplementation returns the one it replaced.
        atomic_store(&gPrevious, method_getImplementation(method));
        atomic_store(&gPrevious, method_setImplementation(method, (IMP)hopi_fa_log_event));
        gMethod = method;
    }
    // The method, not its implementation: another library may have replaced it over Hopi's since.
    bool observed = gMethod == method;
    os_unfair_lock_unlock(&gInstallLock);
    return observed;
}

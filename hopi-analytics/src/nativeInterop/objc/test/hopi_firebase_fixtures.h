// Test only: a stand-in for the Firebase SDK's FIRAnalytics, and the calls an app could make to it.
#ifndef HOPI_FIREBASE_FIXTURES_H
#define HOPI_FIREBASE_FIXTURES_H

#import <Foundation/Foundation.h>
#include <stdbool.h>

NS_ASSUME_NONNULL_BEGIN

/** Clears what the stand-in recorded. */
void hopi_fx_reset(void);
/** How many times the stand-in's own implementation ran since the reset. */
int hopi_fx_calls(void);

void hopi_fx_log(NSString *name, NSDictionary<NSString *, id> *_Nullable parameters);
/** Logs {"value": "before"} in mutable objects the SDK then changes; true when it got the caller's very arguments. */
bool hopi_fx_log_mutable(void);
/** Logs an event for which the SDK raises; true when the caller catches that same exception. */
bool hopi_fx_log_sdk_raises(void);
/** Logs "outer", for which the SDK logs "inner" through its public method. */
void hopi_fx_log_nested(void);
/** Logs parameters whose enumeration logs an event too. */
void hopi_fx_log_reentrant_parameters(void);
/** Logs parameters whose enumeration raises. */
void hopi_fx_log_raising_parameters(void);
/** Logs a date, a set, a non-string key and an items array. */
void hopi_fx_log_unusual_values(void);

/** Replaces the method as another library would, over whatever is installed; the restore returns how many calls it saw. */
void hopi_fx_foreign_swizzle(void);
int hopi_fx_foreign_restore(void);

NS_ASSUME_NONNULL_END

#endif

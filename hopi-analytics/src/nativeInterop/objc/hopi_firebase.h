// Observes the Firebase SDK's public +[FIRAnalytics logEventWithName:parameters:] (Swift's
// Analytics.logEvent). The class is looked up by name, so Hopi neither links nor needs Firebase,
// and nothing changes in the process until hopi_fa_install is called.
#ifndef HOPI_FIREBASE_H
#define HOPI_FIREBASE_H

#import <Foundation/Foundation.h>
#include <stdbool.h>

NS_ASSUME_NONNULL_BEGIN

/**
 * Called on the app's thread before the SDK gets the event, with immutable values Hopi owns:
 * strings, numbers, NSNull, and dictionaries and arrays of those; any other value is its class name
 * in angle brackets. Whatever is over a limit is cut one past it, so the receiver, which applies the
 * same limits, still sees that the event was over.
 */
typedef void (^hopi_fa_observer)(NSString *name, NSDictionary<NSString *, id> *parameters);

/**
 * Replaces the class method of class_name ("FIRAnalytics") with one that calls observer and then the
 * method it replaced. True when the method is observed, also on a later call, which changes nothing;
 * false, changing nothing, when the class is absent, does not define the method itself, or defines
 * it with another signature. The limits are those of one event: entries per container, values in
 * all, nesting depth and characters per string.
 */
bool hopi_fa_install(const char *class_name, int max_entries, int max_values, int max_depth, int max_chars, hopi_fa_observer observer);

NS_ASSUME_NONNULL_END

#endif

#import "hopi_firebase_fixtures.h"

#import <objc/runtime.h>

static int gCalls;
static id gLastTarget;
static SEL gLastSelector;
static id gLastName;
static id gLastParameters;
static NSException *gRaised;

/** The SDK's public declaration (FIRAnalytics.h). */
@interface FIRAnalytics : NSObject
+ (void)logEventWithName:(NSString *)name parameters:(nullable NSDictionary<NSString *, id> *)parameters;
@end

@implementation FIRAnalytics
+ (void)logEventWithName:(NSString *)name parameters:(NSDictionary<NSString *, id> *)parameters {
    gCalls++;
    gLastTarget = self;
    gLastSelector = _cmd;
    gLastName = name;
    gLastParameters = parameters;
    if ([name isEqualToString:@"outer"]) [self logEventWithName:@"inner" parameters:nil];
    if ([name isEqualToString:@"mutable"]) {
        [(NSMutableString *)name setString:@"changed"];
        [(NSMutableString *)parameters[@"value"] setString:@"after"];
        [(NSMutableDictionary *)parameters setValue:@"added" forKey:@"added"];
    }
    if ([name isEqualToString:@"raises"]) {
        gRaised = [NSException exceptionWithName:@"HopiFxException" reason:nil userInfo:nil];
        @throw gRaised;
    }
}
@end

#pragma mark - Classes the observer must refuse

@interface HopiFxNoMethod : NSObject
@end
@implementation HopiFxNoMethod
@end

@interface HopiFxInstanceMethod : NSObject
@end
@implementation HopiFxInstanceMethod
- (void)logEventWithName:(__unused NSString *)name parameters:(__unused NSDictionary *)parameters {
}
@end

@interface HopiFxOtherSignature : NSObject
@end
@implementation HopiFxOtherSignature
+ (BOOL)logEventWithName:(__unused NSString *)name parameters:(__unused NSDictionary *)parameters {
    return YES;
}
@end

@interface HopiFxInheritedMethod : FIRAnalytics
@end
@implementation HopiFxInheritedMethod
@end

// Compatible, but not the class the observer is installed on.
@interface HopiFxSecondClass : NSObject
@end
@implementation HopiFxSecondClass
+ (void)logEventWithName:(__unused NSString *)name parameters:(__unused NSDictionary *)parameters {
}
@end

#pragma mark - Hostile parameters

@interface HopiFxDictionary : NSDictionary
@property(nonatomic) BOOL raises;
@end
@implementation HopiFxDictionary
- (NSUInteger)count {
    return 1;
}
- (id)objectForKey:(__unused id)key {
    return @"value";
}
- (NSEnumerator *)keyEnumerator {
    if (self.raises) [NSException raise:NSGenericException format:@"mutated while being enumerated"];
    [FIRAnalytics logEventWithName:@"from_parameters" parameters:nil];
    return @[ @"key" ].objectEnumerator;
}
- (NSUInteger)countByEnumeratingWithState:(NSFastEnumerationState *)state objects:(id __unsafe_unretained[])buffer count:(NSUInteger)length {
    if (state->state != 0 || length == 0) return 0;
    // Use the enumerator's buffer. A temporary NSArray can leave itemsPtr dangling on return.
    buffer[0] = [self keyEnumerator].nextObject;
    state->itemsPtr = buffer;
    state->mutationsPtr = &state->extra[0];
    state->state = 1;
    return 1;
}
@end

#pragma mark - Calls

void hopi_fx_reset(void) {
    gCalls = 0;
    gLastTarget = gLastName = gLastParameters = nil;
    gLastSelector = NULL;
}

int hopi_fx_calls(void) { return gCalls; }

void hopi_fx_log(NSString *name, NSDictionary<NSString *, id> *parameters) {
    [FIRAnalytics logEventWithName:name parameters:parameters];
}

bool hopi_fx_log_mutable(void) {
    NSMutableString *name = [@"mutable" mutableCopy];
    NSMutableDictionary *parameters = [@{@"value" : [@"before" mutableCopy]} mutableCopy];
    [FIRAnalytics logEventWithName:name parameters:parameters];
    return gLastTarget == FIRAnalytics.class && gLastSelector == @selector(logEventWithName:parameters:) &&
        gLastName == name && gLastParameters == parameters && [parameters[@"added"] isEqual:@"added"];
}

bool hopi_fx_log_sdk_raises(void) {
    @try {
        [FIRAnalytics logEventWithName:@"raises" parameters:nil];
    } @catch (NSException *exception) {
        return exception == gRaised;
    }
    return false;
}

void hopi_fx_log_nested(void) { [FIRAnalytics logEventWithName:@"outer" parameters:nil]; }

void hopi_fx_log_reentrant_parameters(void) {
    [FIRAnalytics logEventWithName:@"reentrant" parameters:[HopiFxDictionary new]];
}

void hopi_fx_log_raising_parameters(void) {
    HopiFxDictionary *parameters = [HopiFxDictionary new];
    parameters.raises = YES;
    [FIRAnalytics logEventWithName:@"raising" parameters:parameters];
}

// Calling classForCoder on an arbitrary SDK argument is unsafe (e.g. a pure Swift object).
@interface HopiFxOpaque : NSObject
@end
@implementation HopiFxOpaque
- (Class)classForCoder { [self doesNotRecognizeSelector:_cmd]; return Nil; }
@end

void hopi_fx_log_unusual_values(void) {
    NSMutableDictionary *parameters = [NSMutableDictionary dictionary];
    parameters[@"date"] = NSDate.date;
    parameters[@"set"] = [NSSet setWithObject:@1];
    parameters[@"opaque"] = [HopiFxOpaque new];
    parameters[@"items"] = @[ @{@"item_id" : @"sku", @"quantity" : @2, @"none" : NSNull.null, @"gift" : @YES} ];
    [(NSMutableDictionary *)parameters setObject:@1.5 forKey:(id)@7];
    [FIRAnalytics logEventWithName:@"unusual" parameters:parameters];
}

#pragma mark - Another library's swizzle

static IMP gForeignPrevious;
static int gForeignCalls;

static void hopi_fx_foreign(id self, SEL selector, NSString *name, NSDictionary *parameters) {
    gForeignCalls++;
    ((void (*)(id, SEL, NSString *, NSDictionary *))gForeignPrevious)(self, selector, name, parameters);
}

static Method hopi_fx_method(void) { return class_getClassMethod(FIRAnalytics.class, @selector(logEventWithName:parameters:)); }

void hopi_fx_foreign_swizzle(void) {
    gForeignCalls = 0;
    gForeignPrevious = method_getImplementation(hopi_fx_method());
    method_setImplementation(hopi_fx_method(), (IMP)hopi_fx_foreign);
}

int hopi_fx_foreign_restore(void) {
    method_setImplementation(hopi_fx_method(), gForeignPrevious);
    return gForeignCalls;
}

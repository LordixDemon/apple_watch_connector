#import <Foundation/Foundation.h>
#import <objc/message.h>
#import <objc/runtime.h>

// Read-only watchOS Simulator enumeration helper.
// Includes built-in legacy NTKFace styles (Modular Compact=34, Meridian=40) and
// watchOS 26.2 resource-free bundles gated by simulator-only device capability
// checks (Snoopy, Pride Harmony, Unity Rhythm). Never opens a Watch transport.
static BOOL ntkSimAlwaysUnrestricted(id self, SEL _cmd, id device) {
    (void)self; (void)_cmd; (void)device;
    return NO;
}

static NSString *ntkSimFamilyId(NSDictionary *json) {
    if (![json isKindOfClass:NSDictionary.class]) return nil;
    if ([json[@"bundle id"] isKindOfClass:NSString.class]) {
        return [@"bundle:" stringByAppendingString:json[@"bundle id"]];
    }
    if ([json[@"face type"] isKindOfClass:NSString.class]) {
        return [@"type:" stringByAppendingString:json[@"face type"]];
    }
    return nil;
}

__attribute__((unused))
static BOOL ntkSimIsAllowedStaticCustomData(NSDictionary *json) {
    if (!json[@"customData"]) return YES;
    // Artist (NTKAkitaFaceBundle) is resource-free with a static morphConfig string.
    if ([json[@"bundle id"] isEqual:@"com.apple.NTKAkitaFaceBundle"]
            && [json[@"customData"] isKindOfClass:NSDictionary.class]
            && [json[@"customData"] count] == 1
            && [json[@"customData"][@"morphConfig"] isKindOfClass:NSString.class]) {
        return YES;
    }
    return NO;
}

static void ntkSimLoadExtraResourceFreeBundles(id device) {
    NSString *simRoot = NSProcessInfo.processInfo.environment[@"SIMULATOR_ROOT"];
    if (!simRoot.length) return;
    NSArray *names = @[
        @"NTKEsterbrookFaceBundle",
        @"NTKPride2025FaceBundle",
        @"NTKUnity2025FaceBundle",
    ];
    for (NSString *name in names) {
        NSString *path = [simRoot stringByAppendingFormat:
            @"/System/Library/NanoTimeKit/FaceBundles/%@.bundle", name];
        NSBundle *nb = [NSBundle bundleWithPath:path];
        if (![nb loadAndReturnError:nil] || !nb.principalClass) continue;
        id inst = [[nb.principalClass alloc] init];
        id face = ((id (*)(id, SEL, id))objc_msgSend)(
            inst, NSSelectorFromString(@"defaultFaceForDevice:"), device);
        if (!face) continue;
        Method m1 = class_getClassMethod([face class], NSSelectorFromString(@"isRestrictedForDevice:"));
        if (m1) method_setImplementation(m1, (IMP)ntkSimAlwaysUnrestricted);
        Method m2 = class_getClassMethod([nb.principalClass class], NSSelectorFromString(@"isRestrictedForDevice:"));
        if (m2) method_setImplementation(m2, (IMP)ntkSimAlwaysUnrestricted);
    }
}

typedef void (^NTKSimFaceFactoryBlock)(NSString *family, id bundleOrNil, NSString *titleFallback, id (^makeFace)(void));

static void ntkSimEnumerateAllFaces(id device, NTKSimFaceFactoryBlock block) {
    ntkSimLoadExtraResourceFreeBundles(device);
    NSMutableSet *seen = NSMutableSet.set;
    id manager = ((id (*)(id, SEL))objc_msgSend)(
        NSClassFromString(@"NTKFaceBundleManager"), NSSelectorFromString(@"sharedManager"));
    void (^onBundle)(id) = ^(id bundle) {
        id face = ((id (*)(id, SEL, id))objc_msgSend)(
            bundle, NSSelectorFromString(@"defaultFaceForDevice:"), device);
        NSDictionary *json = face ? ((id (*)(id, SEL))objc_msgSend)(
            face, NSSelectorFromString(@"JSONObjectRepresentation")) : nil;
        NSString *family = ntkSimFamilyId(json);
        if (!family || [seen containsObject:family]) return;
        [seen addObject:family];
        block(family, bundle, nil, ^id {
            return ((id (*)(id, SEL, id))objc_msgSend)(
                bundle, NSSelectorFromString(@"defaultFaceForDevice:"), device);
        });
    };
    ((void (*)(id, SEL, id, BOOL, id))objc_msgSend)(
        manager,
        NSSelectorFromString(@"enumerateFaceBundlesOnDevice:includingLegacy:withBlock:"),
        device, YES, onBundle);

    // Explicitly include the simulator-unrestricted bundles if not already visited.
    for (NSString *bid in @[@"com.apple.NTKEsterbrookFaceBundle",
                            @"com.apple.watchface.Pride2025",
                            @"com.apple.NTKUnity2025FaceBundle"]) {
        id bundle = ((id (*)(id, SEL, id, id))objc_msgSend)(
            manager,
            NSSelectorFromString(@"faceBundleForBundleIdentifier:onDevice:"),
            bid, device);
        if (bundle) onBundle(bundle);
    }

    // Include built-in NTKFace subclasses omitted by NTKFaceBundleManager:
    // style 34 = Modular Compact (type:whistler-subdials), style 40 = Meridian (type:blackcomb).
    NSArray *builtIns = @[
        @{@"style": @40, @"title": @"Meridian"},
        @{@"style": @34, @"title": @"Modular Compact"},
    ];
    Class faceClass = NSClassFromString(@"NTKFace");
    SEL styleSel = NSSelectorFromString(@"defaultFaceOfStyle:forDevice:");
    for (NSDictionary *spec in builtIns) {
        NSInteger style = [spec[@"style"] integerValue];
        id sample = ((id (*)(id, SEL, NSInteger, id))objc_msgSend)(faceClass, styleSel, style, device);
        NSDictionary *json = sample ? ((id (*)(id, SEL))objc_msgSend)(
            sample, NSSelectorFromString(@"JSONObjectRepresentation")) : nil;
        NSString *family = ntkSimFamilyId(json);
        if (!family || [seen containsObject:family]) continue;
        [seen addObject:family];
        block(family, nil, spec[@"title"], ^id {
            return ((id (*)(id, SEL, NSInteger, id))objc_msgSend)(faceClass, styleSel, style, device);
        });
    }
}

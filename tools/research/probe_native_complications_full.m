#import <Foundation/Foundation.h>
#import <CoreGraphics/CoreGraphics.h>
#import <objc/message.h>
#import <objc/runtime.h>
#import <dlfcn.h>
#import "native_face_bundle_enumeration.h"

static id call0(id obj, NSString *selName) {
    if (!obj) return nil;
    SEL s = NSSelectorFromString(selName);
    if (![obj respondsToSelector:s]) return nil;
    return ((id (*)(id, SEL))objc_msgSend)(obj, s);
}

static id call1(id obj, NSString *selName, id a1) {
    if (!obj) return nil;
    SEL s = NSSelectorFromString(selName);
    if (![obj respondsToSelector:s]) return nil;
    return ((id (*)(id, SEL, id))objc_msgSend)(obj, s, a1);
}

static NSString *safeStr(id obj) {
    return [obj isKindOfClass:NSString.class] && [(NSString *)obj length] ? (NSString *)obj : nil;
}

static id findFaceViewInView(id view, NSUInteger depth) {
    if (!view || depth > 12) return nil;
    Class fvClass = NSClassFromString(@"NTKFaceView");
    if (fvClass && [view isKindOfClass:fvClass]) return view;
    NSArray *subs = call0(view, @"subviews");
    if ([subs isKindOfClass:NSArray.class]) {
        for (id sub in subs) {
            id found = findFaceViewInView(sub, depth + 1);
            if (found) return found;
        }
    }
    return nil;
}

static NSDictionary *extractSlotFrame(id faceView, NSString *slot, CGFloat scale, CGSize screenSize) {
    id layout = call1(faceView, @"complicationLayoutforSlot:", slot);
    if (!layout) return nil;
    SEL ruleSel = NSSelectorFromString(@"defaultLayoutRuleForState:");
    if (![layout respondsToSelector:ruleSel]) return nil;
    id rule = ((id (*)(id, SEL, NSInteger))objc_msgSend)(layout, ruleSel, 0);
    if (!rule) return nil;

    CGRect frame = CGRectZero;
    @try {
        id rv = [rule valueForKey:@"referenceFrame"];
        if ([rv isKindOfClass:NSValue.class]) {
            [rv getValue:&frame size:sizeof(frame)];
        }
    } @catch (NSException *ex) { (void)ex; return nil; }
    if (CGRectIsEmpty(frame) || !isfinite(frame.origin.x) || !isfinite(frame.origin.y)
            || !isfinite(frame.size.width) || !isfinite(frame.size.height)) {
        return nil;
    }

    NSInteger hLayout = 1, vLayout = 1;
    if ([rule respondsToSelector:NSSelectorFromString(@"horizontalLayout")]) {
        hLayout = ((NSInteger (*)(id, SEL))objc_msgSend)(rule, NSSelectorFromString(@"horizontalLayout"));
    }
    if ([rule respondsToSelector:NSSelectorFromString(@"verticalLayout")]) {
        vLayout = ((NSInteger (*)(id, SEL))objc_msgSend)(rule, NSSelectorFromString(@"verticalLayout"));
    }
    BOOL clips = NO;
    if ([rule respondsToSelector:NSSelectorFromString(@"clipsToReferenceFrame")]) {
        clips = ((BOOL (*)(id, SEL))objc_msgSend)(rule, NSSelectorFromString(@"clipsToReferenceFrame"));
    }
    // Note: skip contentTransform struct-return ABI risk; read via KVC NSValue!
    CGAffineTransform transform = CGAffineTransformIdentity;
    @try {
        id tv = [rule valueForKey:@"contentTransform"];
        if ([tv isKindOfClass:NSValue.class]) {
            [tv getValue:&transform size:sizeof(transform)];
        }
    } @catch (NSException *ex) { (void)ex; }

    CGFloat wPx = screenSize.width * scale;
    CGFloat hPx = screenSize.height * scale;
    double x = frame.origin.x * scale;
    double y = frame.origin.y * scale;
    double w = frame.size.width * scale;
    double h = frame.size.height * scale;

    NSMutableDictionary *d = [NSMutableDictionary dictionaryWithDictionary:@{
        @"x": @(round(x * 100.0) / 100.0),
        @"y": @(round(y * 100.0) / 100.0),
        @"w": @(round(w * 100.0) / 100.0),
        @"h": @(round(h * 100.0) / 100.0),
        @"nx": @(round((x / wPx) * 100000.0) / 100000.0),
        @"ny": @(round((y / hPx) * 100000.0) / 100000.0),
        @"nw": @(round((w / wPx) * 100000.0) / 100000.0),
        @"nh": @(round((h / hPx) * 100000.0) / 100000.0),
        @"hAlign": @(hLayout),
        @"vAlign": @(vLayout),
        @"clips": @(clips),
    }];
    if (!CGAffineTransformIsIdentity(transform)) {
        d[@"transform"] = @[
            @(round(transform.a * 10000.0) / 10000.0),
            @(round(transform.b * 10000.0) / 10000.0),
            @(round(transform.c * 10000.0) / 10000.0),
            @(round(transform.d * 10000.0) / 10000.0),
            @(round(transform.tx * scale * 100.0) / 100.0),
            @(round(transform.ty * scale * 100.0) / 100.0),
        ];
    }
    return d;
}

static NSDictionary *extractAllSlotsViaSnapshotter(id face, id snapshotter, NSDictionary *snapOptions,
        CGFloat scale, CGSize screenSize, NSDictionary *slotKeyMap) {
    NSDictionary *descriptors = call0(face, @"_complicationSlotDescriptors");
    NSUInteger expectedCount = descriptors.count;
    for (int attempt = 0; attempt < 2; attempt++) {
        __block BOOL finished = NO;
        __block NSMutableDictionary *captured = nil;
        void (^completion)(id, id) = ^(id result, id error) {
            (void)result; (void)error;
            finished = YES;
        };
        ((void (*)(id, SEL, id, id, id))objc_msgSend)(snapshotter,
            NSSelectorFromString(@"requestSnapshotOfFace:options:completion:"), face, snapOptions, completion);

        NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:12];
        while (!finished && deadline.timeIntervalSinceNow > 0) {
            [[NSRunLoop currentRunLoop] runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.005]];
            if (!captured || captured.count < expectedCount) {
                id window = [snapshotter valueForKey:@"_snapshotWindow"];
                id fv = findFaceViewInView(window, 0);
                if (fv) {
                    NSMutableDictionary *frames = NSMutableDictionary.dictionary;
                    for (NSString *internalSlot in descriptors) {
                        NSString *wireKey = slotKeyMap[internalSlot] ?: internalSlot;
                        NSDictionary *rect = extractSlotFrame(fv, internalSlot, scale, screenSize);
                        if (rect) frames[wireKey] = rect;
                    }
                    if (frames.count > captured.count) captured = frames;
                }
            }
        }
        if (!captured || captured.count < expectedCount) {
            id window = [snapshotter valueForKey:@"_snapshotWindow"];
            id fv = findFaceViewInView(window, 0);
            if (fv) {
                NSMutableDictionary *frames = NSMutableDictionary.dictionary;
                for (NSString *internalSlot in descriptors) {
                    NSString *wireKey = slotKeyMap[internalSlot] ?: internalSlot;
                    NSDictionary *rect = extractSlotFrame(fv, internalSlot, scale, screenSize);
                    if (rect) frames[wireKey] = rect;
                }
                if (frames.count > captured.count) captured = frames;
            }
        }
        if (captured.count > 0) return captured;
    }
    return @{};
}

static NSString *resolveWireSlotKey(id face, NSString *internalSlot, id sampleComp) {
    if (!sampleComp) return internalSlot;
    @try {
        ((void (*)(id, SEL, id, id))objc_msgSend)(face, NSSelectorFromString(@"setComplication:forSlot:"), sampleComp, internalSlot);
        NSDictionary *json = call0(face, @"JSONObjectRepresentation");
        NSDictionary *comps = json[@"complications"];
        if ([comps isKindOfClass:NSDictionary.class] && comps.count == 1) {
            NSString *k = comps.allKeys.firstObject;
            ((void (*)(id, SEL, id, id))objc_msgSend)(face, NSSelectorFromString(@"setComplication:forSlot:"), nil, internalSlot);
            return k;
        }
        ((void (*)(id, SEL, id, id))objc_msgSend)(face, NSSelectorFromString(@"setComplication:forSlot:"), nil, internalSlot);
    } @catch (NSException *ex) { (void)ex; }
    return internalSlot;
}

int main(int argc, const char **argv) {
    @autoreleasepool {
        if (argc != 4) {
            fprintf(stderr, "Usage: %s <watchos_26_2.json> <complication_layouts_26_2.json> <out_dir>\n", argv[0]);
            return 2;
        }
        NSString *watchosPath = @(argv[1]);
        NSString *layoutsPath = @(argv[2]);
        NSString *outDir = [@(argv[3]) stringByStandardizingPath];
        if (![outDir hasPrefix:@"/tmp/"] && ![outDir hasPrefix:@"/private/tmp/"]) return 2;
        [[NSFileManager defaultManager] createDirectoryAtPath:outDir withIntermediateDirectories:YES attributes:nil error:nil];

        [NSUserDefaults.standardUserDefaults setVolatileDomain:@{
            @"AppleLanguages": @[@"en"], @"AppleLocale": @"en_US"
        } forName:NSArgumentDomain];

        if (!dlopen("/System/Library/PrivateFrameworks/NanoTimeKit.framework/NanoTimeKit", RTLD_NOW)) return 3;
        dlopen("/System/Library/Frameworks/ClockKit.framework/ClockKit", RTLD_NOW);
        dlopen("/System/Library/PrivateFrameworks/ClockComplications.framework/ClockComplications", RTLD_NOW);
        dlopen("/System/Library/Frameworks/UIKit.framework/UIKit", RTLD_NOW);

        id device = call0(NSClassFromString(@"CLKDevice"), @"currentDevice");
        CGFloat scale = ((CGFloat (*)(id, SEL))objc_msgSend)(device, NSSelectorFromString(@"screenScale"));
        CGRect bounds = ((CGRect (*)(id, SEL))objc_msgSend)(device, NSSelectorFromString(@"screenBounds"));
        fprintf(stderr, "Device scale=%.1f bounds=%.0fx%.0f (%.0fx%.0f px)\n",
            scale, bounds.size.width, bounds.size.height, bounds.size.width * scale, bounds.size.height * scale);

        NSDictionary *watchosDoc = [NSJSONSerialization JSONObjectWithData:[NSData dataWithContentsOfFile:watchosPath] options:0 error:nil];
        NSDictionary *layoutsDoc = [NSJSONSerialization JSONObjectWithData:[NSData dataWithContentsOfFile:layoutsPath] options:0 error:nil];

        NSMutableDictionary *factories = NSMutableDictionary.dictionary;
        NSMutableDictionary *bundles = NSMutableDictionary.dictionary;
        ntkSimEnumerateAllFaces(device, ^(NSString *family, id bundle, NSString *titleFallback, id (^makeFace)(void)) {
            (void)titleFallback;
            factories[family] = [makeFace copy];
            if (bundle) bundles[family] = bundle;
        });
        id mgr = call0(NSClassFromString(@"NTKFaceBundleManager"), @"sharedManager");
        SEL enumSel = NSSelectorFromString(@"enumerateFaceBundlesOnDevice:withBlock:");
        if (mgr && [mgr respondsToSelector:enumSel]) {
            ((void (*)(id, SEL, id, void (^)(id)))objc_msgSend)(mgr, enumSel, device, ^(id bundle) {
                NSString *bid = safeStr(call0(bundle, @"identifier"));
                if ([bid isEqualToString:@"com.apple.NTKParmesanFaceBundle"]) {
                    bundles[@"bundle:com.apple.NTKParmesanFaceBundle"] = bundle;
                }
            });
        }

        // 1. Official Face Descriptions
        NSMutableDictionary *descriptions = NSMutableDictionary.dictionary;
        for (NSString *family in bundles) {
            id bundle = bundles[family];
            NSString *desc = safeStr(call1(bundle, @"galleryDescriptionForDevice:", device))
                ?: safeStr(call0(bundle, @"galleryDescriptionText"));
            if (desc) descriptions[family] = desc;
        }
        for (NSDictionary *tmpl in watchosDoc[@"templates"]) {
            NSString *family = tmpl[@"family"];
            if (descriptions[family]) continue;
            id (^makeFace)(void) = factories[family];
            if (!makeFace) continue;
            id face = makeFace();
            NSString *desc = safeStr(call0(face, @"faceDescription"))
                ?: safeStr(call0(face, @"faceDescriptionForExternal"));
            if (desc) descriptions[family] = desc;
        }
        fprintf(stderr, "Extracted %lu face descriptions\n", (unsigned long)descriptions.count);

        // 2. Enumerate ALL Built-in NTKComplications & ALL ComplicationBundle DataSource classes
        Class compClass = NSClassFromString(@"NTKComplication");
        Class dsBaseClass = NSClassFromString(@"NTKComplicationDataSource");
        Class bundleCompClass = NSClassFromString(@"NTKBundleComplication");
        id bundleMgr = call0(NSClassFromString(@"NTKBundleComplicationManager"), @"sharedManager");
        NSArray<NSNumber *> *allFamilyIds = @[@0, @1, @2, @3, @4, @6, @7, @8, @9, @10, @11, @12, @100, @101, @104, @106];

        NSMutableArray *builtinList = NSMutableArray.array;
        NSMutableSet *seenKeys = NSMutableSet.set;

        void (^recordComplication)(id, NSString *, Class) = ^(id comp, NSString *sourceKind, Class explicitDsClass) {
            if (!comp) return;
            NSDictionary *jsonRep = call0(comp, @"JSONObjectRepresentation");
            if (![jsonRep isKindOfClass:NSDictionary.class] || !jsonRep.count) return;
            NSData *canonData = [NSJSONSerialization dataWithJSONObject:jsonRep options:NSJSONWritingSortedKeys error:nil];
            if (!canonData) return;
            NSString *canonKey = [[NSString alloc] initWithData:canonData encoding:NSUTF8StringEncoding];
            if ([seenKeys containsObject:canonKey]) return;

            id roundTrip = call1(compClass, @"complicationWithJSONObjectRepresentation:", jsonRep);
            if (!roundTrip) return;

            NSUInteger ctype = 0;
            if ([comp respondsToSelector:NSSelectorFromString(@"complicationType")]) {
                ctype = ((NSUInteger (*)(id, SEL))objc_msgSend)(comp, NSSelectorFromString(@"complicationType"));
            }
            if (ctype == 0) return;

            BOOL isBundle = [comp isKindOfClass:bundleCompClass];
            NSMutableArray *supported = NSMutableArray.array;
            SEL dsTypeSel = NSSelectorFromString(@"dataSourceClassForComplicationType:family:forDevice:");
            SEL dsBundleSel = NSSelectorFromString(@"dataSourceClassForBundleComplication:withFamily:andDevice:factorInMigration:");
            SEL acceptsFamSel = NSSelectorFromString(@"acceptsComplicationFamily:forDevice:");
            for (NSNumber *fid in allFamilyIds) {
                BOOL ok = NO;
                if (explicitDsClass && [explicitDsClass respondsToSelector:acceptsFamSel]) {
                    ok = ((BOOL (*)(id, SEL, NSInteger, id))objc_msgSend)(explicitDsClass, acceptsFamSel, fid.integerValue, device);
                }
                if (!ok && isBundle && bundleMgr && [bundleMgr respondsToSelector:dsBundleSel]) {
                    ok = ((Class (*)(id, SEL, id, NSInteger, id, BOOL))objc_msgSend)(
                        bundleMgr, dsBundleSel, comp, fid.integerValue, device, NO) != nil;
                }
                if (!ok && !isBundle && dsBaseClass && [dsBaseClass respondsToSelector:dsTypeSel]) {
                    ok = ((Class (*)(id, SEL, NSUInteger, NSInteger, id))objc_msgSend)(
                        dsBaseClass, dsTypeSel, ctype, fid.integerValue, device) != nil;
                }
                if (ok) [supported addObject:fid];
            }
            if (!supported.count) return;
            [seenKeys addObject:canonKey];

            NSString *bundleId = safeStr(jsonRep[@"bundle identifier"]) ?: @"";
            NSString *appId = safeStr(jsonRep[@"bundle app identifier"]) ?: safeStr(call0(comp, @"appIdentifier")) ?: @"";
            NSString *detail = safeStr(call0(comp, @"localizedRichDetailText"))
                ?: safeStr(call0(comp, @"localizedDetailText"))
                ?: safeStr(call0(comp, @"localizedRichKeylineLabelText"))
                ?: safeStr(call0(comp, @"localizedKeylineLabelText"))
                ?: (explicitDsClass ? safeStr(call0(explicitDsClass, @"localizedComplicationName")) : nil)
                ?: (bundleId.length && bundleMgr ? safeStr(call1(bundleMgr, @"localizedComplicationNameForBundleIdentifier:", bundleId)) : nil)
                ?: @"";
            NSString *sectionHeader = safeStr(call0(comp, @"localizedSectionHeaderName"))
                ?: (explicitDsClass ? safeStr(call0(explicitDsClass, @"localizedAppName")) : nil)
                ?: (bundleId.length && bundleMgr ? safeStr(call1(bundleMgr, @"localizedAppNameForBundleIdentifier:", bundleId)) : nil)
                ?: @"";
            NSString *analyticsId = safeStr(call0(comp, @"analyticsIdentifier")) ?: @"";

            [builtinList addObject:@{
                @"source": sourceKind,
                @"type": @(ctype),
                @"appId": appId,
                @"bundleId": bundleId,
                @"dsClass": explicitDsClass ? NSStringFromClass(explicitDsClass) : @"",
                @"analyticsId": analyticsId,
                @"sectionHeader": sectionHeader,
                @"label": detail,
                @"supportedFamilies": supported,
                @"json": jsonRep,
            }];
        };

        // 2a. Built-in NTKComplication types 1..70
        SEL allOfTypeSel = NSSelectorFromString(@"allComplicationsOfType:");
        for (NSUInteger t = 1; t <= 70; t++) {
            @try {
                NSArray *comps = ((id (*)(id, SEL, NSUInteger))objc_msgSend)(compClass, allOfTypeSel, t);
                if ([comps isKindOfClass:NSArray.class]) {
                    for (id c in comps) recordComplication(c, @"ntk-type", nil);
                }
            } @catch (NSException *ex) { (void)ex; }
        }

        // 2b. Load ALL 25 ComplicationBundles directly and enumerate CLKCComplicationBundleDataSource subclasses!
        NSString *simRoot = NSProcessInfo.processInfo.environment[@"SIMULATOR_ROOT"] ?: @"";
        NSString *cbDir = [simRoot stringByAppendingPathComponent:@"System/Library/NanoTimeKit/ComplicationBundles"];
        NSArray *cbItems = [[NSFileManager defaultManager] contentsOfDirectoryAtPath:cbDir error:nil];
        for (NSString *item in cbItems) {
            if (![item hasSuffix:@".bundle"]) continue;
            @try {
                NSBundle *b = [NSBundle bundleWithPath:[cbDir stringByAppendingPathComponent:item]];
                [b load];
            } @catch (NSException *ex) { (void)ex; }
        }
        Class bundleDsBase = NSClassFromString(@"CLKCComplicationBundleDataSource");
        int numClasses = objc_getClassList(NULL, 0);
        NSMutableArray *dsClasses = NSMutableArray.array;
        if (numClasses > 0 && bundleDsBase) {
            Class *allCls = (Class *)malloc(sizeof(Class) * (size_t)numClasses);
            numClasses = objc_getClassList(allCls, numClasses);
            for (int i = 0; i < numClasses; i++) {
                Class sc = class_getSuperclass(allCls[i]);
                while (sc) {
                    if (sc == bundleDsBase) {
                        [dsClasses addObject:allCls[i]];
                        break;
                    }
                    sc = class_getSuperclass(sc);
                }
            }
            free(allCls);
        }
        fprintf(stderr, "Loaded %lu ComplicationBundles -> found %lu CLKCComplicationBundleDataSource subclasses\n",
            (unsigned long)cbItems.count, (unsigned long)dsClasses.count);
        Class clkcBundleCompClass = NSClassFromString(@"CLKCBundleComplication");
        for (Class dsClass in dsClasses) {
            @try {
                NSString *bId = safeStr(call0(dsClass, @"bundleIdentifier"));
                NSString *aId = safeStr(call0(dsClass, @"appIdentifier"))
                    ?: safeStr(call0(dsClass, @"complicationApplicationIdentifier"))
                    ?: @"";
                if (!bId.length) continue;
                id bc = nil;
                if ([bundleCompClass respondsToSelector:NSSelectorFromString(@"bundledComplicationWithBundleIdentifier:appBundleIdentifier:")]) {
                    bc = ((id (*)(id, SEL, id, id))objc_msgSend)(bundleCompClass,
                        NSSelectorFromString(@"bundledComplicationWithBundleIdentifier:appBundleIdentifier:"),
                        bId, aId);
                }
                if (!bc && clkcBundleCompClass) {
                    id inner = ((id (*)(id, SEL, id, id))objc_msgSend)(clkcBundleCompClass,
                        NSSelectorFromString(@"complicationWithBundleIdentifier:appBundleIdentifier:"),
                        bId, aId);
                    if (inner) bc = call1(bundleCompClass, @"bundledComplicationWithComplication:", inner);
                }
                if (bc) recordComplication(bc, @"bundle-class", dsClass);
                NSArray *descs = call0(dsClass, @"complicationDescriptors");
                if ([descs isKindOfClass:NSArray.class]) {
                    for (id desc in descs) {
                        id bcd = ((id (*)(id, SEL, id, id, id))objc_msgSend)(bundleCompClass,
                            NSSelectorFromString(@"bundledComplicationWithBundleIdentifier:appBundleIdentifier:complicationDescriptor:"),
                            bId, aId, desc);
                        if (!bcd && clkcBundleCompClass) {
                            id inner = ((id (*)(id, SEL, id, id, id))objc_msgSend)(clkcBundleCompClass,
                                NSSelectorFromString(@"complicationWithBundleIdentifier:appBundleIdentifier:complicationDescriptor:"),
                                bId, aId, desc);
                            if (inner) bcd = call1(bundleCompClass, @"bundledComplicationWithComplication:", inner);
                        }
                        if (bcd) recordComplication(bcd, @"bundle-desc", dsClass);
                    }
                }
            } @catch (NSException *ex) { (void)ex; }
        }
        fprintf(stderr, "Discovered %lu verified built-in & bundle complications\n", (unsigned long)builtinList.count);

        // 3. Extract Exact Slot Geometry via NTKFaceSnapshotter for ALL 45 slot-bearing families
        id probeComp = call0(compClass, @"calendarTimelineComplication");
        fprintf(stderr, "probeComp=%s\n", probeComp ? NSStringFromClass([probeComp class]).UTF8String : "nil");
        id snapshotter = call0(call0(NSClassFromString(@"NTKFaceSnapshotter"), @"alloc"), @"init");
        NSDictionary *snapOptions = call0(NSClassFromString(@"NTKFaceSnapshotter"), @"defaultModernSnapshotOptions");
        fprintf(stderr, "snapshotter=%s\n", snapshotter ? NSStringFromClass([snapshotter class]).UTF8String : "nil");

        NSMutableDictionary *slotFramesByFamily = NSMutableDictionary.dictionary;
        NSDictionary *layoutFamilies = layoutsDoc[@"families"];

        for (NSDictionary *tmpl in watchosDoc[@"templates"]) {
            NSString *family = tmpl[@"family"];
            NSDictionary *slotFams = tmpl[@"slotFamilies"];
            if (![slotFams isKindOfClass:NSDictionary.class] || !slotFams.count) continue;
            id (^makeFace)(void) = factories[family];
            if (!makeFace) continue;

            @autoreleasepool {
                id face = makeFace();
                if (!face) continue;
                NSDictionary *baseCfg = tmpl[@"configuration"];
                id cfgObj = ((id (*)(id, SEL, id, id, id))objc_msgSend)(
                    call0(NSClassFromString(@"NTKFaceConfiguration"), @"alloc"),
                    NSSelectorFromString(@"initWithJSONDictionary:editModeMapping:forDevice:"),
                    baseCfg, face, device);
                ((void (*)(id, SEL, id))objc_msgSend)(face, NSSelectorFromString(@"applyConfiguration:"), cfgObj);

                NSMutableDictionary *slotKeyMap = NSMutableDictionary.dictionary;
                NSDictionary *descs = call0(face, @"_complicationSlotDescriptors");
                for (NSString *islot in descs) {
                    slotKeyMap[islot] = resolveWireSlotKey(face, islot, probeComp);
                }
                for (NSString *islot in descs) {
                    ((void (*)(id, SEL, id, id))objc_msgSend)(face, NSSelectorFromString(@"setComplication:forSlot:"), nil, islot);
                }

                NSDictionary *defaultFrames = extractAllSlotsViaSnapshotter(face, snapshotter, snapOptions, scale, bounds.size, slotKeyMap);
                fprintf(stderr, "  %s -> %lu slots\n", family.UTF8String, (unsigned long)defaultFrames.count);
                NSMutableDictionary *variants = NSMutableDictionary.dictionary;

                NSDictionary *famLayout = layoutFamilies[family];
                NSMutableSet *layoutFields = [NSMutableSet setWithArray:[famLayout[@"rules"] allKeys] ?: @[]];
                for (NSString *f in @[@"style", @"position", @"detail", @"background"]) {
                    if (tmpl[@"options"][f]) [layoutFields addObject:f];
                }
                for (NSString *field in layoutFields) {
                    NSArray *opts = tmpl[@"options"][field];
                    if (![opts isKindOfClass:NSArray.class] || opts.count <= 1) continue;
                    NSMutableDictionary *perValue = NSMutableDictionary.dictionary;
                    for (NSDictionary *opt in opts) {
                        NSString *val = opt[@"value"];
                        NSMutableDictionary *mutCfg = [baseCfg mutableCopy];
                        NSMutableDictionary *mutCust = [(baseCfg[@"customization"] ?: @{}) mutableCopy];
                        mutCust[field] = val;
                        mutCfg[@"customization"] = mutCust;
                        id f2 = makeFace();
                        id c2 = ((id (*)(id, SEL, id, id, id))objc_msgSend)(
                            call0(NSClassFromString(@"NTKFaceConfiguration"), @"alloc"),
                            NSSelectorFromString(@"initWithJSONDictionary:editModeMapping:forDevice:"),
                            mutCfg, f2, device);
                        ((void (*)(id, SEL, id))objc_msgSend)(f2, NSSelectorFromString(@"applyConfiguration:"), c2);
                        for (NSString *islot in call0(f2, @"_complicationSlotDescriptors")) {
                            ((void (*)(id, SEL, id, id))objc_msgSend)(f2, NSSelectorFromString(@"setComplication:forSlot:"), nil, islot);
                        }
                        NSDictionary *fr = extractAllSlotsViaSnapshotter(f2, snapshotter, snapOptions, scale, bounds.size, slotKeyMap);
                        if (fr.count && ![fr isEqualToDictionary:defaultFrames]) {
                            perValue[val] = fr;
                        }
                    }
                    if (perValue.count) {
                        variants[field] = perValue;
                    }
                }

                if (!defaultFrames.count && variants.count) {
                    // If the initial snapshot finished before layout polling, match the active default option value.
                    for (NSString *field in variants) {
                        NSString *defVal = baseCfg[@"customization"][field];
                        NSDictionary *cand = defVal ? variants[field][defVal] : nil;
                        if (cand.count) { defaultFrames = cand; break; }
                    }
                    if (!defaultFrames.count) {
                        for (NSString *field in variants) {
                            NSDictionary *firstOpt = [variants[field] allValues].firstObject;
                            if (firstOpt.count) { defaultFrames = firstOpt; break; }
                        }
                    }
                    // Drop variant entries that match the resolved defaultFrames.
                    NSMutableDictionary *pruned = NSMutableDictionary.dictionary;
                    for (NSString *field in variants) {
                        NSMutableDictionary *pv = NSMutableDictionary.dictionary;
                        for (NSString *val in variants[field]) {
                            NSDictionary *fr = variants[field][val];
                            if (![fr isEqualToDictionary:defaultFrames]) pv[val] = fr;
                        }
                        if (pv.count) pruned[field] = pv;
                    }
                    variants = pruned;
                }
                NSMutableDictionary *famEntry = [NSMutableDictionary dictionaryWithDictionary:@{
                    @"default": defaultFrames ?: @{},
                }];
                if (variants.count) famEntry[@"variants"] = variants;
                slotFramesByFamily[family] = famEntry;
            }
        }
        fprintf(stderr, "Extracted slot frames for %lu families\n", (unsigned long)slotFramesByFamily.count);

        NSDictionary *meta = @{
            @"version": @1,
            @"width": @(bounds.size.width * scale),
            @"height": @(bounds.size.height * scale),
            @"scale": @(scale),
            @"families": slotFramesByFamily,
        };
        [[NSJSONSerialization dataWithJSONObject:meta options:NSJSONWritingPrettyPrinted | NSJSONWritingSortedKeys error:nil]
            writeToFile:[outDir stringByAppendingPathComponent:@"slot_frames.json"] atomically:YES];
        [[NSJSONSerialization dataWithJSONObject:@{@"version": @1, @"complications": builtinList}
            options:NSJSONWritingPrettyPrinted | NSJSONWritingSortedKeys error:nil]
            writeToFile:[outDir stringByAppendingPathComponent:@"builtin_complications.json"] atomically:YES];
        [[NSJSONSerialization dataWithJSONObject:@{@"version": @1, @"descriptions": descriptions}
            options:NSJSONWritingPrettyPrinted | NSJSONWritingSortedKeys error:nil]
            writeToFile:[outDir stringByAppendingPathComponent:@"face_descriptions.json"] atomically:YES];
    }
    return 0;
}

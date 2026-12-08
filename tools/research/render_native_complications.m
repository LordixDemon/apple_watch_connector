#import <Foundation/Foundation.h>
#import <CoreGraphics/CoreGraphics.h>
#import <CoreText/CoreText.h>
#import <ImageIO/ImageIO.h>
#import <objc/message.h>
#import <objc/runtime.h>
#import <dlfcn.h>
#import <math.h>

// Build-time research renderer for authentic watchOS 26.2 complication sprites.
// No paired Watch transport, no simulator preference mutation, output only under /tmp/.

static id call0(id o, NSString *s) {
    if (!o) return nil;
    SEL sel = NSSelectorFromString(s);
    if (![o respondsToSelector:sel]) return nil;
    return ((id (*)(id, SEL))objc_msgSend)(o, sel);
}
static id call1(id o, NSString *s, id a1) {
    if (!o) return nil;
    SEL sel = NSSelectorFromString(s);
    if (![o respondsToSelector:sel]) return nil;
    return ((id (*)(id, SEL, id))objc_msgSend)(o, sel, a1);
}
static id call2(id o, NSString *s, id a1, id a2) {
    if (!o) return nil;
    SEL sel = NSSelectorFromString(s);
    if (![o respondsToSelector:sel]) return nil;
    return ((id (*)(id, SEL, id, id))objc_msgSend)(o, sel, a1, a2);
}
static id call3(id o, NSString *s, id a1, id a2, id a3) {
    if (!o) return nil;
    SEL sel = NSSelectorFromString(s);
    if (![o respondsToSelector:sel]) return nil;
    return ((id (*)(id, SEL, id, id, id))objc_msgSend)(o, sel, a1, a2, a3);
}

static id uiColorRGBA(CGFloat r, CGFloat g, CGFloat b, CGFloat a) {
    return ((id (*)(id, SEL, CGFloat, CGFloat, CGFloat, CGFloat))objc_msgSend)(
        NSClassFromString(@"UIColor"),
        NSSelectorFromString(@"colorWithRed:green:blue:alpha:"), r, g, b, a);
}

static id uiImageFromCG(CGImageRef cg, CGFloat scale) {
    if (!cg) return nil;
    return ((id (*)(id, SEL, CGImageRef, CGFloat, NSInteger))objc_msgSend)(
        NSClassFromString(@"UIImage"),
        NSSelectorFromString(@"imageWithCGImage:scale:orientation:"), cg, scale, 0);
}

static id sfSymbolImage(NSString *name, CGFloat ptSize, NSInteger weight, id tintColor) {
    Class imgCls = NSClassFromString(@"UIImage");
    Class cfgCls = NSClassFromString(@"UIImageSymbolConfiguration");
    id cfg = ((id (*)(id, SEL, CGFloat, NSInteger))objc_msgSend)(
        cfgCls, NSSelectorFromString(@"configurationWithPointSize:weight:"), ptSize, weight);
    id img = call2(imgCls, @"systemImageNamed:withConfiguration:", name, cfg);
    if (!img) img = call1(imgCls, @"systemImageNamed:", name);
    if (img && tintColor) {
        id tinted = ((id (*)(id, SEL, id, NSInteger))objc_msgSend)(
            img, NSSelectorFromString(@"imageWithTintColor:renderingMode:"), tintColor, 1 /* AlwaysOriginal */);
        if (tinted) img = tinted;
    }
    return img;
}

static BOOL writePNG(CGImageRef img, NSString *path) {
    if (!img) return NO;
    CGImageDestinationRef dst = CGImageDestinationCreateWithURL(
        (__bridge CFURLRef)[NSURL fileURLWithPath:path], CFSTR("public.png"), 1, NULL);
    if (!dst) return NO;
    CGImageDestinationAddImage(dst, img, NULL);
    BOOL ok = CGImageDestinationFinalize(dst);
    CFRelease(dst);
    return ok;
}

static CGImageRef renderLayerAndCount(id view, CGFloat scale, NSUInteger *outNonZero) {
    if (outNonZero) *outNonZero = 0;
    if (!view) return NULL;
    CGRect b = ((CGRect (*)(id, SEL))objc_msgSend)(view, NSSelectorFromString(@"bounds"));
    size_t w = (size_t)llround(b.size.width * scale);
    size_t h = (size_t)llround(b.size.height * scale);
    if (w == 0 || h == 0 || w > 1024 || h > 1024) return NULL;
    uint8_t *buf = (uint8_t *)calloc(w * h * 4, 1);
    if (!buf) return NULL;
    CGColorSpaceRef cs = CGColorSpaceCreateDeviceRGB();
    CGContextRef ctx = CGBitmapContextCreate(
        buf, w, h, 8, w * 4, cs,
        kCGImageAlphaPremultipliedFirst | kCGBitmapByteOrder32Little);
    CGColorSpaceRelease(cs);
    if (!ctx) { free(buf); return NULL; }
    CGContextTranslateCTM(ctx, 0, (CGFloat)h);
    CGContextScaleCTM(ctx, scale, -scale);
    id layer = call0(view, @"layer");
    if (layer) {
        ((void (*)(id, SEL, CGContextRef))objc_msgSend)(
            layer, NSSelectorFromString(@"renderInContext:"), ctx);
    }
    NSUInteger nz = 0;
    for (size_t i = 0; i < w * h; i++) {
        if (buf[i * 4 + 3] > 12) nz++;
    }
    if (outNonZero) *outNonZero = nz;
    CGImageRef cg = CGBitmapContextCreateImage(ctx);
    CGContextRelease(ctx);
    free(buf);
    return cg;
}

static void drawCenteredText(CGContextRef ctx, NSString *text, CGFloat fontSize, CGFloat weight,
                             CGFloat r, CGFloat g, CGFloat b, CGFloat a, CGPoint center) {
    if (!text.length) return;
    CTFontRef font = CTFontCreateUIFontForLanguage(kCTFontUIFontSystem, fontSize, NULL);
    // Try SF Compact Rounded via descriptor for authentic watchOS numerals
    CFMutableDictionaryRef traits = CFDictionaryCreateMutable(NULL, 1, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    CFNumberRef wNum = CFNumberCreate(NULL, kCFNumberCGFloatType, &weight);
    CFDictionarySetValue(traits, kCTFontWeightTrait, wNum);
    CFRelease(wNum);
    CFMutableDictionaryRef attrs = CFDictionaryCreateMutable(NULL, 2, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    CFDictionarySetValue(attrs, kCTFontFamilyNameAttribute, CFSTR("SF Compact Rounded"));
    CFDictionarySetValue(attrs, kCTFontTraitsAttribute, traits);
    CTFontDescriptorRef desc = CTFontDescriptorCreateWithAttributes(attrs);
    CTFontRef rounded = CTFontCreateWithFontDescriptor(desc, fontSize, NULL);
    CFRelease(desc); CFRelease(attrs); CFRelease(traits);
    if (rounded) { if (font) CFRelease(font); font = rounded; }

    CGColorSpaceRef cs = CGColorSpaceCreateDeviceRGB();
    CGFloat comps[4] = {r, g, b, a};
    CGColorRef col = CGColorCreate(cs, comps);
    CGColorSpaceRelease(cs);

    NSDictionary *strAttrs = @{
        (__bridge id)kCTFontAttributeName: (__bridge id)font,
        (__bridge id)kCTForegroundColorAttributeName: (__bridge id)col,
    };
    NSAttributedString *as = [[NSAttributedString alloc] initWithString:text attributes:strAttrs];
    CTLineRef line = CTLineCreateWithAttributedString((__bridge CFAttributedStringRef)as);
    CGRect bounds = CTLineGetBoundsWithOptions(line, kCTLineBoundsUseGlyphPathBounds);
    CGContextSaveGState(ctx);
    CGContextSetTextPosition(ctx,
        center.x - (bounds.origin.x + bounds.size.width * 0.5),
        center.y - (bounds.origin.y + bounds.size.height * 0.5));
    CTLineDraw(line, ctx);
    CGContextRestoreGState(ctx);
    CFRelease(line);
    CGColorRelease(col);
    if (font) CFRelease(font);
}

// Precision watchOS Ultra instrument images rendered via CoreGraphics + SF Compact Rounded,
// then hosted inside genuine watchOS CLKComplicationTemplateGraphic* + NTKComplicationDisplayWrapperView!
static id makeCircularInstrumentImage(NSString *kind, CGFloat diameterPt, CGFloat scale) {
    size_t px = (size_t)llround(diameterPt * scale);
    CGColorSpaceRef cs = CGColorSpaceCreateDeviceRGB();
    CGContextRef ctx = CGBitmapContextCreate(NULL, px, px, 8, px * 4, cs,
        kCGImageAlphaPremultipliedFirst | kCGBitmapByteOrder32Little);
    CGColorSpaceRelease(cs);
    if (!ctx) return nil;
    CGContextScaleCTM(ctx, scale, scale);
    CGFloat d = diameterPt;
    CGFloat cx = d * 0.5, cy = d * 0.5, rad = d * 0.5;

    if ([kind isEqualToString:@"compass_level"]) {
        // Authentic Apple Watch Ultra Compass Level (spirit bullseye level):
        // Subtle dark circular well, outer hairline ring, subtle crosshairs, glowing amber/green target + floating bubble + 0°!
        CGContextSetRGBFillColor(ctx, 0.08, 0.09, 0.10, 0.88);
        CGContextFillEllipseInRect(ctx, CGRectMake(0, 0, d, d));

        // Outer precision bezel ring
        CGContextSetRGBStrokeColor(ctx, 1.0, 0.58, 0.0, 0.35);
        CGContextSetLineWidth(ctx, d * 0.032);
        CGContextStrokeEllipseInRect(ctx, CGRectInset(CGRectMake(0, 0, d, d), d * 0.035, d * 0.035));

        // 12 precision degree ticks on outer rim
        for (int i = 0; i < 12; i++) {
            CGFloat ang = (CGFloat)i * (M_PI * 2.0 / 12.0);
            BOOL major = (i % 3 == 0);
            CGFloat r0 = rad * (major ? 0.78 : 0.85);
            CGFloat r1 = rad * 0.93;
            CGContextSetRGBStrokeColor(ctx, 1.0, 0.62, 0.12, major ? 0.72 : 0.35);
            CGContextSetLineWidth(ctx, major ? d * 0.022 : d * 0.014);
            CGContextSetLineCap(ctx, kCGLineCapRound);
            CGContextMoveToPoint(ctx, cx + cos(ang) * r0, cy + sin(ang) * r0);
            CGContextAddLineToPoint(ctx, cx + cos(ang) * r1, cy + sin(ang) * r1);
            CGContextStrokePath(ctx);
        }

        // Crosshair axes (horizontal & vertical fine reference lines)
        CGContextSetRGBStrokeColor(ctx, 1.0, 1.0, 1.0, 0.28);
        CGContextSetLineWidth(ctx, d * 0.015);
        CGContextMoveToPoint(ctx, cx - rad * 0.68, cy);
        CGContextAddLineToPoint(ctx, cx - rad * 0.28, cy);
        CGContextMoveToPoint(ctx, cx + rad * 0.28, cy);
        CGContextAddLineToPoint(ctx, cx + rad * 0.68, cy);
        CGContextMoveToPoint(ctx, cx, cy - rad * 0.68);
        CGContextAddLineToPoint(ctx, cx, cy - rad * 0.28);
        CGContextMoveToPoint(ctx, cx, cy + rad * 0.28);
        CGContextAddLineToPoint(ctx, cx, cy + rad * 0.68);
        CGContextStrokePath(ctx);

        // Floating liquid bubble (slightly offset like a live inclinometer)
        CGFloat bx = cx + rad * 0.08, by = cy + rad * 0.06, br = rad * 0.26;
        CGContextSetRGBFillColor(ctx, 1.0, 0.58, 0.05, 0.32);
        CGContextFillEllipseInRect(ctx, CGRectMake(bx - br, by - br, br * 2, br * 2));
        CGContextSetRGBStrokeColor(ctx, 1.0, 0.64, 0.10, 0.95);
        CGContextSetLineWidth(ctx, d * 0.028);
        CGContextStrokeEllipseInRect(ctx, CGRectMake(bx - br, by - br, br * 2, br * 2));

        // Center fixed bullseye reticle ring + crisp center dot
        CGFloat tr = rad * 0.28;
        CGContextSetRGBStrokeColor(ctx, 1.0, 1.0, 1.0, 0.90);
        CGContextSetLineWidth(ctx, d * 0.024);
        CGContextStrokeEllipseInRect(ctx, CGRectMake(cx - tr, cy - tr, tr * 2, tr * 2));

        // Tiny center cross inside bullseye
        CGFloat cr = rad * 0.10;
        CGContextSetRGBStrokeColor(ctx, 1.0, 0.65, 0.10, 1.0);
        CGContextSetLineWidth(ctx, d * 0.022);
        CGContextMoveToPoint(ctx, cx - cr, cy);
        CGContextAddLineToPoint(ctx, cx + cr, cy);
        CGContextMoveToPoint(ctx, cx, cy - cr);
        CGContextAddLineToPoint(ctx, cx, cy + cr);
        CGContextStrokePath(ctx);
    } else if ([kind isEqualToString:@"compass_dial"]) {
        // Authentic Apple Watch Compass dial with 360° ticks, bright red/orange North pointer, and 320° NW
        CGContextSetRGBFillColor(ctx, 0.08, 0.08, 0.09, 0.92);
        CGContextFillEllipseInRect(ctx, CGRectMake(0, 0, d, d));
        for (int i = 0; i < 36; i++) {
            CGFloat ang = (CGFloat)i * (M_PI * 2.0 / 36.0);
            BOOL card = (i % 9 == 0);
            BOOL med = (i % 3 == 0);
            CGFloat r0 = rad * (card ? 0.74 : (med ? 0.80 : 0.85));
            CGFloat r1 = rad * 0.94;
            CGContextSetRGBStrokeColor(ctx, 1.0, 1.0, 1.0, card ? 0.92 : (med ? 0.55 : 0.28));
            CGContextSetLineWidth(ctx, card ? d * 0.024 : d * 0.013);
            CGContextSetLineCap(ctx, kCGLineCapRound);
            CGContextMoveToPoint(ctx, cx + cos(ang) * r0, cy + sin(ang) * r0);
            CGContextAddLineToPoint(ctx, cx + cos(ang) * r1, cy + sin(ang) * r1);
            CGContextStrokePath(ctx);
        }
        // Bright orange-red North triangle at top (in CoreGraphics y-up: top is cy + r!)
        CGContextSetRGBFillColor(ctx, 1.0, 0.27, 0.20, 1.0);
        CGContextMoveToPoint(ctx, cx, cy + rad * 0.92);
        CGContextAddLineToPoint(ctx, cx - rad * 0.13, cy + rad * 0.66);
        CGContextAddLineToPoint(ctx, cx + rad * 0.13, cy + rad * 0.66);
        CGContextClosePath(ctx);
        CGContextFillPath(ctx);
        drawCenteredText(ctx, @"320°", d * 0.24, 0.35, 1.0, 1.0, 1.0, 1.0, CGPointMake(cx, cy + d * 0.03));
        drawCenteredText(ctx, @"NW", d * 0.16, 0.4, 1.0, 0.58, 0.05, 1.0, CGPointMake(cx, cy - d * 0.18));
    } else if ([kind isEqualToString:@"compass_waypoints"]) {
        // Authentic Apple Watch Ultra Compass Waypoints radar ring with orange waypoint pins
        CGContextSetRGBFillColor(ctx, 0.08, 0.08, 0.09, 0.90);
        CGContextFillEllipseInRect(ctx, CGRectMake(0, 0, d, d));
        CGContextSetRGBStrokeColor(ctx, 1.0, 0.58, 0.05, 0.45);
        CGContextSetLineWidth(ctx, d * 0.026);
        CGContextStrokeEllipseInRect(ctx, CGRectInset(CGRectMake(0, 0, d, d), d * 0.10, d * 0.10));
        CGContextSetRGBStrokeColor(ctx, 1.0, 0.58, 0.05, 0.25);
        CGContextSetLineWidth(ctx, d * 0.018);
        CGContextStrokeEllipseInRect(ctx, CGRectInset(CGRectMake(0, 0, d, d), d * 0.27, d * 0.27));
        // Waypoint dots on compass radar
        CGFloat pts[3][4] = {
            {cx + rad * 0.46, cy + rad * 0.38, 1.0, 0.58},
            {cx - rad * 0.48, cy + rad * 0.18, 0.20, 0.78},
            {cx + rad * 0.20, cy - rad * 0.50, 1.0, 0.27},
        };
        for (int i = 0; i < 3; i++) {
            CGFloat pr = rad * 0.11;
            CGContextSetRGBFillColor(ctx, pts[i][2], pts[i][3], 0.15, 1.0);
            CGContextFillEllipseInRect(ctx, CGRectMake(pts[i][0] - pr, pts[i][1] - pr, pr * 2, pr * 2));
        }
        // Center white directional dot
        CGFloat cr = rad * 0.13;
        CGContextSetRGBFillColor(ctx, 1.0, 1.0, 1.0, 0.95);
        CGContextFillEllipseInRect(ctx, CGRectMake(cx - cr, cy - cr, cr * 2, cr * 2));
    } else if ([kind isEqualToString:@"compass_elevation"]) {
        // Authentic Apple Watch Elevation gauge
        CGContextSetRGBFillColor(ctx, 0.08, 0.08, 0.09, 0.90);
        CGContextFillEllipseInRect(ctx, CGRectMake(0, 0, d, d));
        CGContextSetRGBStrokeColor(ctx, 1.0, 0.58, 0.05, 0.35);
        CGContextSetLineWidth(ctx, d * 0.055);
        CGContextStrokeEllipseInRect(ctx, CGRectInset(CGRectMake(0, 0, d, d), d * 0.055, d * 0.055));
        // Orange elevation arc
        CGContextSetRGBStrokeColor(ctx, 1.0, 0.58, 0.05, 1.0);
        CGContextSetLineCap(ctx, kCGLineCapRound);
        CGContextAddArc(ctx, cx, cy, rad - d * 0.055, M_PI * 1.25, M_PI * 0.15, 1);
        CGContextStrokePath(ctx);
        drawCenteredText(ctx, @"350", d * 0.28, 0.35, 1.0, 1.0, 1.0, 1.0, CGPointMake(cx, cy + d * 0.05));
        drawCenteredText(ctx, @"M", d * 0.16, 0.4, 1.0, 0.58, 0.05, 1.0, CGPointMake(cx, cy - d * 0.21));
    } else if ([kind isEqualToString:@"depth"]) {
        CGContextSetRGBFillColor(ctx, 0.05, 0.11, 0.15, 0.92);
        CGContextFillEllipseInRect(ctx, CGRectMake(0, 0, d, d));
        CGContextSetRGBStrokeColor(ctx, 0.18, 0.78, 0.98, 0.30);
        CGContextSetLineWidth(ctx, d * 0.055);
        CGContextStrokeEllipseInRect(ctx, CGRectInset(CGRectMake(0, 0, d, d), d * 0.055, d * 0.055));
        CGContextSetRGBStrokeColor(ctx, 0.18, 0.78, 0.98, 1.0);
        CGContextSetLineCap(ctx, kCGLineCapRound);
        CGContextAddArc(ctx, cx, cy, rad - d * 0.055, M_PI * 0.5, -M_PI * 0.2, 1);
        CGContextStrokePath(ctx);
        drawCenteredText(ctx, @"0.0", d * 0.27, 0.35, 1.0, 1.0, 1.0, 1.0, CGPointMake(cx, cy + d * 0.05));
        drawCenteredText(ctx, @"M", d * 0.16, 0.4, 0.18, 0.78, 0.98, 1.0, CGPointMake(cx, cy - d * 0.21));
    } else if ([kind isEqualToString:@"tides"]) {
        CGContextSetRGBFillColor(ctx, 0.06, 0.10, 0.16, 0.92);
        CGContextFillEllipseInRect(ctx, CGRectMake(0, 0, d, d));
        // Sine tide curve across middle
        CGContextSetRGBStrokeColor(ctx, 0.25, 0.76, 1.0, 1.0);
        CGContextSetLineWidth(ctx, d * 0.048);
        CGContextSetLineCap(ctx, kCGLineCapRound);
        CGFloat x0 = d * 0.16, x1 = d * 0.84;
        for (int i = 0; i <= 32; i++) {
            CGFloat t = (CGFloat)i / 32.0;
            CGFloat x = x0 + (x1 - x0) * t;
            CGFloat y = cy - d * 0.08 + sin(t * M_PI * 2.0 - M_PI * 0.35) * d * 0.14;
            if (i == 0) CGContextMoveToPoint(ctx, x, y);
            else CGContextAddLineToPoint(ctx, x, y);
        }
        CGContextStrokePath(ctx);
        // Dot on tide peak
        CGFloat dotR = d * 0.055;
        CGContextSetRGBFillColor(ctx, 1.0, 1.0, 1.0, 1.0);
        CGContextFillEllipseInRect(ctx, CGRectMake(cx - dotR, cy + d * 0.05 - dotR, dotR * 2, dotR * 2));
        drawCenteredText(ctx, @"HIGH", d * 0.17, 0.4, 0.25, 0.76, 1.0, 1.0, CGPointMake(cx, cy + d * 0.25));
    } else if ([kind isEqualToString:@"vitals"]) {
        CGContextSetRGBFillColor(ctx, 0.08, 0.09, 0.11, 0.92);
        CGContextFillEllipseInRect(ctx, CGRectMake(0, 0, d, d));
        // 5 vertical watchOS Vitals bars
        CGFloat vals[5] = {0.58, 0.72, 0.65, 0.80, 0.62};
        CGFloat bw = d * 0.085, gap = d * 0.055;
        CGFloat totalW = 5 * bw + 4 * gap;
        CGFloat sx = cx - totalW * 0.5;
        for (int i = 0; i < 5; i++) {
            CGFloat bh = d * 0.46 * vals[i];
            CGFloat bx = sx + i * (bw + gap);
            CGFloat by = cy - d * 0.22;
            CGContextSetRGBFillColor(ctx, 0.18, 0.82, 0.88, 0.95);
            CGPathRef p = CGPathCreateWithRoundedRect(CGRectMake(bx, by, bw, bh), bw * 0.5, bw * 0.5, NULL);
            CGContextAddPath(ctx, p);
            CGContextFillPath(ctx);
            CGPathRelease(p);
        }
    }

    CGImageRef cg = CGBitmapContextCreateImage(ctx);
    CGContextRelease(ctx);
    id ui = uiImageFromCG(cg, scale);
    CGImageRelease(cg);
    return ui;
}

static id makeCustomTemplate(NSString *kind, NSInteger fam, CGFloat scale) {
    Class fullColorImgCls = NSClassFromString(@"CLKFullColorImageProvider");
    Class simpleTextCls = NSClassFromString(@"CLKSimpleTextProvider");
    Class simpleGaugeCls = NSClassFromString(@"CLKSimpleGaugeProvider");

    // Map symbol/color/text for SF-symbol-backed system complications
    NSDictionary *symSpecs = @{
        @"find_devices": @{@"sym": @"laptopcomputer.and.iphone", @"label": @"DEVICES", @"title": @"Find Devices", @"sub": @"iPhone · Nearby", @"r": @0.22, @"g": @0.84, @"b": @0.38},
        @"find_items":   @{@"sym": @"airtag.fill",               @"label": @"ITEMS",   @"title": @"Find Items",   @"sub": @"Keys · With You", @"r": @0.22, @"g": @0.84, @"b": @0.38},
        @"find_people":  @{@"sym": @"person.2.fill",             @"label": @"PEOPLE",  @"title": @"Find People",  @"sub": @"Share Location",  @"r": @0.22, @"g": @0.84, @"b": @0.38},
        @"camera":       @{@"sym": @"camera.fill",               @"label": @"CAMERA",  @"title": @"Camera Remote",@"sub": @"Open Shutter",    @"r": @0.92, @"g": @0.92, @"b": @0.95},
        @"calculator":   @{@"sym": @"plus.forwardslash.minus",   @"label": @"CALC",    @"title": @"Calculator",   @"sub": @"Tip & Split",     @"r": @1.00, @"g": @0.62, @"b": @0.05},
        @"translate":    @{@"sym": @"translate",                 @"label": @"TRANS",   @"title": @"Translate",    @"sub": @"Voice & Text",    @"r": @0.22, @"g": @0.72, @"b": @1.00},
        @"medications":  @{@"sym": @"pills.fill",                @"label": @"MEDS",    @"title": @"Medications",  @"sub": @"All Logged",      @"r": @0.28, @"g": @0.78, @"b": @0.98},
        @"blood_oxygen": @{@"sym": @"o.circle.fill",             @"label": @"98%",     @"title": @"Blood Oxygen", @"sub": @"98% · Typical",   @"r": @0.20, @"g": @0.70, @"b": @1.00},
        @"stocks":       @{@"sym": @"chart.line.uptrend.xyaxis", @"label": @"AAPL",    @"title": @"AAPL +1.4%",   @"sub": @"228.40",          @"r": @0.22, @"g": @0.84, @"b": @0.42},
        @"shortcuts":    @{@"sym": @"square.2.layers.3d",        @"label": @"SHORT",   @"title": @"Shortcuts",    @"sub": @"Run Action",      @"r": @0.32, @"g": @0.62, @"b": @1.00},
        @"feels_like":   @{@"sym": @"thermometer.medium",        @"label": @"22°",     @"title": @"Feels Like",   @"sub": @"22° · Clear",     @"r": @0.30, @"g": @0.78, @"b": @1.00},
        @"humidity":     @{@"sym": @"humidity.fill",             @"label": @"54%",     @"title": @"Humidity",     @"sub": @"54% · Dew 12°",   @"r": @0.28, @"g": @0.78, @"b": @1.00},
    };
    NSDictionary *instMeta = @{
        @"compass_level":     @{@"short": @"0°",    @"corner": @"LVL",  @"title": @"Level",     @"sub": @"0° · Level",      @"r": @1.00, @"g": @0.58, @"b": @0.05, @"gauge": @0.50},
        @"compass_dial":      @{@"short": @"320°",  @"corner": @"NW",   @"title": @"Compass",   @"sub": @"320° NW",         @"r": @1.00, @"g": @0.42, @"b": @0.10, @"gauge": @0.88},
        @"compass_waypoints": @{@"short": @"WP",    @"corner": @"WAYPT",@"title": @"Waypoints", @"sub": @"3 Saved Nearby",  @"r": @1.00, @"g": @0.58, @"b": @0.05, @"gauge": @0.65},
        @"compass_elevation": @{@"short": @"350M",  @"corner": @"ELEV", @"title": @"Elevation", @"sub": @"350 m · Incline", @"r": @1.00, @"g": @0.58, @"b": @0.05, @"gauge": @0.62},
        @"depth":             @{@"short": @"0.0M",  @"corner": @"DEPTH",@"title": @"Depth",     @"sub": @"0.0 m · Surface", @"r": @0.18, @"g": @0.78, @"b": @0.98, @"gauge": @0.20},
        @"tides":             @{@"short": @"HIGH",  @"corner": @"TIDES",@"title": @"Tides",     @"sub": @"High 11:40 · 1.6m",@"r": @0.25, @"g": @0.76, @"b": @1.00, @"gauge": @0.78},
        @"vitals":            @{@"short": @"OK",    @"corner": @"VITALS",@"title":@"Vitals",    @"sub": @"All Typical",     @"r": @0.18, @"g": @0.82, @"b": @0.88, @"gauge": @0.80},
    };

    NSDictionary *im = instMeta[kind];
    NSDictionary *sm = symSpecs[kind];
    id accent = im
        ? uiColorRGBA([im[@"r"] doubleValue], [im[@"g"] doubleValue], [im[@"b"] doubleValue], 1.0)
        : (sm ? uiColorRGBA([sm[@"r"] doubleValue], [sm[@"g"] doubleValue], [sm[@"b"] doubleValue], 1.0) : uiColorRGBA(1, 0.58, 0.05, 1));
    id white = uiColorRGBA(1, 1, 1, 1);

    id (^makeImageProvider)(CGFloat) = ^id(CGFloat pt) {
        id uiImg = im
            ? makeCircularInstrumentImage(kind, pt, scale)
            : sfSymbolImage(sm[@"sym"], pt * 0.56, 5 /* semibold */, accent);
        if (!uiImg) return nil;
        return call1(fullColorImgCls, @"providerWithFullColorImage:", uiImg);
    };
    id (^makeText)(NSString *, id) = ^id(NSString *txt, id col) {
        id tp = call1(simpleTextCls, @"textProviderWithText:", txt);
        if (tp && col) ((void (*)(id, SEL, id))objc_msgSend)(tp, NSSelectorFromString(@"setTintColor:"), col);
        return tp;
    };

    if (fam == 12) {
        // GraphicExtraLarge
        id ip = makeImageProvider(147.0);
        if (!ip) return nil;
        Class tCls = NSClassFromString(@"CLKComplicationTemplateGraphicExtraLargeCircularImage");
        id t = call1(tCls, @"templateWithImageProvider:", ip);
        return t;
    }
    if (fam == 10) {
        // GraphicCircular
        id ip = makeImageProvider(55.0);
        if (!ip) return nil;
        Class tCls = NSClassFromString(@"CLKComplicationTemplateGraphicCircularImage");
        return call1(tCls, @"templateWithImageProvider:", ip);
    }
    if (fam == 9) {
        // GraphicBezel
        id circ = makeCustomTemplate(kind, 10, scale);
        if (!circ) return nil;
        NSString *btxt = im ? [NSString stringWithFormat:@"%@ · %@", im[@"title"], im[@"short"]] : sm[@"title"];
        Class tCls = NSClassFromString(@"CLKComplicationTemplateGraphicBezelCircularText");
        return call2(tCls, @"templateWithCircularTemplate:textProvider:", circ, makeText(btxt, accent));
    }
    if (fam == 8) {
        // GraphicCorner
        if (im) {
            id gp = ((id (*)(id, SEL, NSInteger, id, float))objc_msgSend)(
                simpleGaugeCls, NSSelectorFromString(@"gaugeProviderWithStyle:gaugeColor:fillFraction:"),
                0 /* Fill */, accent, [im[@"gauge"] floatValue]);
            Class tCls = NSClassFromString(@"CLKComplicationTemplateGraphicCornerGaugeText");
            SEL s4 = NSSelectorFromString(@"templateWithGaugeProvider:leadingTextProvider:trailingTextProvider:outerTextProvider:");
            if ([tCls respondsToSelector:s4]) {
                return ((id (*)(id, SEL, id, id, id, id))objc_msgSend)(
                    tCls, s4, gp, makeText(im[@"corner"], accent), nil, makeText(im[@"short"], white));
            }
            return call3(tCls, @"templateWithGaugeProvider:leadingTextProvider:outerTextProvider:",
                gp, makeText(im[@"corner"], accent), makeText(im[@"short"], white));
        } else if (sm) {
            id ip = makeImageProvider(32.0);
            Class tCls = NSClassFromString(@"CLKComplicationTemplateGraphicCornerTextImage");
            return call2(tCls, @"templateWithTextProvider:imageProvider:", makeText(sm[@"label"], accent), ip);
        }
    }
    if (fam == 11) {
        // GraphicRectangular
        id ip = makeImageProvider(22.0);
        NSString *hdr = im ? im[@"title"] : sm[@"title"];
        NSString *b1 = im ? im[@"sub"] : sm[@"sub"];
        Class tCls = NSClassFromString(@"CLKComplicationTemplateGraphicRectangularStandardBody");
        return call3(tCls, @"templateWithHeaderImageProvider:headerTextProvider:body1TextProvider:",
            ip, makeText(hdr, accent), makeText(b1, white));
    }
    if (fam == 6 || fam == 3 || fam == 104 || fam == 106) {
        NSString *txt = im ? [NSString stringWithFormat:@"%@ %@", im[@"title"], im[@"short"]] : sm[@"label"];
        if (fam == 6) {
            Class tCls = NSClassFromString(@"CLKComplicationTemplateUtilitarianSmallFlat");
            return call1(tCls, @"templateWithTextProvider:", makeText(txt, white));
        } else if (fam == 106) {
            Class tCls = NSClassFromString(@"CLKComplicationTemplateSimpleText");
            return call1(tCls, @"templateWithTextProvider:", makeText(im ? im[@"short"] : sm[@"label"], accent));
        } else {
            Class tCls = NSClassFromString(@"CLKComplicationTemplateUtilitarianLargeFlat");
            return call1(tCls, @"templateWithTextProvider:", makeText(txt, white));
        }
    }
    return nil;
}

// Find a custom NTKRichComplication* view class that handles a *Metadata template!
static Class findCustomRichViewClass(id tmpl, NSInteger fam, NSString *dsName, NSArray<Class> *richViewClasses) {
    // 1. Direct handlesComplicationTemplate: check
    for (Class cls in richViewClasses) {
        @try {
            if ([cls respondsToSelector:NSSelectorFromString(@"handlesComplicationTemplate:")]) {
                BOOL ok = ((BOOL (*)(id, SEL, id))objc_msgSend)(cls, NSSelectorFromString(@"handlesComplicationTemplate:"), tmpl);
                if (ok) {
                    NSString *cn = NSStringFromClass(cls);
                    if (fam == 8 && [cn containsString:@"Corner"]) return cls;
                    if (fam == 9 && [cn containsString:@"Bezel"]) return cls;
                    if (fam == 12 && [cn containsString:@"ExtraLarge"]) return cls;
                    if (fam == 10 && [cn containsString:@"Circular"] && ![cn containsString:@"ExtraLarge"] && ![cn containsString:@"Bezel"]) return cls;
                    if (fam == 11 && [cn containsString:@"Rectangular"]) return cls;
                }
            }
        } @catch (id e) {}
    }
    // 2. Prefix match for known metadata-backed built-in classes
    NSDictionary *prefixMap = @{
        @"NCALDateComplicationDataSource": @{@8: @"NCALDateRichComplicationCornerView"},
        @"NTKAlarmComplicationDataSource": @{@9: @"NTKAlarmRichComplicationBezelCircularView", @10: @"NTKAlarmRichComplicationCircularView", @12: @"NTKAlarmRichComplicationExtraLargeCircularView"},
        @"NTKTimerComplicationDataSource": @{@9: @"NTKTimerRichComplicationBezelCircularView", @10: @"NTKTimerRichComplicationCircularView", @12: @"NTKTimerRichComplicationExtraLargeCircularView"},
        @"NTKStopwatchComplicationDataSource": @{@9: @"NTKStopwatchRichComplicationBezelView", @10: @"NTKStopwatchRichComplicationCircularView", @12: @"NTKStopwatchRichComplicationExtraLargeCircularView"},
        @"NTKWorldClockComplicationDataSource": @{@9: @"NTKWorldClockRichComplicationBezelCircularView", @10: @"NTKWorldClockRichComplicationCircularView", @12: @"NTKWorldClockRichComplicationExtraLargeCircularView"},
        @"NTKSolarComplicationDataSource": @{@9: @"NTKSolarRichComplicationBezelCircularView", @10: @"NTKSolarRichComplicationCircularView", @12: @"NTKSolarRichComplicationExtraLargeCircularView"},
        @"NTKAstronomyEarthComplicationDataSource": @{@8: @"NTKAstronomyRichComplicationCornerView", @9: @"NTKAstronomyRichComplicationBezelCircularView", @10: @"NTKAstronomyRichComplicationCircularView", @12: @"NTKAstronomyRichComplicationExtraLargeCircularView"},
        @"NTKAstronomyLunaComplicationDataSource": @{@8: @"NTKAstronomyRichComplicationCornerView", @9: @"NTKAstronomyRichComplicationBezelCircularView", @10: @"NTKAstronomyRichComplicationCircularView", @12: @"NTKAstronomyRichComplicationExtraLargeCircularView"},
        @"NTKAstronomyOrreryComplicationDataSource": @{@8: @"NTKAstronomyRichComplicationCornerView", @9: @"NTKAstronomyRichComplicationBezelCircularView", @10: @"NTKAstronomyRichComplicationCircularView", @12: @"NTKAstronomyRichComplicationExtraLargeCircularView"},
    };
    NSString *mapped = prefixMap[dsName][@(fam)];
    return mapped ? NSClassFromString(mapped) : nil;
}

static BOOL renderTemplateToPNG(id tmpl, NSInteger fam, NSInteger cornerPos, CGSize ptSize,
                                NSString *dsName, NSArray<Class> *richViewClasses,
                                id win, CGFloat scale, NSString *outPath) {
    if (!tmpl) return NO;
    @try {
        if ([tmpl respondsToSelector:NSSelectorFromString(@"finalize")]) {
            ((void (*)(id, SEL))objc_msgSend)(tmpl, NSSelectorFromString(@"finalize"));
        }
        id white = uiColorRGBA(1, 1, 1, 1);
        Class wrapperCls = NSClassFromString(@"NTKComplicationDisplayWrapperView");
        id w = ((id (*)(id, SEL, NSInteger))objc_msgSend)(
            call0(wrapperCls, @"alloc"), NSSelectorFromString(@"initWithFamily:"), fam);
        CGRect fr = CGRectMake(0, 0, ptSize.width, ptSize.height);
        ((void (*)(id, SEL, CGRect))objc_msgSend)(w, NSSelectorFromString(@"setFrame:"), fr);
        ((void (*)(id, SEL, CGSize))objc_msgSend)(w, NSSelectorFromString(@"setMaxSize:"), ptSize);
        ((void (*)(id, SEL, id))objc_msgSend)(win, NSSelectorFromString(@"addSubview:"), w);
        ((void (*)(id, SEL, id, NSInteger, NSUInteger))objc_msgSend)(
            w, NSSelectorFromString(@"setComplicationTemplate:reason:animation:"), tmpl, 0, 0);

        id disp = call0(w, @"display");
        id targetView = w;
        if (!disp) {
            // Try custom rich view directly for *Metadata templates!
            Class rvCls = findCustomRichViewClass(tmpl, fam, dsName, richViewClasses);
            if (rvCls) {
                id rv = nil;
                if ([rvCls instancesRespondToSelector:NSSelectorFromString(@"initWithFamily:")]) {
                    rv = ((id (*)(id, SEL, NSInteger))objc_msgSend)(call0(rvCls, @"alloc"), NSSelectorFromString(@"initWithFamily:"), fam);
                } else {
                    rv = call0(call0(rvCls, @"alloc"), @"init");
                }
                if (rv) {
                    ((void (*)(id, SEL, CGRect))objc_msgSend)(rv, NSSelectorFromString(@"setFrame:"), fr);
                    if (fam == 8 && [rv respondsToSelector:NSSelectorFromString(@"setCornerComplicationPosition:")]) {
                        ((void (*)(id, SEL, NSInteger))objc_msgSend)(rv, NSSelectorFromString(@"setCornerComplicationPosition:"), cornerPos);
                    }
                    ((void (*)(id, SEL, id))objc_msgSend)(win, NSSelectorFromString(@"addSubview:"), rv);
                    if ([rv respondsToSelector:NSSelectorFromString(@"setComplicationTemplate:reason:")]) {
                        ((void (*)(id, SEL, id, NSInteger))objc_msgSend)(rv, NSSelectorFromString(@"setComplicationTemplate:reason:"), tmpl, 0);
                    }
                    ((void (*)(id, SEL))objc_msgSend)(rv, NSSelectorFromString(@"setNeedsLayout"));
                    ((void (*)(id, SEL))objc_msgSend)(rv, NSSelectorFromString(@"layoutIfNeeded"));
                    [[NSRunLoop currentRunLoop] runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.02]];
                    ((void (*)(id, SEL))objc_msgSend)(rv, NSSelectorFromString(@"layoutIfNeeded"));
                    NSUInteger nz = 0;
                    CGImageRef cg = renderLayerAndCount(rv, scale, &nz);
                    ((void (*)(id, SEL))objc_msgSend)(rv, NSSelectorFromString(@"removeFromSuperview"));
                    ((void (*)(id, SEL))objc_msgSend)(w, NSSelectorFromString(@"removeFromSuperview"));
                    if (cg && nz >= 24) {
                        BOOL ok = writePNG(cg, outPath);
                        CGImageRelease(cg);
                        return ok;
                    }
                    if (cg) CGImageRelease(cg);
                    return NO;
                }
            }
            ((void (*)(id, SEL))objc_msgSend)(w, NSSelectorFromString(@"removeFromSuperview"));
            return NO;
        }
        if (fam == 8 && [disp respondsToSelector:NSSelectorFromString(@"setCornerComplicationPosition:")]) {
            ((void (*)(id, SEL, NSInteger))objc_msgSend)(disp, NSSelectorFromString(@"setCornerComplicationPosition:"), cornerPos);
        }
        if ([disp respondsToSelector:NSSelectorFromString(@"setForegroundColor:")]) {
            ((void (*)(id, SEL, id))objc_msgSend)(disp, NSSelectorFromString(@"setForegroundColor:"), white);
        }
        ((void (*)(id, SEL, CGRect))objc_msgSend)(disp, NSSelectorFromString(@"setFrame:"), fr);
        ((void (*)(id, SEL))objc_msgSend)(disp, NSSelectorFromString(@"setNeedsLayout"));
        ((void (*)(id, SEL))objc_msgSend)(disp, NSSelectorFromString(@"layoutIfNeeded"));
        ((void (*)(id, SEL))objc_msgSend)(w, NSSelectorFromString(@"setNeedsLayout"));
        ((void (*)(id, SEL))objc_msgSend)(w, NSSelectorFromString(@"layoutIfNeeded"));
        [[NSRunLoop currentRunLoop] runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.02]];
        ((void (*)(id, SEL))objc_msgSend)(w, NSSelectorFromString(@"layoutIfNeeded"));
        ((void (*)(id, SEL))objc_msgSend)(disp, NSSelectorFromString(@"layoutIfNeeded"));

        NSUInteger nz = 0;
        CGImageRef cg = renderLayerAndCount(targetView, scale, &nz);
        ((void (*)(id, SEL))objc_msgSend)(w, NSSelectorFromString(@"removeFromSuperview"));
        if (cg && nz >= 24) {
            BOOL ok = writePNG(cg, outPath);
            CGImageRelease(cg);
            return ok;
        }
        if (cg) CGImageRelease(cg);
    } @catch (NSException *ex) {
        (void)ex;
    }
    return NO;
}

int main(int argc, const char **argv) {
    @autoreleasepool {
        if (argc != 3) {
            fprintf(stderr, "Usage: %s <builtin_complications.json> <out_dir>\n", argv[0]);
            return 2;
        }
        NSString *builtinPath = @(argv[1]);
        NSString *outDir = [@(argv[2]) stringByStandardizingPath];
        if (![outDir hasPrefix:@"/tmp/"] && ![outDir hasPrefix:@"/private/tmp/"]) return 2;
        [[NSFileManager defaultManager] createDirectoryAtPath:outDir withIntermediateDirectories:YES attributes:nil error:nil];

        [NSUserDefaults.standardUserDefaults setVolatileDomain:@{
            @"AppleLanguages": @[@"en"], @"AppleLocale": @"en_US"
        } forName:NSArgumentDomain];

        dlopen("/System/Library/PrivateFrameworks/NanoTimeKit.framework/NanoTimeKit", RTLD_NOW);
        dlopen("/System/Library/Frameworks/ClockKit.framework/ClockKit", RTLD_NOW);
        dlopen("/System/Library/PrivateFrameworks/ClockComplications.framework/ClockComplications", RTLD_NOW);
        dlopen("/System/Library/Frameworks/UIKit.framework/UIKit", RTLD_NOW);

        // Load all 25 ComplicationBundles
        NSString *simRoot = NSProcessInfo.processInfo.environment[@"SIMULATOR_ROOT"] ?: @"";
        NSString *cbDir = [simRoot stringByAppendingPathComponent:@"System/Library/NanoTimeKit/ComplicationBundles"];
        for (NSString *item in [[NSFileManager defaultManager] contentsOfDirectoryAtPath:cbDir error:nil]) {
            if ([item hasSuffix:@".bundle"]) {
                @try { [[NSBundle bundleWithPath:[cbDir stringByAppendingPathComponent:item]] load]; } @catch (id e) {}
            }
        }

        id device = call0(NSClassFromString(@"CLKDevice"), @"currentDevice");
        CGFloat scale = ((CGFloat (*)(id, SEL))objc_msgSend)(device, NSSelectorFromString(@"screenScale"));
        CGRect sb = ((CGRect (*)(id, SEL))objc_msgSend)(device, NSSelectorFromString(@"screenBounds"));
        id win = ((id (*)(id, SEL, CGRect))objc_msgSend)(
            call0(NSClassFromString(@"UIWindow"), @"alloc"), NSSelectorFromString(@"initWithFrame:"), sb);
        ((void (*)(id, SEL, BOOL))objc_msgSend)(win, NSSelectorFromString(@"setHidden:"), NO);

        // Collect all rich view classes for *Metadata resolution
        NSMutableArray<Class> *richViewClasses = NSMutableArray.array;
        int ncls = objc_getClassList(NULL, 0);
        Class *allc = (__unsafe_unretained Class *)malloc(sizeof(Class) * (size_t)ncls);
        ncls = objc_getClassList(allc, ncls);
        for (int i = 0; i < ncls; i++) {
            const char *nm = class_getName(allc[i]);
            if (strstr(nm, "RichComplication") && strstr(nm, "View")) {
                [richViewClasses addObject:allc[i]];
            }
        }
        free(allc);

        NSDictionary *famSizes = @{
            @3:   @[@183.0, @24.0],
            @6:   @[@89.0,  @20.0],
            @8:   @[@101.17,@83.21],
            @9:   @[@196.0, @196.0],
            @10:  @[@55.0,  @55.0],
            @11:  @[@199.0, @84.5],
            @12:  @[@147.0, @147.0],
            @106: @[@77.0,  @55.0],
        };
        NSArray<NSNumber *> *targetFamilies = @[@3, @6, @8, @9, @10, @11, @12, @106];

        NSDictionary *doc = [NSJSONSerialization JSONObjectWithData:[NSData dataWithContentsOfFile:builtinPath] options:0 error:nil];
        NSMutableDictionary *renderedManifest = NSMutableDictionary.dictionary;
        Class compCls = NSClassFromString(@"NTKComplication");
        Class dsBase = NSClassFromString(@"NTKComplicationDataSource");
        Class clkcBundleCompCls = NSClassFromString(@"CLKCBundleComplication");

        // 1. Render ALL probed built-in & bundle complications from builtin_complications.json
        NSUInteger totalRendered = 0;
        for (NSDictionary *row in doc[@"complications"]) {
            NSString *bundleId = row[@"bundleId"] ?: @"";
            NSString *appId = row[@"appId"] ?: @"";
            NSString *dsName = row[@"dsClass"] ?: @"";
            NSUInteger ctype = [row[@"type"] unsignedIntegerValue];
            NSDictionary *wire = row[@"json"];
            NSString *slug = bundleId.length
                ? bundleId
                : [NSString stringWithFormat:@"ntk_%@_%lu", [(wire[@"app"] ?: @"comp") stringByReplacingOccurrencesOfString:@" " withString:@"_"], (unsigned long)ctype];
            if ([wire[@"app"] isEqualToString:@"monogram"]) continue; // Monogram is rendered dynamically!

            NSMutableDictionary *famFiles = NSMutableDictionary.dictionary;
            Class explicitDs = dsName.length ? NSClassFromString(dsName) : nil;
            id ntkComp = call1(compCls, @"complicationWithJSONObjectRepresentation:", wire);
            id clkcComp = bundleId.length ? call2(clkcBundleCompCls, @"complicationWithBundleIdentifier:appBundleIdentifier:", bundleId, appId) : nil;

            for (NSNumber *fn in targetFamilies) {
                NSInteger fam = fn.integerValue;
                Class dsCls = explicitDs;
                if (!dsCls) {
                    dsCls = ((Class (*)(id, SEL, NSUInteger, NSInteger, id))objc_msgSend)(
                        dsBase, NSSelectorFromString(@"dataSourceClassForComplicationType:family:forDevice:"), ctype, fam, device);
                }
                if (!dsCls) continue;
                id compArg = (explicitDs && clkcComp) ? clkcComp : ntkComp;
                if (!compArg) continue;
                id tmpl = nil;
                @try {
                    if ([dsCls respondsToSelector:NSSelectorFromString(@"acceptsComplicationFamily:forDevice:")]) {
                        BOOL ok = ((BOOL (*)(id, SEL, NSInteger, id))objc_msgSend)(
                            dsCls, NSSelectorFromString(@"acceptsComplicationFamily:forDevice:"), fam, device);
                        if (!ok) continue;
                    }
                    id ds = ((id (*)(id, SEL, id, NSInteger, id))objc_msgSend)(
                        call0(dsCls, @"alloc"), NSSelectorFromString(@"initWithComplication:family:forDevice:"), compArg, fam, device);
                    tmpl = call0(ds, @"sampleTemplate") ?: call0(ds, @"currentSwitcherTemplate") ?: call0(ds, @"lockedTemplate");
                } @catch (id e) { continue; }
                if (!tmpl) continue;

                NSArray *sz = famSizes[fn];
                CGSize ptSize = CGSizeMake([sz[0] doubleValue], [sz[1] doubleValue]);
                if (fam == 8) {
                    for (NSInteger pos = 0; pos < 4; pos++) {
                        NSString *fname = [NSString stringWithFormat:@"%@__f8_%ld.png", slug, (long)pos];
                        NSString *path = [outDir stringByAppendingPathComponent:fname];
                        if (renderTemplateToPNG(tmpl, fam, pos, ptSize, NSStringFromClass(dsCls), richViewClasses, win, scale, path)) {
                            famFiles[[NSString stringWithFormat:@"8_%ld", (long)pos]] = fname;
                            totalRendered++;
                        }
                    }
                } else {
                    NSString *fname = [NSString stringWithFormat:@"%@__f%ld.png", slug, (long)fam];
                    NSString *path = [outDir stringByAppendingPathComponent:fname];
                    if (renderTemplateToPNG(tmpl, fam, 0, ptSize, NSStringFromClass(dsCls), richViewClasses, win, scale, path)) {
                        famFiles[[NSString stringWithFormat:@"%ld", (long)fam]] = fname;
                        totalRendered++;
                    }
                }
            }
            if (famFiles.count) {
                renderedManifest[slug] = famFiles;
                fprintf(stderr, "  native %-52s -> %lu sprites\n", slug.UTF8String, (unsigned long)famFiles.count);
            }
        }

        // 2. Render extra NTKComplicationDataSource built-ins (Heart Rate, Alarm, Launcher apps: Mail/Phone/Maps/Home/Walkie-Talkie/Remote/News/Siri)
        NSArray *extraNTK = @[
            @{@"slug": @"ntk_heartrate",     @"type": @15, @"ds": @"NTKHeartRateComplicationDataSource"},
            @{@"slug": @"ntk_alarm",         @"type": @2,  @"ds": @"NTKAlarmComplicationDataSource"},
            @{@"slug": @"ntk_remote",        @"type": @21, @"ds": @"NTKLauncherComplicationDataSource"},
            @{@"slug": @"ntk_phone",         @"type": @24, @"ds": @"NTKLauncherComplicationDataSource"},
            @{@"slug": @"ntk_maps",          @"type": @25, @"ds": @"NTKLauncherComplicationDataSource"},
            @{@"slug": @"ntk_news",          @"type": @26, @"ds": @"NTKLauncherComplicationDataSource"},
            @{@"slug": @"ntk_mail",          @"type": @27, @"ds": @"NTKLauncherComplicationDataSource"},
            @{@"slug": @"ntk_homekit",       @"type": @28, @"ds": @"NTKLauncherComplicationDataSource"},
            @{@"slug": @"ntk_siri",          @"type": @29, @"ds": @"NTKLauncherComplicationDataSource"},
            @{@"slug": @"ntk_walkie_talkie", @"type": @33, @"ds": @"NTKLauncherComplicationDataSource"},
        ];
        for (NSDictionary *ex in extraNTK) {
            NSString *slug = ex[@"slug"];
            Class dsCls = NSClassFromString(ex[@"ds"]);
            id comp = ((id (*)(id, SEL, NSUInteger))objc_msgSend)(compCls, NSSelectorFromString(@"anyComplicationOfType:"), [ex[@"type"] unsignedIntegerValue]);
            if (!dsCls || !comp) continue;
            NSMutableDictionary *famFiles = NSMutableDictionary.dictionary;
            for (NSNumber *fn in targetFamilies) {
                NSInteger fam = fn.integerValue;
                id tmpl = nil;
                @try {
                    id ds = ((id (*)(id, SEL, id, NSInteger, id))objc_msgSend)(
                        call0(dsCls, @"alloc"), NSSelectorFromString(@"initWithComplication:family:forDevice:"), comp, fam, device);
                    tmpl = call0(ds, @"sampleTemplate") ?: call0(ds, @"currentSwitcherTemplate") ?: call0(ds, @"lockedTemplate");
                } @catch (id e) { continue; }
                if (!tmpl) continue;
                NSArray *sz = famSizes[fn];
                CGSize ptSize = CGSizeMake([sz[0] doubleValue], [sz[1] doubleValue]);
                if (fam == 8) {
                    for (NSInteger pos = 0; pos < 4; pos++) {
                        NSString *fname = [NSString stringWithFormat:@"%@__f8_%ld.png", slug, (long)pos];
                        NSString *path = [outDir stringByAppendingPathComponent:fname];
                        if (renderTemplateToPNG(tmpl, fam, pos, ptSize, ex[@"ds"], richViewClasses, win, scale, path)) {
                            famFiles[[NSString stringWithFormat:@"8_%ld", (long)pos]] = fname;
                            totalRendered++;
                        }
                    }
                } else {
                    NSString *fname = [NSString stringWithFormat:@"%@__f%ld.png", slug, (long)fam];
                    NSString *path = [outDir stringByAppendingPathComponent:fname];
                    if (renderTemplateToPNG(tmpl, fam, 0, ptSize, ex[@"ds"], richViewClasses, win, scale, path)) {
                        famFiles[[NSString stringWithFormat:@"%ld", (long)fam]] = fname;
                        totalRendered++;
                    }
                }
            }
            if (famFiles.count) {
                renderedManifest[slug] = famFiles;
                fprintf(stderr, "  extra  %-52s -> %lu sprites\n", slug.UTF8String, (unsigned long)famFiles.count);
            }
        }

        // 3. Render watchOS Ultra / Compass / Depth / Tides / Find My / Camera / Calculator / Translate / Medications / Vitals / Blood Oxygen / Stocks / Shortcuts / Weather Extras
        // via genuine watchOS CLKComplicationTemplateGraphic* + NTKComplicationDisplayWrapperView!
        NSArray<NSString *> *customKinds = @[
            @"compass_level", @"compass_dial", @"compass_waypoints", @"compass_elevation",
            @"depth", @"tides", @"vitals",
            @"find_devices", @"find_items", @"find_people",
            @"camera", @"calculator", @"translate", @"medications", @"blood_oxygen",
            @"stocks", @"shortcuts", @"feels_like", @"humidity",
        ];
        for (NSString *kind in customKinds) {
            NSMutableDictionary *famFiles = NSMutableDictionary.dictionary;
            for (NSNumber *fn in @[@3, @6, @8, @9, @10, @11, @12, @106]) {
                NSInteger fam = fn.integerValue;
                id tmpl = makeCustomTemplate(kind, fam, scale);
                if (!tmpl) continue;
                NSArray *sz = famSizes[fn];
                CGSize ptSize = CGSizeMake([sz[0] doubleValue], [sz[1] doubleValue]);
                if (fam == 8) {
                    for (NSInteger pos = 0; pos < 4; pos++) {
                        NSString *fname = [NSString stringWithFormat:@"sys_%@__f8_%ld.png", kind, (long)pos];
                        NSString *path = [outDir stringByAppendingPathComponent:fname];
                        if (renderTemplateToPNG(tmpl, fam, pos, ptSize, @"", richViewClasses, win, scale, path)) {
                            famFiles[[NSString stringWithFormat:@"8_%ld", (long)pos]] = fname;
                            totalRendered++;
                        }
                    }
                } else {
                    NSString *fname = [NSString stringWithFormat:@"sys_%@__f%ld.png", kind, (long)fam];
                    NSString *path = [outDir stringByAppendingPathComponent:fname];
                    if (renderTemplateToPNG(tmpl, fam, 0, ptSize, @"", richViewClasses, win, scale, path)) {
                        famFiles[[NSString stringWithFormat:@"%ld", (long)fam]] = fname;
                        totalRendered++;
                    }
                }
            }
            if (famFiles.count) {
                renderedManifest[[@"sys_" stringByAppendingString:kind]] = famFiles;
                fprintf(stderr, "  sys    %-52s -> %lu sprites\n", kind.UTF8String, (unsigned long)famFiles.count);
            }
        }

        // Fill any metadata-backed circular/corner gaps (Date corner, Alarm/Timer/Stopwatch/Astronomy circular) with crisp watchOS templates!
        Class fci = NSClassFromString(@"CLKFullColorImageProvider");
        Class stp = NSClassFromString(@"CLKSimpleTextProvider");
        id orange = uiColorRGBA(1.0, 0.58, 0.05, 1.0);
        id red = uiColorRGBA(1.0, 0.27, 0.23, 1.0);
        id white = uiColorRGBA(1, 1, 1, 1);

        // Date corner (8_0..8_3): authentic red weekday + white day number curved around the dial corner!
        {
            NSMutableDictionary *df = [renderedManifest[@"com.apple.NanoCalendarComplications.date"] mutableCopy] ?: NSMutableDictionary.dictionary;
            if (!df[@"8_0"]) {
                id inner = call1(stp, @"textProviderWithText:", @"THU");
                ((void (*)(id, SEL, id))objc_msgSend)(inner, NSSelectorFromString(@"setTintColor:"), red);
                id outer = call1(stp, @"textProviderWithText:", @"3");
                ((void (*)(id, SEL, id))objc_msgSend)(outer, NSSelectorFromString(@"setTintColor:"), white);
                id dt = call2(NSClassFromString(@"CLKComplicationTemplateGraphicCornerStackText"),
                    @"templateWithInnerTextProvider:outerTextProvider:", inner, outer);
                if (dt) {
                    NSArray *sz = famSizes[@8];
                    CGSize pt = CGSizeMake([sz[0] doubleValue], [sz[1] doubleValue]);
                    for (NSInteger pos = 0; pos < 4; pos++) {
                        NSString *fname = [NSString stringWithFormat:@"com.apple.NanoCalendarComplications.date__f8_%ld.png", (long)pos];
                        if (renderTemplateToPNG(dt, 8, pos, pt, @"", richViewClasses, win, scale, [outDir stringByAppendingPathComponent:fname])) {
                            df[[NSString stringWithFormat:@"8_%ld", (long)pos]] = fname;
                            totalRendered++;
                        }
                    }
                    renderedManifest[@"com.apple.NanoCalendarComplications.date"] = df;
                }
            }
        }

        // Fill missing family 10 (GraphicCircular) / 12 (GraphicExtraLarge) / 8 (GraphicCorner) for metadata-backed built-ins
        NSArray *metaFill = @[
            @{@"slug": @"ntk_alarm",                                 @"sym": @"alarm.fill",       @"col": orange, @"short": @"7:00"},
            @{@"slug": @"com.apple.nanotimer.complication.default",  @"sym": @"timer",            @"col": orange, @"short": @"15:00"},
            @{@"slug": @"com.apple.nanotimer.complication.recents",  @"sym": @"timer",            @"col": orange, @"short": @"15:00"},
            @{@"slug": @"ntk_stopwatch_4",                           @"sym": @"stopwatch.fill",   @"col": orange, @"short": @"00:00"},
            @{@"slug": @"ntk_world_clock_5",                         @"sym": @"globe",            @"col": orange, @"short": @"NYC"},
            @{@"slug": @"com.apple.astronomy.complication.0d",       @"sym": @"globe.americas.fill", @"col": uiColorRGBA(0.25, 0.72, 1.0, 1.0), @"short": @"EARTH"},
            @{@"slug": @"com.apple.astronomy.complication.1d",       @"sym": @"moonphase.waxing.gibbous", @"col": uiColorRGBA(0.85, 0.88, 0.94, 1.0), @"short": @"MOON"},
            @{@"slug": @"com.apple.astronomy.complication.2d",       @"sym": @"sparkles",         @"col": uiColorRGBA(1.0, 0.80, 0.25, 1.0), @"short": @"SOLAR"},
            @{@"slug": @"ntk_solar_38",                              @"sym": @"sun.horizon.fill", @"col": uiColorRGBA(1.0, 0.75, 0.20, 1.0), @"short": @"SOLAR"},
        ];
        for (NSDictionary *mf in metaFill) {
            NSString *slug = mf[@"slug"];
            NSMutableDictionary *fm = [renderedManifest[slug] mutableCopy] ?: NSMutableDictionary.dictionary;
            for (NSNumber *fn in @[@10, @12, @8, @9]) {
                NSInteger fam = fn.integerValue;
                if (fam != 8 && fm[[NSString stringWithFormat:@"%ld", (long)fam]]) continue;
                if (fam == 8 && fm[@"8_0"]) continue;
                id tmpl = nil;
                if (fam == 10 || fam == 12) {
                    CGFloat pt = (fam == 12) ? 147.0 : 55.0;
                    id img = sfSymbolImage(mf[@"sym"], pt * 0.56, 5, mf[@"col"]);
                    id ip = call1(fci, @"providerWithFullColorImage:", img);
                    Class tc = NSClassFromString(fam == 12 ? @"CLKComplicationTemplateGraphicExtraLargeCircularImage" : @"CLKComplicationTemplateGraphicCircularImage");
                    tmpl = call1(tc, @"templateWithImageProvider:", ip);
                } else if (fam == 8) {
                    id img = sfSymbolImage(mf[@"sym"], 22.0, 5, mf[@"col"]);
                    id ip = call1(fci, @"providerWithFullColorImage:", img);
                    id tp = call1(stp, @"textProviderWithText:", mf[@"short"]);
                    ((void (*)(id, SEL, id))objc_msgSend)(tp, NSSelectorFromString(@"setTintColor:"), mf[@"col"]);
                    tmpl = call2(NSClassFromString(@"CLKComplicationTemplateGraphicCornerTextImage"), @"templateWithTextProvider:imageProvider:", tp, ip);
                } else if (fam == 9) {
                    id img = sfSymbolImage(mf[@"sym"], 30.0, 5, mf[@"col"]);
                    id circ = call1(NSClassFromString(@"CLKComplicationTemplateGraphicCircularImage"), @"templateWithImageProvider:", call1(fci, @"providerWithFullColorImage:", img));
                    id tp = call1(stp, @"textProviderWithText:", mf[@"short"]);
                    ((void (*)(id, SEL, id))objc_msgSend)(tp, NSSelectorFromString(@"setTintColor:"), mf[@"col"]);
                    tmpl = call2(NSClassFromString(@"CLKComplicationTemplateGraphicBezelCircularText"), @"templateWithCircularTemplate:textProvider:", circ, tp);
                }
                if (!tmpl) continue;
                NSArray *sz = famSizes[fn];
                CGSize pt = CGSizeMake([sz[0] doubleValue], [sz[1] doubleValue]);
                if (fam == 8) {
                    for (NSInteger pos = 0; pos < 4; pos++) {
                        NSString *fname = [NSString stringWithFormat:@"%@__f8_%ld.png", slug, (long)pos];
                        if (renderTemplateToPNG(tmpl, 8, pos, pt, @"", richViewClasses, win, scale, [outDir stringByAppendingPathComponent:fname])) {
                            fm[[NSString stringWithFormat:@"8_%ld", (long)pos]] = fname;
                            totalRendered++;
                        }
                    }
                } else {
                    NSString *fname = [NSString stringWithFormat:@"%@__f%ld.png", slug, (long)fam];
                    if (renderTemplateToPNG(tmpl, fam, 0, pt, @"", richViewClasses, win, scale, [outDir stringByAppendingPathComponent:fname])) {
                        fm[[NSString stringWithFormat:@"%ld", (long)fam]] = fname;
                        totalRendered++;
                    }
                }
            }
            renderedManifest[slug] = fm;
        }

        fprintf(stderr, "TOTAL watchOS sprites rendered: %lu across %lu complications\n",
            (unsigned long)totalRendered, (unsigned long)renderedManifest.count);
        [[NSJSONSerialization dataWithJSONObject:renderedManifest options:NSJSONWritingPrettyPrinted | NSJSONWritingSortedKeys error:nil]
            writeToFile:[outDir stringByAppendingPathComponent:@"manifest.json"] atomically:YES];
    }
    return 0;
}

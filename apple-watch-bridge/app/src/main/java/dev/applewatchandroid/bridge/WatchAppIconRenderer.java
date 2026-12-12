package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders full-bleed Android app icons into multi-variant Apple {@code BLTPBSectionIcon} payloads
 * tailored to the paired Watch's {@link WatchSectionIconProfile}, with {@code precomposed = false}
 * so watchOS {@code Carousel} applies the native Apple squircle mask.
 */
final class WatchAppIconRenderer {

    static final int[] STEP_DOWN_SIZES = {258, 234, 216, 192, 160, 144, 112, 88, 66, 58, 48, 36};
    static final int MAX_TOTAL_ICON_BYTES = BulletinDistributorCodec.SetSectionInfoRequest.MAX_BYTES - 8_192;
    static final int MAX_CACHE_ENTRIES = 48;
    static final int COMPANION_ICON_SIZE_PX = 64;
    static final int COMPANION_ICON_MAX_BYTES = 8_192;
    static final int[] COMPANION_ICON_STEP_DOWN_SIZES = {COMPANION_ICON_SIZE_PX, 48, 36, 28, 24};
    static final int COMPANION_ICON_CACHE_MAX_ENTRIES = 128;
    private static final int OPAQUE_ALPHA_THRESHOLD = 250;
    private static final byte[] EMPTY_ICON_SENTINEL = new byte[0];

    record RenderedIcon(BulletinDistributorCodec.SectionIcon icon, String iconHash) { }

    @FunctionalInterface
    interface VariantPngEncoder {
        byte[] encode(int pixelSize);
    }

    private record CacheKey(String packageName, String profileId, String versionKey) { }
    private record CompanionCacheKey(String packageName, String versionKey) { }

    private static final WatchAppIconRenderer SHARED = new WatchAppIconRenderer();

    static WatchAppIconRenderer shared() {
        return SHARED;
    }

    private final Object cacheLock = new Object();
    private final LinkedHashMap<CacheKey, RenderedIcon> cache = new LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<CacheKey, RenderedIcon> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };
    private final Object companionCacheLock = new Object();
    private final LinkedHashMap<CompanionCacheKey, byte[]> companionCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<CompanionCacheKey, byte[]> eldest) {
            return size() > COMPANION_ICON_CACHE_MAX_ENTRIES;
        }
    };

    RenderedIcon renderForPackage(Context context, String packageName, String watchProductType) {
        if (context == null || !NotificationRelayPolicy.validPackage(packageName)) {
            return null;
        }
        WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(watchProductType);
        PackageManager pm = context.getPackageManager();
        if (pm == null) {
            return null;
        }
        String versionKey;
        try {
            PackageInfo info = pm.getPackageInfo(packageName, 0);
            versionKey = info.lastUpdateTime + ":" + info.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return null;
        }
        CacheKey key = new CacheKey(packageName, profile.profileId(), versionKey);
        synchronized (cacheLock) {
            RenderedIcon cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        Drawable drawable;
        try {
            Drawable loaded = pm.getApplicationIcon(packageName);
            if (loaded == null) {
                return null;
            }
            Drawable mutated = loaded.mutate();
            drawable = mutated != null ? mutated : loaded;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return null;
        }
        RenderedIcon rendered = buildAndFitVariants(profile, size -> encodeDrawablePng(drawable, size));
        if (rendered != null) {
            synchronized (cacheLock) {
                cache.put(key, rendered);
            }
        }
        return rendered;
    }

    RenderedIcon renderForTestSection(Context context, String sectionId, String watchProductType) {
        if (context == null || sectionId == null || sectionId.isBlank()) {
            return null;
        }
        if (sectionId.toLowerCase(Locale.ROOT).startsWith("com.apple.")) {
            return null;
        }
        RenderedIcon direct = renderForPackage(context, sectionId, watchProductType);
        if (direct != null) {
            return direct;
        }
        return renderForPackage(context, context.getPackageName(), watchProductType);
    }

    /**
     * Renders a crisp 64x64 PNG app icon bounded to {@link #COMPANION_ICON_MAX_BYTES} (8 KiB) for
     * Binder-safe Companion UI transfer, backed by a version-keyed bounded LRU cache.
     */
    byte[] renderCompanionIcon(Context context, String packageName) {
        if (context == null || !NotificationRelayPolicy.validPackage(packageName)) {
            return null;
        }
        PackageManager pm = context.getPackageManager();
        if (pm == null) {
            return null;
        }
        String versionKey;
        try {
            PackageInfo info = pm.getPackageInfo(packageName, 0);
            versionKey = info.lastUpdateTime + ":" + info.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return null;
        }
        CompanionCacheKey key = new CompanionCacheKey(packageName, versionKey);
        synchronized (companionCacheLock) {
            byte[] cached = companionCache.get(key);
            if (cached != null) {
                return cached == EMPTY_ICON_SENTINEL ? null : cached.clone();
            }
        }
        Drawable drawable;
        try {
            Drawable loaded = pm.getApplicationIcon(packageName);
            if (loaded == null) {
                synchronized (companionCacheLock) {
                    companionCache.put(key, EMPTY_ICON_SENTINEL);
                }
                return null;
            }
            Drawable mutated = loaded.mutate();
            drawable = mutated != null ? mutated : loaded;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return null;
        }
        byte[] fitted = fitCompanionIconPng(size -> encodeDrawablePng(drawable, size));
        synchronized (companionCacheLock) {
            companionCache.put(key, fitted == null ? EMPTY_ICON_SENTINEL : fitted.clone());
        }
        return fitted;
    }

    /**
     * Fits a Companion UI app icon PNG starting at {@link #COMPANION_ICON_SIZE_PX} (64px) and
     * stepping down until the PNG is {@code <=} {@link #COMPANION_ICON_MAX_BYTES} (8 KiB).
     * Returns {@code null} fail-closed if no stepped-down size fits.
     */
    static byte[] fitCompanionIconPng(VariantPngEncoder encoder) {
        if (encoder == null) {
            return null;
        }
        for (int size : COMPANION_ICON_STEP_DOWN_SIZES) {
            byte[] png = encoder.encode(size);
            if (png != null && png.length >= 1 && png.length <= COMPANION_ICON_MAX_BYTES) {
                return png;
            }
        }
        return null;
    }

    void clearCache() {
        synchronized (cacheLock) {
            cache.clear();
        }
        synchronized (companionCacheLock) {
            companionCache.clear();
        }
    }

    /**
     * Crops Android's 108dp {@link AdaptiveIconDrawable} canvas to its inner 72dp full-bleed square
     * (1.5x centered), returning {@code [left, top, right, bottom]} layer bounds.
     */
    static int[] adaptiveLayerBounds(int targetSize) {
        if (targetSize <= 0) {
            throw new IllegalArgumentException("targetSize must be positive");
        }
        int inset = Math.round(targetSize * 0.25f);
        return new int[]{-inset, -inset, targetSize + inset, targetSize + inset};
    }

    /** Returns {@code true} if any sampled corner alpha is below opaque threshold. */
    static boolean hasTransparentCorners(int[] cornerAlphas) {
        if (cornerAlphas == null || cornerAlphas.length == 0) {
            return false;
        }
        for (int alpha : cornerAlphas) {
            if (alpha < OPAQUE_ALPHA_THRESHOLD) {
                return true;
            }
        }
        return false;
    }

    /**
     * Computes centered bounds {@code [left, top, right, bottom]} inside {@code targetSize x targetSize}
     * with an 8% quiet margin while preserving intrinsic aspect ratio.
     */
    static int[] legacyCenteredBounds(int targetSize, int intrinsicWidth, int intrinsicHeight) {
        if (targetSize <= 0) {
            throw new IllegalArgumentException("targetSize must be positive");
        }
        int margin = Math.max(1, Math.round(targetSize * 0.08f));
        int maxDim = Math.max(1, targetSize - 2 * margin);
        int drawWidth;
        int drawHeight;
        if (intrinsicWidth > 0 && intrinsicHeight > 0 && intrinsicWidth != intrinsicHeight) {
            if (intrinsicWidth > intrinsicHeight) {
                drawWidth = maxDim;
                drawHeight = Math.max(1, Math.round(maxDim * ((float) intrinsicHeight / intrinsicWidth)));
            } else {
                drawHeight = maxDim;
                drawWidth = Math.max(1, Math.round(maxDim * ((float) intrinsicWidth / intrinsicHeight)));
            }
        } else {
            drawWidth = maxDim;
            drawHeight = maxDim;
        }
        int left = (targetSize - drawWidth) / 2;
        int top = (targetSize - drawHeight) / 2;
        return new int[]{left, top, left + drawWidth, top + drawHeight};
    }

    /** Returns the next strictly smaller pixel size in {@link #STEP_DOWN_SIZES}, or {@code -1}. */
    static int nextSmallerSize(int currentSize) {
        for (int candidate : STEP_DOWN_SIZES) {
            if (candidate < currentSize) {
                return candidate;
            }
        }
        return -1;
    }

    private static final class EncodedVariant {
        final int format;
        int pixelSize;
        byte[] png;

        EncodedVariant(int format, int pixelSize, byte[] png) {
            this.format = format;
            this.pixelSize = pixelSize;
            this.png = png;
        }
    }

    /**
     * Encodes all profile variants and adaptively steps down large variants until every PNG fits within
     * {@link BulletinDistributorCodec.SectionIconVariant#MAX_IMAGE_BYTES} and the combined payload fits
     * within {@link #MAX_TOTAL_ICON_BYTES}. Never throws due to oversized bitmaps.
     */
    static RenderedIcon buildAndFitVariants(WatchSectionIconProfile profile, VariantPngEncoder encoder) {
        if (profile == null || encoder == null) {
            return null;
        }
        List<EncodedVariant> encoded = new ArrayList<>(profile.variants().size());
        for (WatchSectionIconProfile.VariantSpec spec : profile.variants()) {
            EncodedVariant candidate = encodeWithinSingleLimit(spec.format(), spec.pixelSize(), encoder);
            if (candidate != null) {
                encoded.add(candidate);
            }
        }
        while (!encoded.isEmpty() && totalBytes(encoded) > MAX_TOTAL_ICON_BYTES) {
            EncodedVariant largestStepable = null;
            for (EncodedVariant variant : encoded) {
                if (nextSmallerSize(variant.pixelSize) <= 0) {
                    continue;
                }
                if (largestStepable == null
                        || variant.pixelSize > largestStepable.pixelSize
                        || (variant.pixelSize == largestStepable.pixelSize
                        && variant.png.length > largestStepable.png.length)) {
                    largestStepable = variant;
                }
            }
            if (largestStepable != null) {
                int nextSize = nextSmallerSize(largestStepable.pixelSize);
                EncodedVariant downsized = encodeWithinSingleLimit(largestStepable.format, nextSize, encoder);
                if (downsized == null) {
                    encoded.remove(largestStepable);
                } else {
                    largestStepable.pixelSize = downsized.pixelSize;
                    largestStepable.png = downsized.png;
                }
            } else {
                // No further step-down possible: drop the largest PNG variant to stay within request budget.
                EncodedVariant largest = encoded.get(0);
                for (int i = 1; i < encoded.size(); i++) {
                    if (encoded.get(i).png.length > largest.png.length) {
                        largest = encoded.get(i);
                    }
                }
                encoded.remove(largest);
            }
        }
        if (encoded.isEmpty()) {
            return null;
        }
        List<BulletinDistributorCodec.SectionIconVariant> variants = new ArrayList<>(encoded.size());
        for (EncodedVariant variant : encoded) {
            variants.add(new BulletinDistributorCodec.SectionIconVariant(
                    variant.format, variant.png, profile.precomposed()));
        }
        BulletinDistributorCodec.SectionIcon sectionIcon = new BulletinDistributorCodec.SectionIcon(List.copyOf(variants));
        String iconHash = computeIconHash(profile.profileId(), variants);
        return new RenderedIcon(sectionIcon, iconHash);
    }

    private static EncodedVariant encodeWithinSingleLimit(int format, int initialSize, VariantPngEncoder encoder) {
        int size = initialSize;
        while (size > 0) {
            byte[] png = encoder.encode(size);
            if (png != null && png.length >= 1
                    && png.length <= BulletinDistributorCodec.SectionIconVariant.MAX_IMAGE_BYTES) {
                return new EncodedVariant(format, size, png);
            }
            size = nextSmallerSize(size);
        }
        return null;
    }

    private static int totalBytes(List<EncodedVariant> variants) {
        int total = 0;
        for (EncodedVariant variant : variants) {
            total += variant.png.length + 16;
        }
        return total;
    }

    private static String computeIconHash(
            String profileId,
            List<BulletinDistributorCodec.SectionIconVariant> variants) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(profileId.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            for (BulletinDistributorCodec.SectionIconVariant variant : variants) {
                digest.update((byte) (variant.format() >>> 8));
                digest.update((byte) variant.format());
                digest.update((byte) (variant.precomposed() ? 1 : 0));
                byte[] image = variant.imageData();
                if (image != null) {
                    digest.update(image);
                }
                digest.update((byte) 0);
            }
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder(profileId.length() + 1 + hash.length * 2);
            hex.append(profileId).append(':');
            for (byte b : hash) {
                hex.append(Character.forDigit((b >>> 4) & 0x0f, 16));
                hex.append(Character.forDigit(b & 0x0f, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] encodeDrawablePng(Drawable drawable, int size) {
        if (drawable == null || size <= 0) {
            return null;
        }
        if (drawable instanceof AdaptiveIconDrawable adaptive) {
            return encodeAdaptiveIconPng(adaptive, size);
        }
        return encodeLegacyIconPng(drawable, size);
    }

    private static byte[] encodeAdaptiveIconPng(AdaptiveIconDrawable adaptive, int size) {
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.WHITE);
            int[] bounds = adaptiveLayerBounds(size);
            drawLayerWithRestoredBounds(adaptive.getBackground(), canvas, bounds);
            drawLayerWithRestoredBounds(adaptive.getForeground(), canvas, bounds);
            return compressPng(bitmap);
        } catch (RuntimeException unavailable) {
            return null;
        } finally {
            bitmap.recycle();
        }
    }

    private static byte[] encodeLegacyIconPng(Drawable drawable, int size) {
        Bitmap raw = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Bitmap composed = null;
        try {
            Canvas rawCanvas = new Canvas(raw);
            drawLayerWithRestoredBounds(drawable, rawCanvas, new int[]{0, 0, size, size});
            int last = Math.max(0, size - 1);
            int[] cornerAlphas = {
                    Color.alpha(raw.getPixel(0, 0)),
                    Color.alpha(raw.getPixel(last, 0)),
                    Color.alpha(raw.getPixel(0, last)),
                    Color.alpha(raw.getPixel(last, last))
            };
            if (!hasTransparentCorners(cornerAlphas)) {
                return compressPng(raw);
            }
            composed = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas composedCanvas = new Canvas(composed);
            composedCanvas.drawColor(Color.WHITE);
            int[] centered = legacyCenteredBounds(size, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
            drawLayerWithRestoredBounds(drawable, composedCanvas, centered);
            return compressPng(composed);
        } catch (RuntimeException unavailable) {
            return null;
        } finally {
            raw.recycle();
            if (composed != null) {
                composed.recycle();
            }
        }
    }

    private static void drawLayerWithRestoredBounds(Drawable layer, Canvas canvas, int[] bounds) {
        if (layer == null) {
            return;
        }
        Drawable mutated = layer.mutate();
        Drawable target = mutated != null ? mutated : layer;
        Rect saved = target.copyBounds();
        try {
            target.setBounds(bounds[0], bounds[1], bounds[2], bounds[3]);
            target.draw(canvas);
        } finally {
            target.setBounds(saved);
        }
    }

    private static byte[] compressPng(Bitmap bitmap) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
            return null;
        }
        return out.toByteArray();
    }
}

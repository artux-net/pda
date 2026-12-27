package net.artux.pda.utils;

import android.content.Context;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Resolves story resource paths (stage backgrounds, story icons) against the
 * bundled offline prologue first, falling back to the CDN. Lets an offline
 * guest see the same art an online player gets over the network.
 */
public final class OfflineResources {

    private static final String ASSET_PREFIX = "file:///android_asset/offline/backgrounds/";
    private static final String BUNDLED_DIR = "offline/backgrounds";

    private static final Map<String, Boolean> bundledFiles = new HashMap<>();

    private OfflineResources() {
    }

    public static boolean isBundled(Context context, String path) {
        if (path == null || path.isEmpty()) return false;
        String clean = path.startsWith("/") ? path.substring(1) : path;
        Boolean known = bundledFiles.get(clean);
        if (known != null) return known;
        boolean exists = false;
        try {
            context.getAssets().open(BUNDLED_DIR + "/" + clean).close();
            exists = true;
        } catch (IOException e) {
            exists = false;
        }
        bundledFiles.put(clean, exists);
        return exists;
    }

    /**
     * Same contract as {@link URLHelper#getResourceURL(String)}: a local asset
     * URL when the file ships with the app, the CDN URL otherwise.
     */
    public static String resolveResourceUrl(Context context, String path) {
        if (path != null && isBundled(context, path))
            return ASSET_PREFIX + (path.startsWith("/") ? path.substring(1) : path);
        return URLHelper.getResourceURL(path);
    }
}

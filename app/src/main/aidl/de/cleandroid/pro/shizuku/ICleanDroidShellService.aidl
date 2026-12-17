package de.cleandroid.pro.shizuku;

/**
 * Privileged Shizuku UserService AIDL interface.
 * Runs in Shizuku's UID 2000 (shell) process without requiring root.
 * Only strictly allowlisted, non-destructive commands are accepted and re-validated server-side.
 */
interface ICleanDroidShellService {
    /**
     * Executes `pm clear --cache-only <packageName>` for user 0 only.
     * Returns exit code and stdout/stderr joined as "EXIT:<code>|<output>".
     */
    String clearAppCacheOnly(String packageName) = 1;

    /**
     * Executes `pm trim-caches <targetBytes>` to request Android framework cache trimming.
     */
    String trimSystemCaches(long targetBytes) = 2;

    /**
     * Read-only diagnostic probe for Android version, SDK level, and `pm clear --cache-only` support.
     */
    String runDiagnosticProbe() = 3;

    /**
     * Safely cleans /storage/emulated/0/Android/data/<packageName>/{cache,code_cache}
     * using UID 2000 access without touching /files or following symlinks.
     */
    String clearExternalAppCache(String packageName) = 4;

    /**
     * Opens Android App Details Settings for a validated non-protected package via `am start`.
     */
    String openAppDetailsSettings(String packageName) = 5;

    /**
     * Captures a verified Settings `uiautomator dump`, validates labels & bounds, and executes a single step
     * ("OPEN_STORAGE", "SCROLL_DOWN", "CLICK_CLEAR_CACHE", or "INSPECT_CACHE_STATE").
     */
    String executeVerifiedSettingsCacheStep(String stepAction) = 6;

    /**
     * Brings CleanDroid Pro back to the foreground after an automated queue completes.
     */
    String bringCleanDroidToForeground() = 7;

    /**
     * Cleanly terminates the bound Shizuku UserService process.
     */
    void destroy() = 16777114;
}

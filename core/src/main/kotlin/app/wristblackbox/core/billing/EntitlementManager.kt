package app.wristblackbox.core.billing

import app.wristblackbox.core.model.EntitlementState
import app.wristblackbox.core.model.RetentionDays

/**
 * Central feature gate for Free vs. Pro (one-time unlock, target ₩9,900).
 * Keeps the core safety & privacy promise free while monetizing extended retention
 * and power-user selective range export.
 */
object EntitlementManager {
    const val FREE_MAX_EXPORT_DURATION_MS = 15L * 60L * 1000L // 15 minutes per export on Free
    const val FREE_MAX_BOOKMARKS_PER_DAY = 5

    fun canUseRetention(retention: RetentionDays, entitlement: EntitlementState): Boolean {
        return !retention.requiresPro || entitlement.isProUnlocked
    }

    fun canPinSegments(entitlement: EntitlementState): Boolean = entitlement.isProUnlocked

    fun canExportDuration(durationMs: Long, entitlement: EntitlementState): Boolean {
        return entitlement.isProUnlocked || durationMs <= FREE_MAX_EXPORT_DURATION_MS
    }

    fun canAddBookmark(existingBookmarksToday: Int, entitlement: EntitlementState): Boolean {
        return entitlement.isProUnlocked || existingBookmarksToday < FREE_MAX_BOOKMARKS_PER_DAY
    }

    fun canConfigureBatteryGuard(entitlement: EntitlementState): Boolean = entitlement.isProUnlocked
}

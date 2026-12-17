package de.cleandroid.pro.shizuku

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuSettingsCacheAutomationTest {

    @Test
    fun `clears two apps sequentially, verifies zero bytes, and returns to foreground`() = runTest {
        var nowMs = 0L
        val actions = mutableListOf<String>()
        val cacheSizes = mutableMapOf(
            "com.example.one" to 120_000_000L,
            "com.example.two" to 45_000_000L
        )
        var currentPkg = ""
        var foregroundRestored = false

        val gateway = object : ShizukuUiAutomationGateway {
            override suspend fun openAppDetailsSettings(packageName: String): Boolean {
                currentPkg = packageName
                actions.add("OPEN:$packageName")
                return true
            }

            override suspend fun executeStep(stepAction: String): String {
                actions.add("STEP:$currentPkg:$stepAction")
                return when (stepAction) {
                    "OPEN_STORAGE" -> "TAPPED_STORAGE;x=500;y=1200"
                    "CLICK_CLEAR_CACHE" -> {
                        cacheSizes[currentPkg] = 0L
                        "TAPPED_CLEAR_CACHE;x=725;y=710"
                    }
                    else -> "ERROR"
                }
            }

            override suspend fun bringAppToForeground(): Boolean {
                foregroundRestored = true
                return true
            }

            override suspend fun readCacheBytes(packageName: String): Long? = cacheSizes[packageName]
        }

        val logs = mutableListOf<String>()
        val automation = ShizukuSettingsCacheAutomation(
            gateway = gateway,
            delayFn = { ms -> nowMs += ms },
            clockMs = { nowMs },
            onDiagnostic = { logs.add(it) }
        )

        val result = automation.runQueue("plan-2", listOf("com.example.one", "com.example.two"))

        assertFalse(result.abortedByUser)
        assertTrue(foregroundRestored)
        assertEquals(listOf("com.example.one", "com.example.two"), result.clearedPackages)
        assertTrue(result.alreadyEmptyPackages.isEmpty())
        assertTrue(result.failedPackages.isEmpty())
        assertEquals(
            listOf(
                "OPEN:com.example.one",
                "STEP:com.example.one:OPEN_STORAGE",
                "STEP:com.example.one:CLICK_CLEAR_CACHE",
                "OPEN:com.example.two",
                "STEP:com.example.two:OPEN_STORAGE",
                "STEP:com.example.two:CLICK_CLEAR_CACHE"
            ),
            actions
        )
        assertTrue(logs.any { it.contains("SHIZUKU-VERIFIED (com.example.one)") })
    }

    @Test
    fun `recovers from transient UI_DUMP_RETRYABLE and scrolls once for storage row`() = runTest {
        var nowMs = 0L
        var openStorageCalls = 0
        var clickClearCalls = 0
        var scrolled = false
        var cacheBytes = 50_000_000L

        val gateway = object : ShizukuUiAutomationGateway {
            override suspend fun openAppDetailsSettings(packageName: String): Boolean = true

            override suspend fun executeStep(stepAction: String): String = when (stepAction) {
                "OPEN_STORAGE" -> {
                    openStorageCalls++
                    when (openStorageCalls) {
                        1 -> "UI_DUMP_RETRYABLE;err=could not get idle state"
                        2 -> "STORAGE_ROW_NOT_FOUND;diag=above"
                        else -> "TAPPED_STORAGE;x=500;y=1200"
                    }
                }
                "SCROLL_DOWN" -> {
                    scrolled = true
                    "SCROLLED;x=500;y1=1500;y2=650"
                }
                "CLICK_CLEAR_CACHE" -> {
                    clickClearCalls++
                    if (clickClearCalls == 1) {
                        "UI_DUMP_RETRYABLE;err=busy"
                    } else {
                        cacheBytes = 0L
                        "TAPPED_CLEAR_CACHE;x=725;y=710"
                    }
                }
                else -> "ERROR"
            }

            override suspend fun bringAppToForeground(): Boolean = true
            override suspend fun readCacheBytes(packageName: String): Long? = cacheBytes
        }

        val automation = ShizukuSettingsCacheAutomation(
            gateway = gateway,
            delayFn = { ms -> nowMs += ms },
            clockMs = { nowMs },
            onDiagnostic = {}
        )

        val result = automation.runQueue("plan-recover", listOf("com.example.scroll"))
        assertTrue(scrolled)
        assertEquals(3, openStorageCalls)
        assertEquals(2, clickClearCalls)
        assertEquals(listOf("com.example.scroll"), result.clearedPackages)
    }

    @Test
    fun `retries clear tap during verification if INSPECT_CACHE_STATE sees clickable button`() = runTest {
        var nowMs = 0L
        var clickCount = 0
        var inspectCount = 0
        var cacheBytes = 80_000_000L

        val gateway = object : ShizukuUiAutomationGateway {
            override suspend fun openAppDetailsSettings(packageName: String): Boolean = true
            override suspend fun executeStep(stepAction: String): String = when (stepAction) {
                "OPEN_STORAGE" -> "TAPPED_STORAGE;x=500;y=1200"
                "CLICK_CLEAR_CACHE" -> {
                    clickCount++
                    if (clickCount == 2) {
                        cacheBytes = 0L
                    }
                    "TAPPED_CLEAR_CACHE;x=725;y=710"
                }
                "INSPECT_CACHE_STATE" -> {
                    inspectCount++
                    "CACHE_STATE;pkg=com.android.settings;computing=false;uiZero=false;btn=CLICKABLE"
                }
                else -> "ERROR"
            }

            override suspend fun bringAppToForeground(): Boolean = true
            override suspend fun readCacheBytes(packageName: String): Long? = cacheBytes
        }

        val logs = mutableListOf<String>()
        val automation = ShizukuSettingsCacheAutomation(
            gateway = gateway,
            delayFn = { ms -> nowMs += ms },
            clockMs = { nowMs },
            onDiagnostic = { logs.add(it) }
        )

        val result = automation.runQueue("plan-retry", listOf("com.example.retry"))
        assertEquals(1, inspectCount)
        assertEquals(2, clickCount)
        assertEquals(listOf("com.example.retry"), result.clearedPackages)
        assertTrue(logs.any { it.contains("SHIZUKU-RETRY (com.example.retry)") })
    }

    @Test
    fun `aborts queue cleanly when user leaves settings`() = runTest {
        var nowMs = 0L
        var broughtToForeground = false
        val opened = mutableListOf<String>()

        val gateway = object : ShizukuUiAutomationGateway {
            override suspend fun openAppDetailsSettings(packageName: String): Boolean {
                opened.add(packageName)
                return true
            }

            override suspend fun executeStep(stepAction: String): String =
                "LEFT_SETTINGS;pkg=com.google.android.apps.nexuslauncher"

            override suspend fun bringAppToForeground(): Boolean {
                broughtToForeground = true
                return true
            }

            override suspend fun readCacheBytes(packageName: String): Long? = 30_000_000L
        }

        val automation = ShizukuSettingsCacheAutomation(
            gateway = gateway,
            delayFn = { ms -> nowMs += ms },
            clockMs = { nowMs },
            onDiagnostic = {}
        )

        val result = automation.runQueue("plan-abort", listOf("com.example.a", "com.example.b"))
        assertTrue(result.abortedByUser)
        assertFalse(broughtToForeground)
        assertEquals(listOf("com.example.a"), opened)
        assertEquals(listOf("com.example.a", "com.example.b"), result.failedPackages)
    }

    @Test
    fun `records already empty without tapping when preCache or disabled button reports empty`() = runTest {
        var nowMs = 0L
        val stepsCalled = mutableListOf<String>()
        var broughtToForeground = false

        val gateway = object : ShizukuUiAutomationGateway {
            override suspend fun openAppDetailsSettings(packageName: String): Boolean = true
            override suspend fun executeStep(stepAction: String): String {
                stepsCalled.add(stepAction)
                return when (stepAction) {
                    "OPEN_STORAGE" -> "TAPPED_STORAGE;x=500;y=1200"
                    "CLICK_CLEAR_CACHE" -> "ALREADY_EMPTY"
                    else -> "ERROR"
                }
            }

            override suspend fun bringAppToForeground(): Boolean {
                broughtToForeground = true
                return true
            }

            override suspend fun readCacheBytes(packageName: String): Long? = when (packageName) {
                "com.example.zero" -> 0L
                else -> 12_000L
            }
        }

        val automation = ShizukuSettingsCacheAutomation(
            gateway = gateway,
            delayFn = { ms -> nowMs += ms },
            clockMs = { nowMs },
            onDiagnostic = {}
        )

        val result = automation.runQueue(
            "plan-empty",
            listOf("com.example.zero", "com.example.disabled")
        )
        assertTrue(broughtToForeground)
        assertEquals(listOf("com.example.zero", "com.example.disabled"), result.alreadyEmptyPackages)
        assertTrue(result.clearedPackages.isEmpty())
        assertTrue(result.failedPackages.isEmpty())
        assertEquals(listOf("OPEN_STORAGE", "CLICK_CLEAR_CACHE"), stepsCalled)
    }
}

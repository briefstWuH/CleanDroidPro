package de.cleandroid.pro.accessibility

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityCacheAutomationBusTest {

    @After
    fun tearDown() {
        AccessibilityCacheAutomationBus.abort(abortedByUser = false)
        AccessibilityCacheAutomationBus.setServiceConnected(false)
    }

    @Test
    fun `refuses queue when service disconnected and completes multi-app queue deterministically`() = runTest {
        AccessibilityCacheAutomationBus.setServiceConnected(false)
        assertFalse(AccessibilityCacheAutomationBus.startQueue("p0", listOf("com.example.a")))

        AccessibilityCacheAutomationBus.setServiceConnected(true)
        assertTrue(
            AccessibilityCacheAutomationBus.startQueue(
                "p1",
                listOf("com.example.a", "com.example.b", "com.example.a", "com.example.c")
            )
        )

        val resultDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            AccessibilityCacheAutomationBus.completedResults.first()
        }
        val initial = AccessibilityCacheAutomationBus.activeSession.value!!
        assertEquals(listOf("com.example.a", "com.example.b", "com.example.c"), initial.packages)
        assertEquals("com.example.a", initial.currentPackage)

        assertEquals(
            "com.example.b",
            AccessibilityCacheAutomationBus.recordPackageOutcome(
                "com.example.a",
                AccessibilityCacheAutomationBus.PackageOutcome.CLEARED
            )
        )
        assertEquals(
            "com.example.c",
            AccessibilityCacheAutomationBus.recordPackageOutcome(
                "com.example.b",
                AccessibilityCacheAutomationBus.PackageOutcome.ALREADY_EMPTY
            )
        )
        assertNull(
            AccessibilityCacheAutomationBus.recordPackageOutcome(
                "com.example.c",
                AccessibilityCacheAutomationBus.PackageOutcome.FAILED
            )
        )
        assertNull(AccessibilityCacheAutomationBus.activeSession.value)

        val completed = resultDeferred.await()
        assertEquals("p1", completed.planId)
        assertEquals(listOf("com.example.a"), completed.clearedPackages)
        assertEquals(listOf("com.example.b"), completed.alreadyEmptyPackages)
        assertEquals(listOf("com.example.c"), completed.failedPackages)
        assertFalse(completed.abortedByUser)
    }

    @Test
    fun `abort marks remaining packages as failed and sets abortedByUser`() = runTest {
        AccessibilityCacheAutomationBus.setServiceConnected(true)
        assertTrue(
            AccessibilityCacheAutomationBus.startQueue(
                "p2",
                listOf("com.example.one", "com.example.two", "com.example.three")
            )
        )

        val resultDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            AccessibilityCacheAutomationBus.completedResults.first()
        }
        assertEquals(
            "com.example.two",
            AccessibilityCacheAutomationBus.recordPackageOutcome(
                "com.example.one",
                AccessibilityCacheAutomationBus.PackageOutcome.CLEARED
            )
        )
        AccessibilityCacheAutomationBus.abort(abortedByUser = true)

        val aborted = resultDeferred.await()
        assertEquals("p2", aborted.planId)
        assertTrue(aborted.abortedByUser)
        assertEquals(listOf("com.example.one"), aborted.clearedPackages)
        assertEquals(listOf("com.example.two", "com.example.three"), aborted.failedPackages)
        assertNull(AccessibilityCacheAutomationBus.activeSession.value)
    }
}

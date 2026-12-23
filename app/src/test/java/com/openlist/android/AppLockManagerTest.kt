package com.openlist.android

import com.openlist.android.core.model.AppSettings
import com.openlist.android.service.AppLockManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppLockManagerTest {

    @Test
    fun testNestedEncryptedSubdirectoriesPreserveStateAndZeroCallbacks() = runTest {
        val privacyFlagTransitions = mutableListOf<Boolean>()
        var scrubCalls = 0
        val manager = AppLockManager(
            onLockMemoryScrub = { scrubCalls++ },
            onPrivacyFlagChanged = { privacyFlagTransitions.add(it) },
        )

        val lockedEmissions = mutableListOf<Boolean>()
        val shieldEmissions = mutableListOf<Boolean>()

        val lockedJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.isLocked.collect { lockedEmissions.add(it) }
        }
        val shieldJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.isPrivacyShieldActive.collect { shieldEmissions.add(it) }
        }

        // Initial StateFlow emissions only (false, false)
        assertEquals(listOf(false), lockedEmissions)
        assertEquals(listOf(false), shieldEmissions)
        assertFalse(manager.isViewingEncryptedContent)

        // Nested encrypted navigation: push A -> push B -> dispose A -> push C -> dispose B -> dispose C
        manager.setEncryptedContentActive(true, "token-A")
        assertTrue(manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(true, "token-B")
        assertTrue(manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(false, "token-A")
        assertTrue("Still viewing B after A disposed", manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(true, "token-C")
        assertTrue(manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(false, "token-B")
        assertTrue("Still viewing C after B disposed", manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(false, "token-C")
        assertFalse("Last token removed -> no longer viewing encrypted content", manager.isViewingEncryptedContent)

        // Zero changes to isLocked or isPrivacyShieldActive during entire nested navigation
        assertEquals("isLocked must emit zero changes during nested nav", listOf(false), lockedEmissions)
        assertEquals("isPrivacyShieldActive must emit zero changes during nested nav", listOf(false), shieldEmissions)
        assertEquals(0, scrubCalls)

        // Privacy flag transitions cleanly once on enter (true) and once on full exit (false)
        assertEquals(listOf(true, false), privacyFlagTransitions)

        lockedJob.cancel()
        shieldJob.cancel()
    }

    @Test
    fun testIdempotentTokenAddRemoveAndLockMemoryScrubCallback() {
        var scrubCount = 0
        val privacyFlags = mutableListOf<Boolean>()
        val manager = AppLockManager(
            onLockMemoryScrub = { scrubCount++ },
            onPrivacyFlagChanged = { privacyFlags.add(it) },
        )

        // Empty token is ignored
        manager.setEncryptedContentActive(true, "")
        assertFalse(manager.isViewingEncryptedContent)

        // Duplicate add is idempotent: one remove clears it
        manager.setEncryptedContentActive(true, "vault-token-1")
        manager.setEncryptedContentActive(true, "vault-token-1")
        assertTrue(manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(false, "vault-token-1")
        assertFalse(manager.isViewingEncryptedContent)

        // Duplicate remove and removing unknown token are idempotent no-ops
        manager.setEncryptedContentActive(false, "vault-token-1")
        manager.setEncryptedContentActive(false, "never-added-token")
        assertFalse(manager.isViewingEncryptedContent)
        assertEquals(listOf(true, false), privacyFlags)

        // Backgrounding with appLockEnabled = true locks app and fires onLockMemoryScrub
        assertEquals(0, scrubCount)
        manager.onAppBackgrounded(AppSettings(appLockEnabled = true))
        assertTrue(manager.isLocked.value)
        assertFalse(manager.isPrivacyShieldActive.value)
        assertEquals(1, scrubCount)

        // Unlock resets lock state
        manager.unlockForTest()
        assertFalse(manager.isLocked.value)
        assertFalse(manager.isPrivacyShieldActive.value)

        // Backgrounding while viewing encrypted content with appLockEnabled=false & protectSwitcher=true
        // activates privacy shield without locking or firing memory scrub
        manager.setEncryptedContentActive(true, "vault-token-2")
        manager.onAppBackgrounded(
            AppSettings(
                appLockEnabled = false,
                protectSwitcherSnapshotInCrypt = true,
            )
        )
        assertFalse(manager.isLocked.value)
        assertTrue(manager.isPrivacyShieldActive.value)
        assertEquals(1, scrubCount)

        // Resuming clears privacy shield
        manager.onAppResumed(
            AppSettings(
                appLockEnabled = false,
                protectSwitcherSnapshotInCrypt = true,
            )
        )
        assertFalse(manager.isPrivacyShieldActive.value)

        // Initial lock sync
        manager.syncInitialEnabled(true)
        assertTrue(manager.isLocked.value)
        manager.syncInitialEnabled(false)
        assertFalse(manager.isLocked.value)
    }
}

package com.hipotv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTrustPolicyTest {
    @Test fun theAppItselfIsAlwaysAllowedEvenWhenTheSystemDoesNotCallItTrusted() {
        assertTrue(SessionTrustPolicy.allow(controllerUid = 10_123, ownUid = 10_123, trustedBySystem = false))
    }

    @Test fun controllersTheSystemTrustsAreAllowed() {
        assertTrue(SessionTrustPolicy.allow(controllerUid = 1000, ownUid = 10_123, trustedBySystem = true))
    }

    @Test fun anotherAppThatIsNotTrustedIsRefused() {
        assertFalse(SessionTrustPolicy.allow(controllerUid = 10_999, ownUid = 10_123, trustedBySystem = false))
    }
}

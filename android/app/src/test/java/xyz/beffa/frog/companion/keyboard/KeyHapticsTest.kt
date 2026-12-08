package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which way a key press buzzes ([KeyHaptics]). */
class KeyHapticsTest {
    @Test fun vibrationOffMeansNoHapticOnAnyVersion() {
        for (sdk in listOf(29, 32, 33, 35, 37)) {
            assertEquals(KeyHaptics.Path.NONE, KeyHaptics.path(vibrate = false, sdk = sdk))
            assertEquals(KeyHaptics.Path.NONE, KeyHaptics.path(vibrate = false, sdk = sdk, hasVibrator = false))
        }
    }

    @Test fun fromAndroid13APressGoesStraightToTheVibrator() {
        // So it buzzes with the system's touch feedback off, where the view's haptic does nothing.
        for (sdk in listOf(33, 34, 35, 36, 37)) assertEquals(KeyHaptics.Path.VIBRATOR, KeyHaptics.path(vibrate = true, sdk = sdk))
    }

    @Test fun olderVersionsKeepTheViewsKeyboardHaptic() {
        for (sdk in 29..32) assertEquals(KeyHaptics.Path.VIEW, KeyHaptics.path(vibrate = true, sdk = sdk))
    }

    @Test fun withoutAVibratorTheViewHapticIsTheFallback() {
        assertEquals(KeyHaptics.Path.VIEW, KeyHaptics.path(vibrate = true, sdk = 35, hasVibrator = false))
    }
}

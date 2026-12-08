package xyz.beffa.frog.companion.keyboard

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.RequiresApi

/**
 * How a key press buzzes. [View.performHapticFeedback][android.view.View.performHapticFeedback] does
 * nothing while the system's "Touch feedback" setting is off, so Frog's own "Vibrate on keypress"
 * switch went silent there. From Android 13 a press goes straight to the vibrator instead, as a
 * predefined click (the effect the keyboard haptic constants play) with the
 * [VibrationAttributes.USAGE_PHYSICAL_EMULATION] usage: the system scales it by the user's
 * vibration intensity but, unlike [VibrationAttributes.USAGE_TOUCH], does not silence it with the
 * touch-feedback switch. Earlier versions keep the view's keyboard haptic. Pure, for unit tests.
 */
object KeyHaptics {
    enum class Path {
        /** Frog's vibrate setting is off (the default): no haptic at all. */
        NONE,

        /** Through the [Vibrator] ([KeyVibrator]). */
        VIBRATOR,

        /** Through the keyboard view's haptic feedback (follows the system's touch-feedback setting). */
        VIEW,
    }

    /** The first Android version whose vibrator takes [VibrationAttributes] (Android 13). */
    const val VIBRATOR_MIN_SDK = 33

    /**
     * The path for one key press with Frog's vibrate setting [vibrate] on Android [sdk], where the
     * device [hasVibrator]. Exactly one haptic per press; key releases never buzz.
     */
    fun path(vibrate: Boolean, sdk: Int, hasVibrator: Boolean = true): Path = when {
        !vibrate -> Path.NONE
        sdk >= VIBRATOR_MIN_SDK && hasVibrator -> Path.VIBRATOR
        else -> Path.VIEW
    }
}

/**
 * The device vibrator for key presses (Android 13+), with its effect and attributes made once, so
 * a press allocates nothing.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class KeyVibrator(context: Context) {
    private val vibrator: Vibrator? = context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    private val click = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
    private val attributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_PHYSICAL_EMULATION)

    val hasVibrator: Boolean = vibrator?.hasVibrator() == true

    fun click() {
        vibrator?.vibrate(click, attributes)
    }
}

package xyz.beffa.frog.companion.keyboard

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi

/**
 * How the keyboard buzzes. [View.performHapticFeedback][android.view.View.performHapticFeedback] does
 * nothing while the system's "Touch feedback" setting is off, so Frog's own "Vibrate on keypress"
 * switch went silent there. From Android 13 a haptic goes straight to the vibrator instead, as the
 * predefined effect the view's haptic constant plays ([effectFor]) with the
 * [VibrationAttributes.USAGE_PHYSICAL_EMULATION] usage: the system scales it by the user's
 * vibration intensity but, unlike [VibrationAttributes.USAGE_TOUCH], does not silence it with the
 * touch-feedback switch. That usage is also exempt from Battery Saver, which silences touch
 * haptics, so in power-save mode the view's haptic is used and the system decides as for any app.
 * Earlier versions keep the view's haptic. Pure, for unit tests.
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
    const val VIBRATOR_MIN_SDK = Build.VERSION_CODES.TIRAMISU

    /**
     * The path for one haptic with Frog's vibrate setting [vibrate] on Android [sdk], where the
     * device [hasVibrator] and is in Battery Saver when [powerSave]. Exactly one haptic per press;
     * key releases never buzz.
     */
    fun path(vibrate: Boolean, sdk: Int, hasVibrator: Boolean = true, powerSave: Boolean = false): Path = when {
        !vibrate -> Path.NONE
        sdk >= VIBRATOR_MIN_SDK && hasVibrator && !powerSave -> Path.VIBRATOR
        else -> Path.VIEW
    }

    /**
     * The predefined [VibrationEffect] the system plays for the view haptic [constant]: a heavy click
     * for a long press, a tick for cursor and trackpad steps, a click for key presses and the rest.
     */
    fun effectFor(constant: Int): Int = when (constant) {
        HapticFeedbackConstants.LONG_PRESS -> VibrationEffect.EFFECT_HEAVY_CLICK
        HapticFeedbackConstants.CLOCK_TICK, HapticFeedbackConstants.KEYBOARD_RELEASE -> VibrationEffect.EFFECT_TICK
        else -> VibrationEffect.EFFECT_CLICK
    }
}

/**
 * The device vibrator for keyboard haptics (Android 13+), with its effects and attributes made once,
 * so a haptic allocates nothing. [create] returns null on a device without a vibrator.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class KeyVibrator private constructor(private val vibrator: Vibrator) {
    private val click = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
    private val heavyClick = VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
    private val tick = VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
    private val attributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_PHYSICAL_EMULATION)

    /** Plays one of [KeyHaptics.effectFor]'s effects. */
    fun play(effect: Int) {
        vibrator.vibrate(
            when (effect) {
                VibrationEffect.EFFECT_HEAVY_CLICK -> heavyClick
                VibrationEffect.EFFECT_TICK -> tick
                else -> click
            },
            attributes,
        )
    }

    companion object {
        fun create(context: Context): KeyVibrator? =
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                ?.takeIf { it.hasVibrator() }
                ?.let { KeyVibrator(it) }
    }
}

/**
 * Plays the keyboard's haptics, on any Android version: through [KeyVibrator] where [KeyHaptics.path]
 * says so, else through the given view. The caller checks Frog's vibrate setting. The vibrator is
 * looked up on the first haptic.
 */
class KeyHapticPlayer(context: Context) {
    private val app = context.applicationContext
    private val power: PowerManager? = app.getSystemService(PowerManager::class.java)
    private val vibrator: KeyVibrator? by lazy(LazyThreadSafetyMode.NONE) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) KeyVibrator.create(app) else null
    }

    /** One haptic for the view haptic [constant], played on [view] when the vibrator is not used. */
    fun perform(view: View?, constant: Int) {
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) vibrator else null
        // isPowerSaveMode is cached by the system, and only asked where the vibrator could be used.
        val powerSave = v != null && power?.isPowerSaveMode == true
        when (KeyHaptics.path(vibrate = true, Build.VERSION.SDK_INT, hasVibrator = v != null, powerSave = powerSave)) {
            KeyHaptics.Path.VIBRATOR ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) v?.play(KeyHaptics.effectFor(constant))
            KeyHaptics.Path.VIEW -> view?.performHapticFeedback(constant)
            KeyHaptics.Path.NONE -> Unit
        }
    }
}

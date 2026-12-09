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

    /** Where [play] sends a haptic: the device's vibrator ([KeyVibrator]) or the view's haptic feedback. */
    interface Output {
        /** Whether the device has a vibrator; the first call may look it up. */
        fun hasVibrator(): Boolean
        fun isPowerSave(): Boolean
        fun vibrate(effect: Int)
        fun viewHaptic(constant: Int)
    }

    /**
     * Plays one haptic for the view haptic [constant] with Frog's vibrate setting [vibrate] on Android
     * [sdk], through [output] along [path]. With the setting off (the default) nothing at all is asked of
     * [output]: no vibrator is looked up or called, no view haptic played.
     */
    fun play(vibrate: Boolean, sdk: Int, constant: Int, output: Output) {
        if (!vibrate) return
        val hasVibrator = sdk >= VIBRATOR_MIN_SDK && output.hasVibrator()
        // Battery Saver is asked only where the vibrator could be used (the system caches it).
        val powerSave = hasVibrator && output.isPowerSave()
        when (path(vibrate = true, sdk, hasVibrator, powerSave)) {
            Path.VIBRATOR -> output.vibrate(effectFor(constant))
            Path.VIEW -> output.viewHaptic(constant)
            Path.NONE -> Unit
        }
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
 * says so, else through the given view, and nothing while Frog's vibrate setting is off
 * ([KeyHaptics.play]). The vibrator is looked up on the first haptic played. Allocates nothing per haptic.
 * UI thread only.
 */
class KeyHapticPlayer internal constructor(private val sdk: Int, private val output: KeyHaptics.Output) {
    constructor(context: Context) : this(Build.VERSION.SDK_INT, DeviceOutput(context.applicationContext))

    /** The device side, when this plays on the real device; it takes the view a haptic falls back to. */
    private val device = output as? DeviceOutput

    /**
     * One haptic for the view haptic [constant] with Frog's vibrate setting [vibrate], played on [view] when
     * the vibrator is not used.
     */
    fun perform(view: View?, constant: Int, vibrate: Boolean) {
        device?.view = view
        KeyHaptics.play(vibrate, sdk, constant, output)
        device?.view = null
    }

    private class DeviceOutput(private val app: Context) : KeyHaptics.Output {
        private val power: PowerManager? = app.getSystemService(PowerManager::class.java)
        private val vibrator: KeyVibrator? by lazy(LazyThreadSafetyMode.NONE) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) KeyVibrator.create(app) else null
        }

        /** The view the haptic being played falls back to; set only during [perform]. */
        var view: View? = null

        override fun hasVibrator(): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && vibrator != null
        override fun isPowerSave(): Boolean = power?.isPowerSaveMode == true
        override fun vibrate(effect: Int) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) vibrator?.play(effect)
        }
        override fun viewHaptic(constant: Int) {
            view?.performHapticFeedback(constant)
        }
    }

    companion object {
        private var shared: KeyHapticPlayer? = null

        /**
         * The one player the keyboard's panels, strip, menus and frames share ([keyHaptic]), made on first
         * use on [context]'s application context. UI thread only.
         */
        fun shared(context: Context): KeyHapticPlayer = shared ?: KeyHapticPlayer(context).also { shared = it }

        /**
         * [keyHaptic]'s routing, apart from the view so it can be unit tested: with [vibrate] off (the
         * default) it returns before [player] is even made, else plays [constant] through it on [view].
         */
        internal inline fun route(view: View?, constant: Int, vibrate: Boolean, player: () -> KeyHapticPlayer) {
            if (!vibrate) return
            player().perform(view, constant, vibrate = true)
        }
    }
}

/**
 * Every keyboard surface's tap haptic (strip, panels, menus, one-handed and floating frames, autofill
 * chips): the same path and effect as a key press ([KeyHapticPlayer], [KeyHaptics.effectFor]), so on
 * Android 13+ they buzz with the system's touch feedback off, exactly as the keys do. Nothing at all
 * while [vibrate], Frog's vibrate setting, is off (the default).
 */
fun View.keyHaptic(constant: Int, vibrate: Boolean) {
    KeyHapticPlayer.route(this, constant, vibrate) { KeyHapticPlayer.shared(context) }
}

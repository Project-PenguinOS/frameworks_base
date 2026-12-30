/*
 *
 *  * Copyright (C) 2023 The Android Open Source Project
 *  *
 *  * Licensed under the Apache License, Version 2.0 (the "License");
 *  * you may not use this file except in compliance with the License.
 *  * You may obtain a copy of the License at
 *  *
 *  *      http://www.apache.org/licenses/LICENSE-2.0
 *  *
 *  * Unless required by applicable law or agreed to in writing, software
 *  * distributed under the License is distributed on an "AS IS" BASIS,
 *  * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  * See the License for the specific language governing permissions and
 *  * limitations under the License.
 *
 *
 */
package com.android.systemui.keyguard.ui.view

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.DeadObjectException
import android.util.Log
import android.view.View
import com.android.systemui.clocks.ClockStyle
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.keyguard.domain.interactor.InWindowLauncherUnlockAnimationInteractor
import com.android.systemui.keyguard.domain.interactor.KeyguardClockInteractor
import com.android.systemui.keyguard.shared.model.ClockSize
import com.android.systemui.keyguard.ui.binder.InWindowLauncherAnimationViewBinder
import com.android.systemui.keyguard.ui.viewmodel.InWindowLauncherAnimationViewModel
import com.android.systemui.penguin.LockscreenClockFace
import com.android.systemui.shared.system.smartspace.ILauncherUnlockAnimationController
import com.android.systemui.shared.system.smartspace.ISysuiUnlockAnimationController
import com.android.systemui.shared.system.smartspace.SmartspaceState
import java.util.Optional
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope

private val TAG = InWindowLauncherUnlockAnimationManager::class.simpleName
private const val UNLOCK_ANIMATION_DURATION = 633L
private const val UNLOCK_START_DELAY = 100L
private const val HANDOFF_TIMEOUT_MS = 150L

/**
 * Handles interactions between System UI and Launcher related to the in-window unlock animation.
 *
 * Launcher registers its unlock controller with us here, and we use that to prepare for and start
 * the unlock animation.
 */
@SysUISingleton
class InWindowLauncherUnlockAnimationManager
@Inject
constructor(
    val interactor: InWindowLauncherUnlockAnimationInteractor,
    val viewModel: InWindowLauncherAnimationViewModel,
    @Application val scope: CoroutineScope,
    clockFace: Optional<LockscreenClockFace>,
    private val clockInteractor: KeyguardClockInteractor,
) : ISysuiUnlockAnimationController.Stub() {
    private val clockFace = clockFace.orElse(null)

    private var handedOffClock: View? = null
    private var handedOffCustomClock: ClockStyle? = null
    private var handedOffAlpha = 1f
    private val main = Handler(Looper.getMainLooper())
    private val hideHandedOff = Runnable { handedOffClock?.alpha = 0f }

    private var launcherAnimationBound = false

    /**
     * The smartspace view on the lockscreen. This is used to perform the shared element animation
     * between the lockscreen smartspace and the launcher one.
     */
    var lockscreenSmartspace: View? = null

    private var launcherAnimationController: ILauncherUnlockAnimationController? = null

    init {
        this.clockFace?.launcherLink =
            object : LockscreenClockFace.LauncherLink {
                override fun requestClock(): Boolean {
                    val launcher = launcherAnimationController ?: return false
                    return try {
                        launcher.dispatchSmartspaceStateToSysui()
                        true
                    } catch (e: android.os.RemoteException) {
                        false
                    }
                }

                override fun setClockHidden(hidden: Boolean) {
                    try {
                        launcherAnimationController?.setSmartspaceVisibility(
                            if (hidden) View.INVISIBLE else View.VISIBLE
                        )
                    } catch (e: android.os.RemoteException) {
                        Log.e(TAG, "Failed to hide the launcher clock", e)
                    }
                }
            }
    }

    /**
     * Whether we've called [ILauncherUnlockAnimationController.prepareForUnlock], and have *not*
     * subsequently called [ILauncherUnlockAnimationController.playUnlockAnimation] or
     * [ILauncherUnlockAnimationController.setUnlockAmount].
     */
    private var preparedForUnlock = false

    /**
     * Most recent value passed to [ILauncherUnlockAnimationController.setUnlockAmount] during this
     * unlock.
     *
     * Null if we have not set a manual unlock amount, or once [ensureUnlockedOrAnimatingUnlocked]
     * has been called.
     */
    private var manualUnlockAmount: Float? = null

    /**
     * Called from Launcher to provide us with the launcher unlock animation controller, which can
     * be used to start and update the unlock animation in the launcher process.
     */
    override fun setLauncherUnlockController(
        activityClass: String,
        launcherController: ILauncherUnlockAnimationController,
    ) {
        interactor.setLauncherActivityClass(activityClass)
        launcherAnimationController = launcherController

        // Bind once we have a launcher controller.
        if (!launcherAnimationBound) {
            launcherAnimationBound = true
            InWindowLauncherAnimationViewBinder.bind(viewModel, this, scope)
        }
    }

    /**
     * Called from the launcher process when their smartspace state updates something we should know
     * about.
     */
    override fun onLauncherSmartspaceStateUpdated(state: SmartspaceState?) {
        interactor.setLauncherSmartspaceState(state)
        // Sent once the launcher has drawn the clock's first frame.
        main.post { if (handedOffClock != null) hideNow() }
    }

    /**
     * Requests that the launcher prepare for unlock by becoming blank and optionally positioning
     * its smartspace at the same position as the lockscreen smartspace.
     *
     * This state is dangerous - the launcher will remain blank until we ask it to animate unlocked,
     * either via [playUnlockAnimation] or [setUnlockAmount]. If you don't want to get funny but bad
     * bugs titled "tiny launcher" or "Expected: launcher icons; Actual: no icons ever", be very
     * careful here.
     */
    fun prepareForUnlock() {
        launcherAnimationController?.let { launcher ->
            if (!preparedForUnlock) {
                try {
                    prepareLauncher(launcher)
                } catch (e: DeadObjectException) {
                    Log.e(TAG, "Failed to call launcher.prepareForUnlock()", e)
                    return
                }
                preparedForUnlock = true
                manualUnlockAmount = null
            }
        }
    }

    private fun prepareLauncher(launcher: ILauncherUnlockAnimationController) {
        val handoff = handoff()
        launcher.prepareForUnlock(
            handoff != null,
            handoff?.bounds ?: Rect(),
            handoff?.fontHeight ?: 0,
        )
    }

    private fun handoff(): LockscreenClockFace.Handoff? {
        val face = clockFace ?: return null
        if (!face.cosUnlock) return null
        ClockStyle.showing()?.clockView?.let { return handoff(it, 0) }
        face.handoff()?.let { return it }
        if (face.isEnabled) return null
        val large = clockInteractor.clockSize.value == ClockSize.LARGE
        val clock = clockInteractor.currentClock.value ?: return null
        return handoff((if (large) clock.largeClock else clock.smallClock).view, if (large) 0 else -1)
    }

    private fun handoff(view: View, fontHeight: Int): LockscreenClockFace.Handoff? {
        if (!view.isAttachedToWindow || !view.isShown || view.width == 0) return null
        val origin = IntArray(2).also { view.getLocationOnScreen(it) }
        var scaleX = 1f
        var scaleY = 1f
        var v: View? = view
        while (v != null) {
            scaleX *= v.scaleX
            scaleY *= v.scaleY
            v = v.parent as? View
        }
        val bounds =
            Rect(
                origin[0],
                origin[1],
                origin[0] + (view.width * scaleX).roundToInt(),
                origin[1] + (view.height * scaleY).roundToInt(),
            )
        return LockscreenClockFace.Handoff(bounds, fontHeight)
    }

    private fun handOff() {
        val face = clockFace ?: return
        ClockStyle.showing()?.let { customClock ->
            customClock.clockView?.let {
                hide(it)
                handedOffCustomClock = customClock
                return
            }
        }
        if (face.isEnabled) {
            face.onHandedOff()
            return
        }
        val clock = clockInteractor.currentClock.value ?: return
        val view =
            (if (clockInteractor.clockSize.value == ClockSize.LARGE) clock.largeClock
                else clock.smallClock)
                .view
        hide(view)
    }

    private fun hide(view: View) {
        if (handedOffClock == null) handedOffAlpha = view.alpha
        handedOffClock = view
        main.removeCallbacks(hideHandedOff)
        main.postDelayed(hideHandedOff, HANDOFF_TIMEOUT_MS)
    }

    private fun hideNow() {
        main.removeCallbacks(hideHandedOff)
        hideHandedOff.run()
    }

    private fun restoreClock() {
        main.removeCallbacks(hideHandedOff)
        handedOffClock?.alpha = handedOffAlpha
        // Opacity/doze state may have changed while the launcher owned the clock.
        handedOffCustomClock?.restoreAfterHandoff()
        handedOffClock = null
        handedOffCustomClock = null
        clockFace?.onHandoffFinished()
    }

    /** Ensures that the launcher is either fully visible, or animating to be fully visible. */
    fun ensureUnlockedOrAnimatingUnlocked() {
        val preparedButDidNotStartAnimation =
            preparedForUnlock && !interactor.startedUnlockAnimation.value
        val manualUnlockSetButNotFullyVisible =
            manualUnlockAmount != null && manualUnlockAmount != 1f

        if (preparedButDidNotStartAnimation) {
            Log.e(
                TAG,
                "Called prepareForUnlock(), but not playUnlockAnimation(). " +
                    "Failing-safe by calling setUnlockAmount(1f)",
            )
            setUnlockAmount(1f, forceIfAnimating = true)
        } else if (manualUnlockSetButNotFullyVisible) {
            Log.e(
                TAG,
                "Unlock has ended, but manual unlock amount != 1f. " +
                    "Failing-safe by calling setUnlockAmount(1f)",
            )
            setUnlockAmount(1f, forceIfAnimating = true)
        }

        manualUnlockAmount = null // Un-set the manual unlock amount as we're now visible.
    }

    /**
     * Asks launcher to play the in-window unlock animation with the specified parameters.
     *
     * Once this is called, we're no longer [preparedForUnlock] as unlock is underway.
     */
    fun playUnlockAnimation(
        unlocked: Boolean,
        duration: Long = UNLOCK_ANIMATION_DURATION,
        startDelay: Long = UNLOCK_START_DELAY,
    ) {
        if (unlocked && interactor.startedUnlockAnimation.value) return
        val handoff = handoff() != null
        val alreadyPrepared = preparedForUnlock
        Log.d(TAG, "playUnlockAnimation: clock handoff=$handoff")
        if (!preparedForUnlock && handoff) {
            prepareForUnlock()
        }
        if (preparedForUnlock) {
            try {
                launcherAnimationController?.let { launcher ->
                    if (handoff) {
                        if (alreadyPrepared) prepareLauncher(launcher)
                        handOff()
                    }
                    launcher.playUnlockAnimation(unlocked, duration, startDelay)
                    interactor.setStartedUnlockAnimation(true)
                }
            } catch (e: DeadObjectException) {
                Log.e(TAG, "Failed to call launcher.playUnlockAnimation()", e)
            }
        } else {
            Log.e(TAG, "Attempted to call playUnlockAnimation() before prepareToUnlock().")
        }

        preparedForUnlock = false
    }

    /**
     * Clears the played unlock animation flag. Since we don't have access to an onAnimationEnd
     * event for the launcher animation (since it's in a different process), this is called whenever
     * the transition to GONE ends or the surface becomes unavailable. In both cases, we'd need to
     * play the animation next time we unlock.
     */
    fun clearStartedUnlockAnimation() {
        restoreClock()
        interactor.setStartedUnlockAnimation(false)
    }

    /**
     * Manually sets the unlock amount on launcher. This is used to explicitly set us to fully
     * unlocked, or to manually control the animation (such as during a swipe to unlock).
     *
     * Once this is called, we're no longer [preparedForUnlock] since the Launcher icons are not
     * configured to be invisible for the start of the unlock animation.
     */
    fun setUnlockAmount(amount: Float, forceIfAnimating: Boolean) {
        preparedForUnlock = false

        launcherAnimationController?.let {
            manualUnlockAmount = amount

            try {
                it.setUnlockAmount(amount, forceIfAnimating)
            } catch (e: DeadObjectException) {
                Log.e(TAG, "DeadObjectException in setUnlockAmount($amount, $forceIfAnimating)", e)
            }
        }
    }
}

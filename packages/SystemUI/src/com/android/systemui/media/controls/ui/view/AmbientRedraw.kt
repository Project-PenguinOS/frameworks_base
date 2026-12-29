/*
 * Copyright (C) 2026 PenguinOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.media.controls.ui.view

import android.os.SystemClock
import android.view.View

/** Redraws a slow, endless animation about 30 times a second instead of on every panel refresh. */
class AmbientRedraw(private val view: View) {
    private val redraw = Runnable { view.invalidate() }

    fun schedule() {
        view.removeCallbacks(redraw)
        view.postDelayed(redraw, untilNextFrame())
    }

    companion object {
        const val FRAME_MS = 33L

        /** All ambient animations share one beat, so that they redraw in the same frames. */
        fun untilNextFrame(): Long = FRAME_MS - SystemClock.uptimeMillis() % FRAME_MS
    }
}

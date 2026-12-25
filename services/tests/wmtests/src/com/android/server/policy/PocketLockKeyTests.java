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

package com.android.server.policy;

import static com.android.server.policy.PhoneWindowManager.isKeyAllowedInPocket;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.KeyEvent;

import org.junit.Test;

/**
 * Build/Install/Run:
 * atest WmTests:PocketLockKeyTests
 */
public class PocketLockKeyTests {
    @Test
    public void volumeKeys_screenOn_onlyWithMusic() {
        assertFalse(isKeyAllowedInPocket(KeyEvent.KEYCODE_VOLUME_DOWN, true, false));
        assertTrue(isKeyAllowedInPocket(KeyEvent.KEYCODE_VOLUME_DOWN, true, true));
        assertTrue(isKeyAllowedInPocket(KeyEvent.KEYCODE_VOLUME_DOWN, false, false));
    }

    @Test
    public void powerPasses_wakeKeyDoesNot() {
        assertTrue(isKeyAllowedInPocket(KeyEvent.KEYCODE_POWER, true, false));
        assertFalse(isKeyAllowedInPocket(KeyEvent.KEYCODE_WAKEUP, false, true));
    }
}

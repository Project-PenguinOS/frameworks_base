/*
 * Copyright (C) 2027 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.settingslib.bluetooth;

import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import com.android.settingslib.utils.ThreadUtils;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Galaxy watches don't report their battery over Bluetooth, only through their own app. */
final class GalaxyWatchBattery {
    private static final String TAG = "GalaxyWatchBattery";

    /** Both the action of the provider and the permission to read it. */
    private static final String PROVIDER =
            "com.samsung.android.companionservice.BATTERY_INFO_PROVIDER";

    private static final long MAX_AGE_MILLIS = 30_000;
    private static final long ANSWER_MILLIS = 3_000;
    private static final long STALE_MILLIS = 10 * 60_000;

    private static final Map<String, Integer> sLevels = new ConcurrentHashMap<>();
    private static final Map<String, Long> sReadAt = new ConcurrentHashMap<>();

    private GalaxyWatchBattery() {}

    /** The last known level. Reads it again in the background when that was a while ago. */
    static int getLevel(Context context, CachedBluetoothDevice cachedDevice) {
        final BluetoothDevice device = cachedDevice.getDevice();
        final BluetoothClass type = device.getBluetoothClass();
        if (type == null
                || type.getMajorDeviceClass() != BluetoothClass.Device.Major.WEARABLE
                || !device.isConnected()
                || context.checkSelfPermission(PROVIDER) != PackageManager.PERMISSION_GRANTED) {
            return BluetoothDevice.BATTERY_LEVEL_UNKNOWN;
        }
        final String address = device.getAddress();
        final long now = SystemClock.elapsedRealtime();
        final Long readAt = sReadAt.get(address);
        if (readAt == null || now - readAt > MAX_AGE_MILLIS) {
            sReadAt.put(address, now);
            ThreadUtils.postOnBackgroundThread(() -> update(context, cachedDevice, true));
        }
        return sLevels.getOrDefault(address, BluetoothDevice.BATTERY_LEVEL_UNKNOWN);
    }

    private static void update(Context context, CachedBluetoothDevice cachedDevice, boolean ask) {
        final String address = cachedDevice.getAddress();
        boolean asked = false;
        for (ResolveInfo found : context.getPackageManager()
                .queryIntentContentProviders(new Intent(PROVIDER), 0)) {
            final Uri uri = Uri.parse("content://" + found.providerInfo.authority.split(";")[0]);
            try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
                boolean fresh = false;
                while (cursor != null && cursor.moveToNext()) {
                    if (!address.equalsIgnoreCase(
                            cursor.getString(cursor.getColumnIndexOrThrow("_btAddress")))) {
                        continue;
                    }
                    final int level = cursor.getInt(cursor.getColumnIndexOrThrow("Level"));
                    if (level < 0 || level > 100) continue;
                    fresh = System.currentTimeMillis()
                            - cursor.getLong(cursor.getColumnIndexOrThrow("Time")) < STALE_MILLIS;
                    final Integer previous = sLevels.put(address, level);
                    if (previous == null || previous != level) {
                        ThreadUtils.postOnMainThread(cachedDevice::dispatchAttributesChanged);
                    }
                }
                if (!fresh && ask) {
                    context.getContentResolver().call(uri, "refresh_info", null, null);
                    asked = true;
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "No battery level from " + uri, e);
            }
        }
        if (asked) {
            ThreadUtils.getUiThreadHandler().postDelayed(
                    () -> ThreadUtils.postOnBackgroundThread(
                            () -> update(context, cachedDevice, false)),
                    ANSWER_MILLIS);
        }
    }
}

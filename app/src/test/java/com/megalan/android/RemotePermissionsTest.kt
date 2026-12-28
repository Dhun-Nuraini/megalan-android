package com.megalan.android

import com.megalan.android.core.*
import org.junit.Assert.*
import org.junit.Test

class RemotePermissionsTest {
    @Test fun androidToAndroidIsViewOnly() {
        assertTrue(RemotePermissions.allowed(DeviceKind.ANDROID, DeviceKind.ANDROID, RemoteCapability.VIEW_SCREEN))
        assertFalse(RemotePermissions.allowed(DeviceKind.ANDROID, DeviceKind.ANDROID, RemoteCapability.SEND_INPUT))
    }
    @Test fun bothPlatformsCanViewEachOther() {
        for (a in DeviceKind.values()) for (b in DeviceKind.values())
            assertTrue(RemotePermissions.allowed(a, b, RemoteCapability.VIEW_SCREEN))
    }
    @Test fun windowsToAndroidInputNeedsAndroidGrant() {
        assertTrue(RemotePermissions.allowed(DeviceKind.WINDOWS, DeviceKind.ANDROID, RemoteCapability.SEND_INPUT))
        assertTrue(RemotePermissions.requiresAndroidUserGrant(DeviceKind.WINDOWS, DeviceKind.ANDROID, RemoteCapability.SEND_INPUT))
        assertFalse(RemotePermissions.requiresAndroidUserGrant(DeviceKind.ANDROID, DeviceKind.WINDOWS, RemoteCapability.SEND_INPUT))
    }
}

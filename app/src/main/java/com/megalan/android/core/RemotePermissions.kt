package com.megalan.android.core

/** Explicit capability policy for remote sessions. A view grant never implies an input grant. */
enum class DeviceKind { ANDROID, WINDOWS }
enum class RemoteCapability { VIEW_SCREEN, SEND_INPUT }

object RemotePermissions {
    fun allowed(controller: DeviceKind, target: DeviceKind, capability: RemoteCapability): Boolean = when (capability) {
        RemoteCapability.VIEW_SCREEN -> true
        RemoteCapability.SEND_INPUT -> when (controller to target) {
            DeviceKind.ANDROID to DeviceKind.ANDROID -> false
            DeviceKind.ANDROID to DeviceKind.WINDOWS -> true
            DeviceKind.WINDOWS to DeviceKind.ANDROID -> true // only after Android system/user grant
            DeviceKind.WINDOWS to DeviceKind.WINDOWS -> true
            else -> false
        }
    }

    fun requiresTargetApproval() = true
    fun requiresAndroidUserGrant(controller: DeviceKind, target: DeviceKind, capability: RemoteCapability) =
        controller == DeviceKind.WINDOWS && target == DeviceKind.ANDROID && capability == RemoteCapability.SEND_INPUT
}

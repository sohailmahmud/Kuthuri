@file:OptIn(ExperimentalForeignApi::class)

package app.kuthuri.shared

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryState
import platform.UIKit.UIDeviceBatteryStateDidChangeNotification
import platform.darwin.dispatch_get_main_queue

/** Watches the connection and the charger. Create it on the main thread. */
class DeviceConditions {
    private val mutableState = MutableStateFlow(Conditions(isOnline = false, isUnmetered = false, isCharging = isCharging()))
    val state: StateFlow<Conditions> = mutableState

    // Has to be kept, or it stops.
    private val monitor = nw_path_monitor_create()

    init {
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_set_update_handler(monitor) { path ->
            val isOnline = nw_path_get_status(path) == nw_path_status_satisfied
            // Expensive is mobile data or a personal hotspot. Constrained is Low Data Mode, which the user chose.
            val isUnmetered = isOnline && !nw_path_is_expensive(path) && !nw_path_is_constrained(path)
            mutableState.update { it.copy(isOnline = isOnline, isUnmetered = isUnmetered) }
        }
        nw_path_monitor_start(monitor)
        NSNotificationCenter.defaultCenter.addObserverForName(
            UIDeviceBatteryStateDidChangeNotification, null, NSOperationQueue.mainQueue,
        ) { _ -> mutableState.update { it.copy(isCharging = isCharging()) } }
    }

    private fun isCharging(): Boolean {
        val device = UIDevice.currentDevice
        device.batteryMonitoringEnabled = true
        return device.batteryState == UIDeviceBatteryState.UIDeviceBatteryStateCharging ||
            device.batteryState == UIDeviceBatteryState.UIDeviceBatteryStateFull
    }
}

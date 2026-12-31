// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Whether the phone can reach the internet: its default network, checked by Android itself
 * (validated), so Wi-Fi with no way out counts as offline. Coming back counts at once; going away
 * waits a moment, so the hand-over from Wi-Fi to mobile data never flips the app to offline.
 */
class Connection(context: Context, private val scope: CoroutineScope) {
  private val manager = context.getSystemService(ConnectivityManager::class.java)
  private val _online = MutableStateFlow(manager.activeNetwork?.let(manager::getNetworkCapabilities).reaches())
  val online: StateFlow<Boolean> = _online
  private var leaving: Job? = null

  fun start() {
    manager.registerDefaultNetworkCallback(
      object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = set(capabilities.reaches())

        override fun onLost(network: Network) = set(false)
      }
    )
  }

  private fun set(reaches: Boolean) {
    scope.launch {
      leaving?.cancel()
      if (reaches) _online.value = true
      else if (_online.value)
        leaving =
          launch {
            delay(GRACE_MS)
            _online.value = false
          }
    }
  }

  private fun NetworkCapabilities?.reaches() =
    this != null && hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

  companion object {
    private const val GRACE_MS = 2_500L
  }
}

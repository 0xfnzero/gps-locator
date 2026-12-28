package com.gpsupdater.app.location

import android.content.Context
import android.location.Location
import android.util.Log
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks

/** Optional Play services output. Service calls and task callbacks run on the main thread. */
internal class FusedMockProvider private constructor(private val client: FusedLocationProviderClient) {
    private var enabled = false
    private var closed = false
    private var pending: Location? = null

    init {
        setMockMode(true).addOnCompleteListener { task ->
            if (closed) return@addOnCompleteListener
            if (task.isSuccessful) {
                enabled = true
                pending?.let(::publish)
                pending = null
            } else {
                fallback(task.exception)
            }
        }
    }

    fun publish(location: Location) {
        if (closed) return
        if (!enabled) {
            // A route can advance while Play services connects. Only send the latest fix.
            pending = location
            return
        }
        val fused = Location(location).apply { provider = "fused" }
        try {
            client.setMockLocation(fused).addOnFailureListener(::fallback)
        } catch (error: SecurityException) {
            fallback(error)
        }
    }

    private fun fallback(error: Exception?) {
        if (closed) return
        Log.w(TAG, "Fused mock location unavailable, continuing with Android providers", error)
        close()
    }

    private fun setMockMode(active: Boolean): Task<Void> = try {
        client.setMockMode(active)
    } catch (error: SecurityException) {
        Tasks.forException(error)
    }

    fun close() {
        if (closed) return
        closed = true
        pending = null
        // Queue the reset on the same client even if enabling mock mode is still in flight.
        setMockMode(false).addOnFailureListener { Log.w(TAG, "Could not reset fused mock mode", it) }
    }

    companion object {
        private const val TAG = "FusedMockProvider"

        fun open(context: Context): FusedMockProvider? = try {
            val status = GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context)
            if (status == ConnectionResult.SUCCESS) {
                FusedMockProvider(LocationServices.getFusedLocationProviderClient(context))
            } else null
        } catch (error: RuntimeException) {
            Log.w(TAG, "Play services unavailable, continuing with Android providers", error)
            null
        }
    }
}

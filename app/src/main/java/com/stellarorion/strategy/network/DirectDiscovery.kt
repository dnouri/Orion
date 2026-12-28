package com.stellarorion.strategy.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.util.concurrent.atomic.AtomicLong

object DirectNetAndroid {
    const val SERVICE_TYPE = "_orion4x2._tcp."
    const val DEFAULT_ROOM_NAME = "Orion Direct"
    const val MAX_DISCOVERED_HOSTS = 32
}

/** Advertises only a cosmetic label and a concrete port after the table is listening. */
class DirectGameAdvertiser(context: Context) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val generations = AtomicLong()
    private var registrationListener: NsdManager.RegistrationListener? = null

    fun register(port: Int, roomName: String) {
        require(port in 1..65535)
        unregister()
        val generation = generations.incrementAndGet()
        val sanitized = roomName.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }
            .trim().take(20).ifBlank { DirectNetAndroid.DEFAULT_ROOM_NAME }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                if (generations.get() == generation) Log.i("OrionNSD", "Direct table advertised")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                if (generations.get() == generation) Log.w("OrionNSD", "Registration failed: $errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = listener
        val serviceInfo = NsdServiceInfo().apply {
            setServiceName(sanitized)
            setServiceType(DirectNetAndroid.SERVICE_TYPE)
            setPort(port)
        }
        try {
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: SecurityException) {
            registrationListener = null
            Log.w("OrionNSD", "Advertising permission was denied")
        }
    }

    fun unregister() {
        generations.incrementAndGet()
        registrationListener?.let { listener ->
            try {
                nsdManager.unregisterService(listener)
            } catch (_: SecurityException) {
                Log.w("OrionNSD", "Advertising cleanup was denied")
            }
            registrationListener = null
        }
    }
}

/** Resolves bounded, unverified discovery hints. These callbacks never join a table. */
class DirectGameDiscovery(context: Context) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val generations = AtomicLong()
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val known = mutableSetOf<String>()
    private val resolving = mutableSetOf<String>()

    fun start(onFound: (DiscoveredHost) -> Unit, onLost: (String) -> Unit) {
        stop()
        val generation = generations.incrementAndGet()
        synchronized(known) {
            known.clear()
            resolving.clear()
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                if (generations.get() == generation) Log.i("OrionNSD", "Direct scan started")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                if (generations.get() == generation) Log.w("OrionNSD", "Scan start failed: $errorCode")
            }

            override fun onServiceFound(info: NsdServiceInfo) {
                if (generations.get() != generation ||
                    !info.serviceType.equals(DirectNetAndroid.SERVICE_TYPE, ignoreCase = true)
                ) return
                val name = info.serviceName ?: return
                val shouldResolve = synchronized(known) {
                    if (name in known || name in resolving || resolving.size >= 8 ||
                        known.size >= DirectNetAndroid.MAX_DISCOVERED_HOSTS
                    ) false else resolving.add(name)
                }
                if (!shouldResolve) return
                try {
                    nsdManager.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            synchronized(known) { resolving.remove(name) }
                            if (generations.get() != generation) return
                            val ip = resolved.host?.takeUnless { it.isAnyLocalAddress || it.isMulticastAddress }?.hostAddress ?: return
                            val port = resolved.port.takeIf { it in 1..65535 } ?: return
                            val host = DiscoveredHost(resolved.serviceName ?: DirectNetAndroid.DEFAULT_ROOM_NAME, ip, port)
                            val fresh = synchronized(known) {
                                if (known.size >= DirectNetAndroid.MAX_DISCOVERED_HOSTS) false else known.add(name)
                            }
                            if (fresh && generations.get() == generation) onFound(host)
                        }

                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            synchronized(known) { resolving.remove(name) }
                            if (generations.get() == generation) Log.w("OrionNSD", "Resolve failed: $errorCode")
                        }
                    })
                } catch (_: SecurityException) {
                    synchronized(known) { resolving.remove(name) }
                }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                if (generations.get() != generation) return
                val name = info.serviceName ?: return
                val removed = synchronized(known) {
                    resolving.remove(name)
                    known.remove(name)
                }
                if (removed) onLost(name)
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        discoveryListener = listener
        try {
            nsdManager.discoverServices(DirectNetAndroid.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: SecurityException) {
            discoveryListener = null
            Log.w("OrionNSD", "Discovery permission was denied")
        }
    }

    fun stop() {
        generations.incrementAndGet()
        discoveryListener?.let { listener ->
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: SecurityException) {
                Log.w("OrionNSD", "Discovery cleanup was denied")
            }
            discoveryListener = null
        }
        synchronized(known) {
            known.clear()
            resolving.clear()
        }
    }
}

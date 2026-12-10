package nl.markmaaktmedia.spotcopy

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

/**
 * Finding each other on the Wi-Fi (mDNS, `_spotcopy-jam._tcp`): every app that is open offers itself, with its name and,
 * while it hosts, its Jam; Connect looks for the others. TXT never holds a server name or user (shared notes, point 3):
 * only the name you set for Jams, the device and the app. Guest networks that keep devices apart show none.
 */
object JamNearby {
    private const val TYPE = "_spotcopy-jam._tcp."
    private lateinit var nsd: NsdManager
    private val main = Handler(Looper.getMainLooper())
    private var registration: NsdManager.RegistrationListener? = null
    private var ourName: String? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val found = LinkedHashMap<String, Jam.Nearby>()

    fun init(c: android.content.Context) { nsd = c.applicationContext.getSystemService(NsdManager::class.java) }

    /** Offers this app (again, with what changed: a Jam started or ended). */
    fun offer() {
        if (!::nsd.isInitialized || JamHost.port == 0) return
        withdraw()
        val info = NsdServiceInfo().apply {
            serviceName = "SpotCopy ${Jam.me()}".take(60)
            serviceType = TYPE
            port = JamHost.port
            setAttribute("v", "1")
            setAttribute("name", Jam.deviceName().take(60))
            setAttribute("who", Jam.me())
            setAttribute("app", Jam.APP)
            if (JamHost.on) setAttribute("jam", JamHost.jam)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { ourName = i.serviceName }
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        registration = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    fun withdraw() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
    }

    /** Looks for Jams and apps nearby while Connect (or the Jam sheet) is open. */
    fun look(on: Boolean) {
        if (!::nsd.isInitialized) return
        if (on && discovery == null) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) {}
                override fun onDiscoveryStopped(type: String) {}
                override fun onStartDiscoveryFailed(type: String, code: Int) { main.post { discovery = null } }
                override fun onStopDiscoveryFailed(type: String, code: Int) {}
                override fun onServiceFound(i: NsdServiceInfo) { main.post { if (i.serviceName != ourName) { pending += i; next() } } }
                override fun onServiceLost(i: NsdServiceInfo) { main.post { found.remove(i.serviceName); publish() } }
            }
            discovery = listener
            runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
        } else if (!on && discovery != null) {
            discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
            discovery = null
        }
    }

    /** One resolve at a time, as Android allows. */
    @Suppress("DEPRECATION")
    private fun next() {
        if (resolving) return
        val i = pending.removeFirstOrNull() ?: return
        resolving = true
        runCatching {
            nsd.resolveService(i, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) { main.post { resolving = false; next() } }
                override fun onServiceResolved(info: NsdServiceInfo) {
                    main.post {
                        resolving = false
                        val a = info.attributes
                        fun text(k: String) = a[k]?.toString(Charsets.UTF_8).orEmpty()
                        val host = info.host?.hostAddress
                        if (host != null && text("v") == "1") {
                            // A link-local IPv6 address needs brackets to be dialled.
                            val address = if (host.contains(':')) "[${host.substringBefore('%')}]:${info.port}" else "$host:${info.port}"
                            found[info.serviceName] = Jam.Nearby(info.serviceName, text("who").ifBlank { text("name") }, text("name"), text("app"), address, text("jam").ifBlank { null })
                            publish()
                        }
                        next()
                    }
                }
            })
        }.onFailure { resolving = false }
    }

    private fun publish() { Jam.nearby = found.values.toList() + Jam.nearby.filter { it.key.startsWith("debug") } }
}

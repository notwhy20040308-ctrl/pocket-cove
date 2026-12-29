package com.lumi.agentpocket

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal interface RouteKvStore {
    fun hostId(): String
    fun get(key: String, fallback: String): String
    fun put(key: String, value: String)
    fun putAll(entries: Map<String, String>) {
        for ((k, v) in entries) {
            put(k, v)
        }
    }
    fun lock(): Any
}

enum class LanBindingMode {
    WIFI_BYPASS,
    DEFAULT_NET,
}

enum class LocalTopologyEvent {
    LOCAL_CHANGED,
    LOCAL_LOST,
    DEFAULT_OR_VPN_CHANGED,
}

internal data class CidrPrefix(
    val addressBytes: ByteArray,
    val prefixLength: Int,
) {
    fun contains(target: ByteArray): Boolean {
        if (target.size != addressBytes.size) return false
        val maxBits = addressBytes.size * 8
        val bits = prefixLength.coerceIn(0, maxBits)
        val fullBytes = bits / 8
        for (i in 0 until fullBytes) {
            if (addressBytes[i] != target[i]) return false
        }
        val remBits = bits % 8
        if (remBits > 0) {
            val mask = (0xFF shl (8 - remBits)) and 0xFF
            if ((addressBytes[fullBytes].toInt() and mask) != (target[fullBytes].toInt() and mask)) {
                return false
            }
        }
        return true
    }

    fun canonicalNetworkString(): String {
        val masked = ByteArray(addressBytes.size)
        val maxBits = addressBytes.size * 8
        val bits = prefixLength.coerceIn(0, maxBits)
        val fullBytes = bits / 8
        for (i in 0 until fullBytes) masked[i] = addressBytes[i]
        val remBits = bits % 8
        if (remBits > 0) {
            val mask = (0xFF shl (8 - remBits)) and 0xFF
            masked[fullBytes] = (addressBytes[fullBytes].toInt() and mask).toByte()
        }
        val addrText = runCatching { InetAddress.getByAddress(masked).hostAddress.orEmpty() }.getOrDefault("")
        return "$addrText/$bits"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CidrPrefix) return false
        return prefixLength == other.prefixLength && addressBytes.contentEquals(other.addressBytes)
    }

    override fun hashCode(): Int = 31 * addressBytes.contentHashCode() + prefixLength
}

internal data class LocalNetworkRecord(
    val networkHandle: Long,
    val isWifi: Boolean,
    val isEthernet: Boolean,
    val ipv4Prefixes: List<CidrPrefix>,
    val ipv6Prefixes: List<CidrPrefix>,
    val hasDefaultRoute: Boolean,
    val routeTopologyDigest: String,
    val blocked: Boolean,
    val observedAtMs: Long,
    val network: Network? = null,
) {
    fun hasUsableAddress(): Boolean = ipv4Prefixes.isNotEmpty() || ipv6Prefixes.isNotEmpty()

    fun matchesHostAddress(addrBytes: ByteArray): Boolean {
        val list = when (addrBytes.size) {
            4 -> ipv4Prefixes
            16 -> ipv6Prefixes
            else -> return false
        }
        return list.any { it.contains(addrBytes) }
    }
}

internal data class LocalNetworkSnapshot(
    val physicalNetGeneration: Long,
    val localNetworks: List<LocalNetworkRecord>,
    val defaultNetworkHandle: Long,
    val defaultNetwork: Network?,
    val vpnActive: Boolean,
    val defaultProxyGeneration: Long,
    val defaultProxyDigest: String,
) {
    fun hasUsableLocalNetwork(): Boolean = localNetworks.any { !it.blocked && it.hasUsableAddress() }

    fun hasActiveLocalHandle(handle: Long): Boolean =
        localNetworks.any { !it.blocked && it.hasUsableAddress() && it.networkHandle == handle }

    fun matchesLocalSubnetFor(lanUrl: String): Boolean {
        val targetBytes = parseLiteralHostBytes(lanUrl) ?: return false
        return localNetworks.any { !it.blocked && it.hasUsableAddress() && it.matchesHostAddress(targetBytes) }
    }

    fun selectLocalNetworkFor(lanUrl: String): LocalNetworkRecord? {
        val usable = localNetworks.filter { !it.blocked && it.hasUsableAddress() }
        if (usable.isEmpty()) return null
        val targetBytes = parseLiteralHostBytes(lanUrl)
        if (targetBytes != null) {
            val prefixMatched = usable.filter { it.matchesHostAddress(targetBytes) }
            if (prefixMatched.isNotEmpty()) {
                return prefixMatched.maxWithOrNull(
                    compareBy<LocalNetworkRecord> { it.isEthernet }
                        .thenBy { it.hasDefaultRoute }
                        .thenBy { it.observedAtMs }
                )
            }
        }
        return usable.maxWithOrNull(
            compareBy<LocalNetworkRecord> { it.hasDefaultRoute }
                .thenBy { it.isEthernet }
                .thenBy { it.observedAtMs }
        )
    }

    companion object {
        @JvmField
        val EMPTY = LocalNetworkSnapshot(
            physicalNetGeneration = 0L,
            localNetworks = emptyList(),
            defaultNetworkHandle = 0L,
            defaultNetwork = null,
            vpnActive = false,
            defaultProxyGeneration = 0L,
            defaultProxyDigest = "",
        )

        internal fun parseLiteralHostBytes(rawUrl: String): ByteArray? {
            val host = extractNormalizedHost(rawUrl) ?: return null
            val v4 = PocketHttpTls.parseStrictIpv4Octets(host)
            if (v4 != null) {
                return byteArrayOf(v4[0].toByte(), v4[1].toByte(), v4[2].toByte(), v4[3].toByte())
            }
            if (host.contains(':')) {
                return parseStrictIpv6Bytes(host)
            }
            return null
        }

        internal fun extractNormalizedHost(rawUrl: String): String? {
            val cleaned = PocketHttpRouting.cleanUrl(rawUrl)
            if (cleaned.isEmpty()) return null
            val rawHost = runCatching { URI.create(cleaned).host }.getOrNull() ?: return null
            var host = rawHost.trim().lowercase(Locale.ROOT)
            if (host.startsWith("[") && host.endsWith("]") && host.length > 2) {
                host = host.substring(1, host.length - 1)
            }
            val zoneIdx = host.indexOf('%')
            if (zoneIdx >= 0) host = host.substring(0, zoneIdx)
            if (host.endsWith(".")) host = host.substring(0, host.length - 1)
            return host.takeIf { it.isNotEmpty() }
        }

        @JvmStatic
        fun parseStrictIpv6Bytes(host: String): ByteArray? {
            if (!host.contains(':')) return null
            for (ch in host) {
                val ok = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.'
                if (!ok) return null
            }
            return runCatching {
                val parsed = InetAddress.getByName("[$host]")
                if (parsed is Inet6Address) parsed.address else null
            }.getOrNull()
        }
    }
}

/**
 * Immutable verified binding for a private LAN endpoint.
 * Both WIFI_BYPASS and DEFAULT_NET pin an explicit [boundNetwork] on Android so requests
 * never drift onto a different OS default network between Step 1, Step 2, and business sends.
 */
internal class LanPathBinding(
    @JvmField val hostId: String,
    @JvmField val expectedGatewayId: String,
    @JvmField val pairingVersion: Long,
    @JvmField val cleanLanUrl: String,
    @JvmField val physicalNetGeneration: Long,
    @JvmField val mode: LanBindingMode,
    @JvmField val boundNetwork: Network?,
    @JvmField val boundNetworkHandle: Long,
    @JvmField val defaultNetHandleAtBind: Long,
    @JvmField val defaultProxyGenAtBind: Long,
    @JvmField val vpnActiveAtBind: Boolean,
) {
    fun isStillValid(
        snapshot: LocalNetworkSnapshot,
        currentExpectedGatewayId: String,
        currentPairingVersion: Long,
    ): Boolean {
        if (expectedGatewayId.isEmpty() || expectedGatewayId != currentExpectedGatewayId) return false
        if (pairingVersion != currentPairingVersion) return false
        if (physicalNetGeneration != snapshot.physicalNetGeneration) return false
        return when (mode) {
            LanBindingMode.WIFI_BYPASS -> snapshot.hasActiveLocalHandle(boundNetworkHandle)
            LanBindingMode.DEFAULT_NET -> {
                boundNetworkHandle != 0L &&
                    snapshot.defaultNetworkHandle == defaultNetHandleAtBind &&
                    snapshot.defaultProxyGeneration == defaultProxyGenAtBind &&
                    snapshot.hasUsableLocalNetwork()
            }
        }
    }

    fun transportScopeToken(): String = when (mode) {
        LanBindingMode.WIFI_BYPASS -> "lan-wifi:$boundNetworkHandle:g$physicalNetGeneration"
        LanBindingMode.DEFAULT_NET -> "lan-default:$defaultNetHandleAtBind:g$physicalNetGeneration:x$defaultProxyGenAtBind"
    }

    fun routeIdentityKey(): String =
        "${mode.name}:$boundNetworkHandle:g$physicalNetGeneration:d$defaultNetHandleAtBind:x$defaultProxyGenAtBind"

    fun isBypassedOverVpn(): Boolean = mode == LanBindingMode.WIFI_BYPASS && vpnActiveAtBind
}

/**
 * Passive process-wide physical Wi-Fi/Ethernet + default-network/VPN observer.
 * Requires ONLY ACCESS_NETWORK_STATE (zero location permission, zero requestNetwork calls).
 */
internal object LocalWifiTracker {
    fun interface TopologyListener {
        fun onTopologyChanged(event: LocalTopologyEvent, snapshot: LocalNetworkSnapshot)
    }

    private data class Slot(
        val network: Network,
        val handle: Long,
        var caps: NetworkCapabilities? = null,
        var linkProperties: LinkProperties? = null,
        var blocked: Boolean = false,
        var ready: Boolean = false,
        var record: LocalNetworkRecord? = null,
        var observedAtMs: Long = System.currentTimeMillis(),
    )

    private val lock = Any()
    private val registered = AtomicBoolean(false)
    private val localGen = AtomicLong(1L)
    private val defaultProxyGen = AtomicLong(1L)
    private val slots = ConcurrentHashMap<Long, Slot>()
    private val listeners = CopyOnWriteArrayList<TopologyListener>()

    @Volatile
    private var defaultNetwork: Network? = null

    @Volatile
    private var defaultNetworkHandle: Long = 0L

    @Volatile
    private var vpnActive: Boolean = false

    @Volatile
    private var defaultProxyDigest: String = ""

    @Volatile
    private var testSnapshotOverride: LocalNetworkSnapshot? = null

    @JvmStatic
    fun addListener(listener: TopologyListener) {
        listeners.addIfAbsent(listener)
    }

    @JvmStatic
    fun removeListener(listener: TopologyListener) {
        listeners.remove(listener)
    }

    @JvmStatic
    @JvmOverloads
    fun setTestSnapshotForTests(
        snapshot: LocalNetworkSnapshot?,
        event: LocalTopologyEvent = LocalTopologyEvent.LOCAL_CHANGED,
    ) {
        testSnapshotOverride = snapshot
        if (snapshot != null) {
            notifyListeners(event, snapshot)
        }
    }

    @JvmStatic
    fun isRegistered(): Boolean = registered.get() || testSnapshotOverride != null

    @JvmStatic
    fun ensureRegistered(context: Context?) {
        if (context == null || testSnapshotOverride != null) return
        if (registered.get()) return
        val appCtx = context.applicationContext ?: context
        val cm = runCatching { appCtx.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return
        synchronized(lock) {
            if (registered.get()) return
            seedDefaultState(cm)
            val localRequest = NetworkRequest.Builder()
                // AOSP NetworkCapabilities.satisfiedByTransportTypes matches multiple transport types with OR.
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val localCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    // Only register the slot; wait for capabilities + LinkProperties before marking ready.
                    val handle = network.networkHandle
                    synchronized(lock) {
                        slots.computeIfAbsent(handle) { Slot(network = network, handle = handle) }
                    }
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    updateSlot(network, caps = networkCapabilities, lp = null, blockedUpdate = null)
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    updateSlot(network, caps = null, lp = linkProperties, blockedUpdate = null)
                }

                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                    if (Build.VERSION.SDK_INT >= 29) {
                        updateSlot(network, caps = null, lp = null, blockedUpdate = blocked)
                    }
                }

                override fun onLost(network: Network) {
                    val handle = network.networkHandle
                    var changed = false
                    synchronized(lock) {
                        val removed = slots.remove(handle)
                        if (removed != null && removed.ready) {
                            localGen.incrementAndGet()
                            changed = true
                        }
                    }
                    if (changed) {
                        notifyListeners(LocalTopologyEvent.LOCAL_LOST, snapshot())
                    }
                }
            }
            val defaultCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                    val lp = runCatching { cm.getLinkProperties(network) }.getOrNull()
                    updateDefault(network, caps, lp)
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    val lp = runCatching { cm.getLinkProperties(network) }.getOrNull()
                    updateDefault(network, networkCapabilities, lp)
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                    updateDefault(network, caps, linkProperties)
                }

                override fun onLost(network: Network) {
                    var changed = false
                    synchronized(lock) {
                        if (defaultNetworkHandle == network.networkHandle) {
                            defaultNetwork = null
                            defaultNetworkHandle = 0L
                            vpnActive = false
                            defaultProxyGen.incrementAndGet()
                            changed = true
                        }
                    }
                    if (changed) {
                        notifyListeners(LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED, snapshot())
                    }
                }
            }
            val ok = runCatching {
                cm.registerNetworkCallback(localRequest, localCallback)
                cm.registerDefaultNetworkCallback(defaultCallback)
                true
            }.getOrDefault(false)
            if (ok) {
                registered.set(true)
            }
        }
    }

    private fun seedDefaultState(cm: ConnectivityManager) {
        val active = runCatching { cm.activeNetwork }.getOrNull()
        val caps = active?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
        val lp = active?.let { runCatching { cm.getLinkProperties(it) }.getOrNull() }
        defaultNetwork = active
        defaultNetworkHandle = active?.networkHandle ?: 0L
        vpnActive = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        defaultProxyDigest = computeProxyDigest(lp)
    }

    private fun updateDefault(network: Network, caps: NetworkCapabilities?, lp: LinkProperties?) {
        val handle = network.networkHandle
        val nextVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ?: vpnActive
        val nextProxy = computeProxyDigest(lp)
        var changed = false
        synchronized(lock) {
            if (defaultNetworkHandle != handle || vpnActive != nextVpn || defaultProxyDigest != nextProxy) {
                defaultNetwork = network
                defaultNetworkHandle = handle
                vpnActive = nextVpn
                defaultProxyDigest = nextProxy
                defaultProxyGen.incrementAndGet()
                changed = true
            } else if (defaultNetwork == null) {
                defaultNetwork = network
            }
        }
        if (changed) {
            notifyListeners(LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED, snapshot())
        }
    }

    private fun updateSlot(
        network: Network,
        caps: NetworkCapabilities?,
        lp: LinkProperties?,
        blockedUpdate: Boolean?,
    ) {
        val handle = network.networkHandle
        var changed = false
        synchronized(lock) {
            val slot = slots.computeIfAbsent(handle) { Slot(network = network, handle = handle) }
            if (caps != null) slot.caps = caps
            if (lp != null) slot.linkProperties = lp
            if (blockedUpdate != null) slot.blocked = blockedUpdate
            val curCaps = slot.caps ?: return
            val curLp = slot.linkProperties ?: return
            if (curCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !curCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            ) {
                val wasReady = slot.ready
                slots.remove(handle)
                if (wasReady) {
                    localGen.incrementAndGet()
                    changed = true
                }
                return
            }
            val nextRecord = buildRecord(network, handle, curCaps, curLp, slot.blocked, slot.observedAtMs)
            val prev = slot.record
            val substantive = !slot.ready ||
                prev == null ||
                prev.blocked != nextRecord.blocked ||
                prev.routeTopologyDigest != nextRecord.routeTopologyDigest ||
                prev.isWifi != nextRecord.isWifi ||
                prev.isEthernet != nextRecord.isEthernet
            slot.record = nextRecord
            slot.ready = true
            if (substantive) {
                localGen.incrementAndGet()
                changed = true
            }
        }
        if (changed) {
            notifyListeners(LocalTopologyEvent.LOCAL_CHANGED, snapshot())
        }
    }

    private fun buildRecord(
        network: Network,
        handle: Long,
        caps: NetworkCapabilities,
        lp: LinkProperties,
        blocked: Boolean,
        observedAtMs: Long,
    ): LocalNetworkRecord {
        val v4 = ArrayList<CidrPrefix>()
        val v6 = ArrayList<CidrPrefix>()
        for (la: LinkAddress in lp.linkAddresses) {
            val addr = la.address ?: continue
            if (addr.isLoopbackAddress) continue
            when (addr) {
                is Inet4Address -> v4.add(CidrPrefix(addr.address, la.prefixLength))
                is Inet6Address -> v6.add(CidrPrefix(addr.address, la.prefixLength))
            }
        }
        var hasDefault = false
        val gateways = ArrayList<String>()
        for (route in lp.routes) {
            if (route.isDefaultRoute) hasDefault = true
            val gw = route.gateway?.hostAddress?.trim().orEmpty()
            if (gw.isNotEmpty() && gw != "0.0.0.0" && gw != "::") {
                gateways.add(gw)
            }
        }
        val subnetParts = (v4.map { it.canonicalNetworkString() } + v6.map { it.canonicalNetworkString() })
            .distinct()
            .sorted()
        val gwParts = gateways.distinct().sorted()
        val digest = subnetParts.joinToString(",") + "|" + gwParts.joinToString(",")
        return LocalNetworkRecord(
            networkHandle = handle,
            isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            isEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            ipv4Prefixes = v4,
            ipv6Prefixes = v6,
            hasDefaultRoute = hasDefault,
            routeTopologyDigest = digest,
            blocked = blocked,
            observedAtMs = observedAtMs,
            network = network,
        )
    }

    private fun computeProxyDigest(lp: LinkProperties?): String {
        val lpProxy = lp?.httpProxy?.let { p ->
            val pac = p.pacFileUrl?.toString().orEmpty()
            val host = p.host.orEmpty()
            val port = p.port
            if (pac.isNotEmpty()) "pac:$pac" else if (host.isNotEmpty()) "http:$host:$port" else ""
        }.orEmpty()
        val sysHost = runCatching { System.getProperty("http.proxyHost").orEmpty().trim() }.getOrDefault("")
        val sysPort = runCatching { System.getProperty("http.proxyPort").orEmpty().trim() }.getOrDefault("")
        val sysProxy = if (sysHost.isNotEmpty()) "sys:$sysHost:$sysPort" else ""
        return "$lpProxy|$sysProxy"
    }

    @JvmStatic
    fun snapshot(): LocalNetworkSnapshot {
        testSnapshotOverride?.let { return it }
        synchronized(lock) {
            val sysDigest = computeProxyDigest(null)
            val currentProxy = defaultProxyDigest
            val effectiveProxy = if (currentProxy.endsWith("|" + sysDigest.substringAfter('|'))) {
                currentProxy
            } else {
                defaultProxyGen.incrementAndGet()
                val updated = currentProxy.substringBefore('|') + "|" + sysDigest.substringAfter('|')
                defaultProxyDigest = updated
                updated
            }
            val records = slots.values.mapNotNull { if (it.ready) it.record else null }
            return LocalNetworkSnapshot(
                physicalNetGeneration = localGen.get(),
                localNetworks = records,
                defaultNetworkHandle = defaultNetworkHandle,
                defaultNetwork = defaultNetwork,
                vpnActive = vpnActive,
                defaultProxyGeneration = defaultProxyGen.get(),
                defaultProxyDigest = effectiveProxy,
            )
        }
    }

    private fun notifyListeners(event: LocalTopologyEvent, snap: LocalNetworkSnapshot) {
        LanAdmissionController.onTopologyChanged(event, snap)
        for (listener in listeners) {
            runCatching { listener.onTopologyChanged(event, snap) }
        }
    }
}

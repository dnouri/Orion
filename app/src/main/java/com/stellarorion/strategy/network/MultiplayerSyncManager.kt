package com.stellarorion.strategy.network

import android.content.Context
import com.stellarorion.strategy.domain.model.GameSettings
import com.stellarorion.strategy.domain.model.GameState
import com.stellarorion.strategy.domain.model.RaceId
import com.stellarorion.strategy.domain.view.GuestSeat
import com.stellarorion.strategy.network.transport.CertificatePin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.InetSocketAddress

data class MultiplayerUiState(
    val isConnected: Boolean = false,
    val isHost: Boolean = false,
    val isRelay: Boolean = false,
    val hostIp: String = "",
    val port: Int = DirectNet.DEFAULT_SESSION_PORT,
    val roomName: String = "Sector Command Room",
    val discoveredHosts: List<DiscoveredHost> = emptyList(),
    val isScanning: Boolean = false,
    val statusNote: String = "Offline / Solo or Hotseat"
)

sealed interface ActiveTable {
    val generation: Long
    val table: PlayerTable

    data class Hosting(
        override val generation: Long,
        val hosted: HostedTable,
        val isRelay: Boolean
    ) : ActiveTable {
        override val table: PlayerTable get() = hosted
    }

    data class Joined(
        override val generation: Long,
        val joined: JoinedTable
    ) : ActiveTable {
        override val table: PlayerTable get() = joined
    }
}

class MultiplayerSyncManager(context: Context) {
    private val appContext = context.applicationContext
    private val directAdvertiser = DirectGameAdvertiser(appContext)
    private val directDiscovery = DirectGameDiscovery(appContext)
    private val udpAdvertiser = UdpGameAdvertiser()
    private val udpScanner = UdpGameScanner()
    private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lifecycle = MultiplayerLifecycleController()
    private var tableJob: Job? = null
    private val invitationExpiryJobs = mutableMapOf<GuestSeat, Job>()

    val sessionGeneration: Long get() = lifecycle.generation
    val lifecycleState: StateFlow<MultiplayerLifecycle> = lifecycle.state

    fun localCampaignGeneration(): Long? = lifecycle.localGeneration()

    fun isLocalCampaignOperationCurrent(generation: Long): Boolean =
        lifecycle.isLocalGenerationCurrent(generation)

    fun runLocalCampaign(generation: Long, block: () -> Unit): Boolean =
        lifecycle.runLocal(generation, block)

    private val _uiState = MutableStateFlow(MultiplayerUiState())
    val uiState: StateFlow<MultiplayerUiState> = _uiState.asStateFlow()

    private val _activeTable = MutableStateFlow<ActiveTable?>(null)
    val activeTable: StateFlow<ActiveTable?> = _activeTable.asStateFlow()

    private val _applications = MutableStateFlow<List<TableApplication>>(emptyList())
    val applications: StateFlow<List<TableApplication>> = _applications.asStateFlow()

    private val _chatMessages = MutableStateFlow<List<TableChat>>(emptyList())
    val chatMessages: StateFlow<List<TableChat>> = _chatMessages.asStateFlow()

    private val _invitations = MutableStateFlow<Map<GuestSeat, String>>(emptyMap())
    val invitations: StateFlow<Map<GuestSeat, String>> = _invitations.asStateFlow()

    fun detectLocalIpAddress(): String = DirectNet.localIpv4()

    fun hostDirect(
        label: String,
        playerName: String,
        race: RaceId,
        bindAddress: String,
        advertisedAddress: String,
        port: Int
    ) {
        val opening = beginOpening(label)
        val generation = opening.generation
        scope.launch {
            var failureNote = "Unable to host the direct table"
            val opened = openOwnedTable(
                opening,
                open = {
                    Tables.host(
                        HostRoute.Direct(
                            bind = InetSocketAddress(bindAddress.trim(), port),
                            advertised = InetSocketAddress(advertisedAddress.trim(), port)
                        ),
                        label.trim().ifBlank { "Orion Table" },
                        PlayerProfile(playerName.trim().ifBlank { "Host Commander" }, race)
                    )
                },
                transfer = { hosted ->
                    val endpoint = hosted.localEndpoint
                    if (endpoint.isUnresolved || endpoint.address.isAnyLocalAddress || endpoint.address.isMulticastAddress) {
                        failureNote = "A concrete direct bind address is required"
                        false
                    } else if (attach(opening, ActiveTable.Hosting(generation, hosted, isRelay = false), label)) {
                        _uiState.value = _uiState.value.copy(
                            hostIp = endpoint.address.hostAddress ?: "",
                            port = endpoint.port,
                            statusNote = "Direct table open. Generate a private seat invitation."
                        )
                        directAdvertiser.register(endpoint.port, label)
                        try {
                            udpAdvertiser.start(label, endpoint.port)
                        } catch (_: java.net.SocketException) {
                            _uiState.value = _uiState.value.copy(statusNote = "Direct table open. UDP hints are unavailable.")
                        } catch (_: SecurityException) {
                            _uiState.value = _uiState.value.copy(statusNote = "Direct table open. UDP hints are unavailable.")
                        }
                        true
                    } else {
                        false
                    }
                }
            )
            if (!opened && lifecycle.releaseOpening(opening)) {
                _uiState.value = MultiplayerUiState(statusNote = failureNote)
            }
        }
    }

    fun hostRelay(
        label: String,
        playerName: String,
        race: RaceId,
        relayAddress: String,
        port: Int,
        certificatePin: String,
        creatorCredentialHex: String
    ) {
        val creatorCredential = try {
            creatorCredentialFromHex(creatorCredentialHex)
        } catch (_: IllegalArgumentException) {
            _uiState.value = _uiState.value.copy(statusNote = "Enter the host creator credential as 64 hexadecimal characters")
            return
        }
        val opening = beginOpening(label)
        val generation = opening.generation
        scope.launch {
            val opened = openOwnedTable(
                opening,
                open = {
                    Tables.host(
                        HostRoute.Relayed(
                            InetSocketAddress(relayAddress.trim(), port),
                            CertificatePin.parse(certificatePin.trim()),
                            creatorCredential
                        ),
                        label.trim().ifBlank { "Orion Table" },
                        PlayerProfile(playerName.trim().ifBlank { "Host Commander" }, race)
                    )
                },
                transfer = { hosted ->
                    if (attach(opening, ActiveTable.Hosting(generation, hosted, isRelay = true), label)) {
                        _uiState.value = _uiState.value.copy(
                            hostIp = hosted.localEndpoint.address.hostAddress ?: "",
                            port = hosted.localEndpoint.port,
                            statusNote = "Relay table open. The trusted relay can read or alter routed game traffic."
                        )
                        true
                    } else {
                        false
                    }
                }
            )
            if (!opened && lifecycle.releaseOpening(opening)) {
                _uiState.value = MultiplayerUiState(statusNote = "Unable to open the trusted relay table")
            }
        }
    }

    fun joinWithInvitation(privateInvitation: String, playerName: String, race: RaceId) {
        val opening = beginOpening("Private invitation")
        val generation = opening.generation
        scope.launch {
            val opened = openOwnedTable(
                opening,
                open = {
                    Tables.join(
                        Invitation.fromPrivateText(privateInvitation.trim()),
                        PlayerProfile(playerName.trim().ifBlank { "Commander" }, race)
                    )
                },
                transfer = { joined ->
                    if (attach(opening, ActiveTable.Joined(generation, joined), "Private invitation")) {
                        _uiState.value = _uiState.value.copy(
                            isHost = false,
                            statusNote = "Connected. Wait for the host to admit this seat."
                        )
                        true
                    } else {
                        false
                    }
                }
            )
            if (!opened && lifecycle.releaseOpening(opening)) {
                _uiState.value = MultiplayerUiState(statusNote = "The private invitation was rejected or has expired")
            }
        }
    }

    private suspend fun <T : PlayerTable> openOwnedTable(
        opening: MultiplayerLifecycle.Opening,
        open: suspend () -> T,
        transfer: (T) -> Boolean
    ): Boolean = lifecycle.openOwned(opening, open, transfer) { it.close() }

    private fun beginOpening(label: String): MultiplayerLifecycle.Opening {
        val opening = lifecycle.beginOpening()
        closeActiveTable()
        _uiState.value = MultiplayerUiState(roomName = label, statusNote = "Opening table...")
        return opening
    }

    private fun attach(opening: MultiplayerLifecycle.Opening, active: ActiveTable, label: String): Boolean {
        if (!lifecycle.attach(opening)) return false
        _activeTable.value = active
        _uiState.value = _uiState.value.copy(
            isConnected = true,
            isHost = active is ActiveTable.Hosting,
            isRelay = (active as? ActiveTable.Hosting)?.isRelay == true,
            roomName = label
        )
        tableJob = scope.launch {
            var enteredPlaying = false
            launch {
                active.table.chat.collect { messages ->
                    if (active.generation == sessionGeneration) _chatMessages.value = messages
                }
            }
            launch {
                active.table.screen.collect { screen ->
                    if (active.generation != sessionGeneration) return@collect
                    when (screen) {
                        is TableScreen.Playing -> if (!enteredPlaying) {
                            clearInvitations()
                            enteredPlaying = true
                        }
                        TableScreen.Closed -> disconnect()
                        else -> Unit
                    }
                }
            }
            if (active is ActiveTable.Hosting) {
                launch {
                    active.hosted.applications.collect { pending ->
                        if (active.generation == sessionGeneration) _applications.value = pending
                    }
                }
            }
        }
        return true
    }

    fun createInvitation(seat: GuestSeat) {
        val active = _activeTable.value as? ActiveTable.Hosting ?: return
        scope.launch {
            val invitation = attempt { active.hosted.invite(seat) }
            if (active.generation != sessionGeneration) return@launch
            if (invitation == null) {
                _uiState.value = _uiState.value.copy(statusNote = "Seat ${seat.name} is not available")
            } else {
                val text = invitation.forSharing()
                invitationExpiryJobs[seat]?.cancel()
                _invitations.value = _invitations.value + (seat to text)
                invitationExpiryJobs[seat] = scope.launch {
                    delay((invitation.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0))
                    if (active.generation == sessionGeneration) {
                        _invitations.value = _invitations.value - seat
                    }
                    invitationExpiryJobs.remove(seat)
                }
                _uiState.value = _uiState.value.copy(statusNote = "Private invitation created for seat ${seat.name}")
            }
        }
    }

    fun decide(application: TableApplication, decision: Decision) {
        val active = _activeTable.value as? ActiveTable.Hosting ?: return
        scope.launch {
            val decided = attempt { active.hosted.decide(application, decision) } == true
            if (active.generation == sessionGeneration && !decided) {
                _uiState.value = _uiState.value.copy(statusNote = "The pending application is no longer valid")
            }
        }
    }

    suspend fun startHosted(race: RaceId, settings: GameSettings): Boolean {
        val active = _activeTable.value as? ActiveTable.Hosting ?: return false
        val started = attempt { active.hosted.start(race, settings) } == true
        return started && active.generation == sessionGeneration
    }

    suspend fun snapshotForLocalSave(): GameState? {
        val active = _activeTable.value as? ActiveTable.Hosting ?: return null
        val snapshot = attempt { active.hosted.snapshotForLocalSave() }
        return snapshot.takeIf { active.generation == sessionGeneration }
    }

    fun sendChat(message: String) {
        val active = _activeTable.value ?: return
        if (message.isBlank()) return
        scope.launch {
            val sent = attempt { active.table.sendChat(message.trim()) } == true
            if (active.generation == sessionGeneration && !sent) {
                _uiState.value = _uiState.value.copy(statusNote = "Chat message was not accepted")
            }
        }
    }

    fun startDirectScan() {
        if (_activeTable.value != null || _uiState.value.isScanning) return
        _uiState.value = _uiState.value.copy(isScanning = true, discoveredHosts = emptyList())
        acquireMulticastLock()
        val udpStarted = try {
            udpScanner.start(
                onFound = { host -> addDiscoveredHost(host) },
                onLost = { host -> removeDiscoveredHost(host) }
            )
            true
        } catch (_: java.net.SocketException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!udpStarted) {
            stopDirectScan()
            _uiState.value = _uiState.value.copy(statusNote = "UDP discovery is unavailable on this network")
            return
        }
        directDiscovery.start(
            onFound = { host -> addDiscoveredHost(host) },
            onLost = { name ->
                _uiState.update { current ->
                    current.copy(discoveredHosts = current.discoveredHosts.filterNot { it.serviceName == name })
                }
            }
        )
    }

    private fun addDiscoveredHost(host: DiscoveredHost) {
        _uiState.update { current ->
            if (!current.isScanning || _activeTable.value != null) return@update current
            val updated = (current.discoveredHosts + host)
                .distinctBy { "${it.hostIp}:${it.port}" }
                .take(DirectNetAndroid.MAX_DISCOVERED_HOSTS)
            current.copy(discoveredHosts = updated)
        }
    }

    private fun removeDiscoveredHost(host: DiscoveredHost) {
        _uiState.update { current ->
            current.copy(
                discoveredHosts = current.discoveredHosts.filterNot {
                    it.hostIp == host.hostIp && it.port == host.port
                }
            )
        }
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        try {
            val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            multicastLock = wifi?.createMulticastLock("orion4x2-scan")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: SecurityException) {
            multicastLock = null
        }
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.release() }
        multicastLock = null
    }

    fun stopDirectScan() {
        directDiscovery.stop()
        udpScanner.stop()
        releaseMulticastLock()
        _uiState.value = _uiState.value.copy(isScanning = false)
    }

    private fun clearInvitations() {
        invitationExpiryJobs.values.forEach { it.cancel() }
        invitationExpiryJobs.clear()
        _invitations.value = emptyMap()
    }

    fun disconnect() {
        lifecycle.close()
        closeActiveTable()
        _uiState.value = MultiplayerUiState()
    }

    private fun closeActiveTable() {
        stopDirectScan()
        directAdvertiser.unregister()
        udpAdvertiser.stop()
        tableJob?.cancel()
        tableJob = null
        _activeTable.value?.table?.close()
        _activeTable.value = null
        _applications.value = emptyList()
        _chatMessages.value = emptyList()
        clearInvitations()
    }

    fun close() {
        disconnect()
        scope.cancel()
    }
}

private suspend fun <T> attempt(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

private fun creatorCredentialFromHex(hex: String): ByteArray {
    val clean = hex.trim()
    require(clean.length == 64) { "Expected a 32-byte creator credential" }
    return ByteArray(32) { index ->
        val high = clean[index * 2].hexDigit()
        val low = clean[index * 2 + 1].hexDigit()
        ((high shl 4) or low).toByte()
    }
}

private fun Char.hexDigit(): Int = when (this) {
    in '0'..'9' -> this - '0'
    in 'a'..'f' -> this - 'a' + 10
    in 'A'..'F' -> this - 'A' + 10
    else -> throw IllegalArgumentException("Invalid creator credential")
}

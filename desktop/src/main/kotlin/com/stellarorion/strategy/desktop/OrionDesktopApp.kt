package com.stellarorion.strategy.desktop

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.GameSettings
import com.stellarorion.strategy.domain.model.GameState
import com.stellarorion.strategy.domain.model.Planet
import com.stellarorion.strategy.domain.model.RaceId
import com.stellarorion.strategy.domain.order.BattleOp
import com.stellarorion.strategy.domain.order.EventOp
import com.stellarorion.strategy.domain.order.LandingOp
import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.domain.order.PlanetId
import com.stellarorion.strategy.domain.view.BoardObservation
import com.stellarorion.strategy.domain.view.BoardSource
import com.stellarorion.strategy.domain.view.FleetJourney
import com.stellarorion.strategy.domain.view.GuestSeat
import com.stellarorion.strategy.domain.view.Knowledge
import com.stellarorion.strategy.domain.view.MyDecision
import com.stellarorion.strategy.domain.view.UiGameBoard
import com.stellarorion.strategy.domain.view.statusText
import com.stellarorion.strategy.domain.view.toUiGameBoard
import com.stellarorion.strategy.network.Decision
import com.stellarorion.strategy.network.DirectNet
import com.stellarorion.strategy.network.HostRoute
import com.stellarorion.strategy.network.HostedTable
import com.stellarorion.strategy.network.Invitation
import com.stellarorion.strategy.network.MoveResult
import com.stellarorion.strategy.network.MoveWindow
import com.stellarorion.strategy.network.PlayerProfile
import com.stellarorion.strategy.network.PlayerTable
import com.stellarorion.strategy.network.TableApplication
import com.stellarorion.strategy.network.TableChat
import com.stellarorion.strategy.network.TableScreen
import com.stellarorion.strategy.network.Tables
import com.stellarorion.strategy.network.UdpGameAdvertiser
import com.stellarorion.strategy.network.UdpGameScanner
import com.stellarorion.strategy.network.transport.CertificatePin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities
import kotlin.math.hypot

private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private val builtInRaces = RaceId.values().filter { it != RaceId.CUSTOM }
private val saveFile = File(System.getProperty("user.home"), "stellar_orion_save.json")

fun main() {
    SwingUtilities.invokeLater {
        OrionDesktopFrame().isVisible = true
    }
}

private sealed interface HostConfiguration {
    val label: String

    data class Direct(
        override val label: String,
        val bindHost: String,
        val advertisedHost: String,
        val port: String
    ) : HostConfiguration

    data class Relay(
        override val label: String,
        val relayHost: String,
        val port: String,
        val pin: String,
        val creatorCredential: String
    ) : HostConfiguration {
        override fun toString(): String = "Relay(label=$label, relayHost=$relayHost, port=$port, credentials=<redacted>)"
    }
}

private enum class ObservationAge { UNSURVEYED, STALE, LIVE }

class OrionDesktopFrame : JFrame("Stellar Orion 4X — Cross-Platform Desktop Edition (Linux / Windows)") {
    private var localGameState: GameState = GameEngine.createNewGame(RaceId.TERRAN, GameSettings())
    private var onlineBoard: UiGameBoard? = null
    private var onlineMove: MoveWindow? = null
    private var onlineScreen: TableScreen? = null
    private var onlineApplications: List<TableApplication> = emptyList()
    private var selectedSystemId: String? = localGameState.systems.firstOrNull()?.id
    private var onlineNotice = "Host a table or join with a private invitation."
    private var commandInFlight = false
    private var tableOperationInFlight = false
    private var chatInFlight = false

    private var generation = 0L
    private var currentLease: TableLease? = null
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var discoveryGeneration = 0L
    private var discoveryJob: Job? = null
    private var discoveryScanner: UdpGameScanner? = null

    private val statusLabel = JLabel()
    private val infoArea = JTextArea(18, 34)
    private val mapPanel = StarmapCanvasPanel()
    private val tablePanel = JPanel()
    private val decisionPanel = JPanel()
    private val chatArea = JTextArea(12, 30)
    private val chatInput = JTextField(24)
    private val chatSendButton = JButton("Send")

    private val nextTurnButton = JButton("Next Turn")
    private val newGameButton = JButton("New Spiral Galaxy")
    private val exportButton = JButton("Export Save JSON")
    private val importButton = JButton("Import Save JSON")
    private val hostDirectButton = JButton("Host Direct")
    private val hostRelayButton = JButton("Host via Trusted Relay")
    private val scanButton = JButton("Scan Unverified Hints")
    private val disconnectButton = JButton("Disconnect / Stop Scan")
    private val joinButton = JButton("Join with Invitation")
    private val invitationField = JPasswordField(28)
    private val profileNameField = JTextField("Desktop Commander", 14)
    private val profileRaceCombo = JComboBox(builtInRaces.toTypedArray())

    init {
        defaultCloseOperation = EXIT_ON_CLOSE
        setSize(1380, 840)
        setLocationRelativeTo(null)
        background = Color(3, 7, 18)
        layout = BorderLayout(8, 8)

        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(event: WindowEvent) {
                disconnectFromTable()
                applicationScope.cancel()
            }
        })

        nextTurnButton.addActionListener {
            if (currentLease != null) return@addActionListener
            localGameState = GameEngine.processNextTurn(localGameState).nextState
            selectValidLocalSystem()
            refreshUi()
        }
        newGameButton.addActionListener {
            if (currentLease != null) return@addActionListener
            localGameState = GameEngine.createNewGame(builtInRaces.random(), GameSettings())
            selectedSystemId = localGameState.systems.firstOrNull()?.id
            refreshUi()
        }
        exportButton.addActionListener { exportSave() }
        importButton.addActionListener { importLocalSave() }
        hostDirectButton.addActionListener { directHostConfiguration()?.let(::beginHosting) }
        hostRelayButton.addActionListener { relayHostConfiguration()?.let(::beginHosting) }
        joinButton.addActionListener { joinUsingInvitation() }
        scanButton.addActionListener { scanNearbyRooms() }
        disconnectButton.addActionListener {
            disconnectFromTable("Disconnected. Offline actions are available.")
        }
        chatSendButton.addActionListener { sendChat() }
        chatInput.addActionListener { sendChat() }

        val controls = JPanel(GridLayout(0, 1, 0, 4)).apply {
            background = Color(11, 15, 25)
            border = BorderFactory.createEmptyBorder(4, 4, 4, 4)
            add(controlRow().apply {
                add(statusLabel)
                add(nextTurnButton)
                add(newGameButton)
                add(exportButton)
                add(importButton)
            })
            add(controlRow().apply {
                add(darkLabel("Commander"))
                add(profileNameField)
                add(darkLabel("Race"))
                add(profileRaceCombo)
                add(hostDirectButton)
                add(hostRelayButton)
                add(scanButton)
                add(disconnectButton)
            })
            add(controlRow().apply {
                add(darkLabel("Private ORION-V2 invitation"))
                add(invitationField)
                add(joinButton)
                add(darkLabel("UDP announcements are untrusted address hints, never invitations."))
            })
        }
        statusLabel.foreground = Color(6, 182, 212)
        statusLabel.font = Font("Monospaced", Font.BOLD, 13)
        invitationField.toolTipText = "Paste a private bearer invitation. Its text is never written to logs."
        hostRelayButton.toolTipText = "A trusted relay terminates TLS and can read or alter routed game traffic."

        infoArea.apply {
            background = Color(11, 15, 25)
            foreground = Color(248, 250, 252)
            font = Font("Monospaced", Font.PLAIN, 12)
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
        }
        chatArea.apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            font = Font("Monospaced", Font.PLAIN, 12)
        }

        val chatPanel = JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createEmptyBorder(6, 6, 6, 6)
            add(JScrollPane(chatArea), BorderLayout.CENTER)
            add(JPanel(BorderLayout(4, 4)).apply {
                add(chatInput, BorderLayout.CENTER)
                add(chatSendButton, BorderLayout.EAST)
            }, BorderLayout.SOUTH)
            add(JLabel("Printable text, at most 256 UTF-8 bytes."), BorderLayout.NORTH)
        }
        val sideTabs = JTabbedPane().apply {
            preferredSize = Dimension(390, 700)
            addTab("Inspector", JScrollPane(infoArea))
            addTab("Table", JScrollPane(tablePanel))
            addTab("Actions", JScrollPane(decisionPanel))
            addTab("Chat", chatPanel)
        }

        add(controls, BorderLayout.NORTH)
        add(mapPanel, BorderLayout.CENTER)
        add(sideTabs, BorderLayout.EAST)
        refreshUi()
    }

    private fun controlRow() = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
        background = Color(11, 15, 25)
    }

    private fun darkLabel(text: String) = JLabel(text).apply {
        foreground = Color(203, 213, 225)
    }

    private fun profileFromUi(): PlayerProfile = PlayerProfile(
        profileNameField.text.trim(),
        profileRaceCombo.selectedItem as RaceId
    )

    private fun directHostConfiguration(): HostConfiguration.Direct? {
        val local = DirectNet.localIpv4()
        val label = JTextField("Orion Desktop")
        val bind = JTextField(local)
        val advertised = JTextField(local)
        val port = JTextField(DirectNet.DEFAULT_SESSION_PORT.toString())
        val panel = JPanel(GridLayout(0, 2, 6, 6)).apply {
            add(JLabel("Table label"))
            add(label)
            add(JLabel("Concrete local bind address"))
            add(bind)
            add(JLabel("Concrete advertised address"))
            add(advertised)
            add(JLabel("TCP port"))
            add(port)
        }
        val result = JOptionPane.showConfirmDialog(
            this,
            panel,
            "Host a direct private table",
            JOptionPane.OK_CANCEL_OPTION
        )
        if (result != JOptionPane.OK_OPTION) return null
        return HostConfiguration.Direct(label.text, bind.text, advertised.text, port.text)
    }

    private fun relayHostConfiguration(): HostConfiguration.Relay? {
        val label = JTextField("Orion Desktop")
        val host = JTextField("127.0.0.1")
        val port = JTextField(DirectNet.DEFAULT_SESSION_PORT.toString())
        val pin = JTextField(64)
        val creatorCredential = JPasswordField(64)
        val warning = JTextArea(
            "Trusted relay mode. The relay terminates TLS and can read or alter routed game traffic. " +
                "Use only a relay you trust. Its SHA-256 certificate pin authenticates that exact relay. " +
                "The creator.key credential authorizes room creation. Only hosts need it. Never share it with guests."
        ).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            columns = 42
            rows = 6
            background = this@OrionDesktopFrame.background
            foreground = Color(248, 250, 252)
        }
        val panel = JPanel(BorderLayout(6, 6)).apply {
            add(warning, BorderLayout.NORTH)
            add(JPanel(GridLayout(0, 2, 6, 6)).apply {
                add(JLabel("Table label"))
                add(label)
                add(JLabel("Relay address"))
                add(host)
                add(JLabel("Relay port"))
                add(port)
                add(JLabel("Relay certificate pin (64 hex characters)"))
                add(pin)
                add(JLabel("Host creator credential (64 hex characters)"))
                add(creatorCredential)
            }, BorderLayout.CENTER)
        }
        val result = JOptionPane.showConfirmDialog(
            this,
            panel,
            "Host through a trusted relay",
            JOptionPane.OK_CANCEL_OPTION
        )
        if (result != JOptionPane.OK_OPTION) return null
        val creatorCredentialHex = String(creatorCredential.password)
        creatorCredential.text = ""
        return HostConfiguration.Relay(label.text, host.text, port.text, pin.text, creatorCredentialHex)
    }

    private fun beginHosting(configuration: HostConfiguration) {
        if (currentLease != null) return
        val profile = try {
            profileFromUi()
        } catch (failure: IllegalArgumentException) {
            showError("Invalid player profile", failure)
            return
        }
        val lease = prepareLease(profile, "Opening table. Offline actions are temporarily disabled.")
        lease.scope.launch {
            try {
                val route = when (configuration) {
                    is HostConfiguration.Direct -> {
                        val bind = parseEndpoint(configuration.bindHost, configuration.port)
                        requireConcreteBind(bind)
                        val advertised = parseEndpoint(configuration.advertisedHost, configuration.port)
                        HostRoute.Direct(bind, advertised).also {
                            lease.routeDescription = "Direct ${endpointText(advertised)}"
                        }
                    }
                    is HostConfiguration.Relay -> {
                        val relay = parseEndpoint(configuration.relayHost, configuration.port)
                        HostRoute.Relayed(
                            relay,
                            CertificatePin.parse(configuration.pin.trim()),
                            creatorCredentialFromHex(configuration.creatorCredential)
                        ).also {
                            lease.routeDescription = "Trusted relay ${endpointText(relay)}; relay can read or alter traffic"
                        }
                    }
                }
                val hosted = Tables.host(route, configuration.label.trim(), profile)
                if (!lease.attach(hosted)) {
                    hosted.close()
                    return@launch
                }
                lease.observe(hosted)
                if (route is HostRoute.Direct) {
                    lease.advertise(configuration.label, hosted.localEndpoint.port)
                }
                lease.requestRender(hosted)
            } catch (failure: Exception) {
                if (failure is CancellationException && !currentCoroutineContext().isActive) throw failure
                failConnection(lease, "Could not host table", failure)
            }
        }
    }

    private fun joinUsingInvitation() {
        if (currentLease != null) return
        val profile = try {
            profileFromUi()
        } catch (failure: IllegalArgumentException) {
            showError("Invalid player profile", failure)
            return
        }
        val invitationText = String(invitationField.password)
        if (invitationText.isBlank()) {
            JOptionPane.showMessageDialog(this, "Paste the host's private ORION-V2 invitation first.")
            return
        }
        invitationField.text = ""
        val lease = prepareLease(profile, "Joining table. Waiting for the secure session and host approval.")
        lease.scope.launch {
            try {
                val invitation = Invitation.fromPrivateText(invitationText)
                val joined = Tables.join(invitation, profile)
                if (!lease.attach(joined)) {
                    joined.close()
                    return@launch
                }
                lease.observe(joined)
                lease.requestRender(joined)
            } catch (failure: Exception) {
                if (failure is CancellationException && !currentCoroutineContext().isActive) throw failure
                failConnection(lease, "Could not join table", failure)
            }
        }
    }

    private fun prepareLease(profile: PlayerProfile, notice: String): TableLease {
        disconnectFromTable()
        val lease = TableLease(++generation, profile)
        currentLease = lease
        onlineScreen = TableScreen.Connecting
        onlineNotice = notice
        selectedSystemId = null
        refreshUi()
        return lease
    }

    private fun failConnection(lease: TableLease, prefix: String, failure: Throwable) {
        SwingUtilities.invokeLater {
            if (currentLease !== lease) return@invokeLater
            disconnectFromTable()
            showError(prefix, failure)
        }
    }

    private fun disconnectFromTable(notice: String? = null) {
        val oldLease = currentLease
        stopDiscovery()

        onlineBoard = null
        onlineMove = null
        onlineScreen = null
        onlineApplications = emptyList()
        commandInFlight = false
        tableOperationInFlight = false
        chatInFlight = false
        chatArea.text = ""
        chatInput.text = ""
        invitationField.text = ""
        onlineNotice = notice ?: "Offline actions are available."

        currentLease = null
        generation++
        selectValidLocalSystem()
        oldLease?.close()
        refreshUi()
    }

    private fun postTableRender(lease: TableLease, table: PlayerTable) {
        if (!lease.renderPending.compareAndSet(false, true)) return
        SwingUtilities.invokeLater {
            lease.renderPending.set(false)
            if (currentLease !== lease || lease.table !== table) return@invokeLater
            renderOnline(lease, table)
        }
    }

    private fun renderOnline(lease: TableLease, table: PlayerTable) {
        val screen = lease.latestScreen.get()
        if (screen is TableScreen.Closed) {
            disconnectFromTable("The table closed. Online view wiped; offline actions are available.")
            return
        }
        onlineScreen = screen
        onlineApplications = if (table is HostedTable) lease.latestApplications.get() else emptyList()
        updateChat(lease.latestChat.get())

        when (screen) {
            is TableScreen.Playing -> {
                val source = if (table is HostedTable) BoardSource.HOSTED_ONLINE else BoardSource.JOINED_ONLINE
                onlineBoard = screen.view.toUiGameBoard(screen.revision, source, screen.move != null)
                onlineMove = screen.move
                selectValidOnlineSystem()
            }
            else -> {
                onlineBoard = null
                onlineMove = null
                commandInFlight = false
            }
        }
        refreshUi()
    }

    private fun exportSave() {
        val lease = currentLease
        if (lease == null) {
            try {
                saveFile.writeText(json.encodeToString(localGameState))
                JOptionPane.showMessageDialog(this, "Saved cross-platform JSON to:\n${saveFile.absolutePath}")
            } catch (failure: Exception) {
                showError("Could not export save", failure)
            }
            return
        }

        val hosted = lease.table as? HostedTable ?: return
        if (onlineScreen !is TableScreen.Playing) return
        lease.scope.launch {
            try {
                val snapshot = hosted.snapshotForLocalSave()
                if (snapshot == null) {
                    postTableNotice(lease, hosted, "The authoritative campaign snapshot is not available yet.")
                    return@launch
                }
                saveFile.writeText(json.encodeToString(snapshot))
                SwingUtilities.invokeLater {
                    if (currentLease !== lease || lease.table !== hosted) return@invokeLater
                    JOptionPane.showMessageDialog(
                        this@OrionDesktopFrame,
                        "Saved the host's authoritative snapshot to:\n${saveFile.absolutePath}"
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                postTableNotice(lease, hosted, "Could not export authoritative snapshot: ${safeMessage(failure)}")
            }
        }
    }

    private fun importLocalSave() {
        if (currentLease != null) return
        if (!saveFile.exists()) {
            JOptionPane.showMessageDialog(this, "Place stellar_orion_save.json in Home directory.")
            return
        }
        try {
            localGameState = json.decodeFromString(saveFile.readText())
            selectedSystemId = localGameState.systems.firstOrNull()?.id
            refreshUi()
        } catch (failure: Exception) {
            showError("Could not import local save", failure)
        }
    }

    private fun rebuildTablePanel(table: PlayerTable?) {
        tablePanel.removeAll()
        tablePanel.layout = BoxLayout(tablePanel, BoxLayout.Y_AXIS)
        tablePanel.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)

        when (val screen = onlineScreen) {
            null -> addTableLabel("Offline. No table resources are open.")
            TableScreen.Connecting -> addTableLabel("Opening the secure table session…")
            TableScreen.AwaitingApproval -> {
                addTableLabel("Invitation presented.")
                addTableLabel("Waiting for explicit host approval.")
            }
            is TableScreen.Lobby -> {
                addTableLabel(screen.label, bold = true)
                addTableLabel("Your seat: ${screen.seat}")
                addTableLabel("Lobby players:")
                screen.players.forEach { player ->
                    addTableLabel("  ${player.seat}: ${player.profile.name} (${player.profile.race})")
                }
                if (table !is HostedTable) addTableLabel("The host starts the campaign.")
            }
            is TableScreen.Playing -> {
                addTableLabel("Campaign in progress", bold = true)
                addTableLabel("Your seat: ${screen.view.seat}")
                addTableLabel("Authoritative revision: ${screen.revision}")
            }
            TableScreen.Closed -> addTableLabel("Table closed.")
        }

        val hosted = table as? HostedTable
        if (hosted != null && (onlineScreen is TableScreen.Lobby || onlineScreen is TableScreen.Playing)) {
            addTableLabel(" ")
            addTableLabel("Private, one-use seat invitations", bold = true)
            addTableLabel("Copy and share each invitation privately. Its text is never logged.")
            GuestSeat.values().forEach { seat ->
                val button = JButton("Copy Seat $seat Invitation").apply {
                    alignmentX = LEFT_ALIGNMENT
                    isEnabled = !tableOperationInFlight
                    addActionListener { copySeatInvitation(lease = currentLease, hosted, seat) }
                }
                tablePanel.add(button)
            }
        }

        if (hosted != null) {
            addTableLabel(" ")
            addTableLabel("Pending applications", bold = true)
            if (onlineApplications.isEmpty()) addTableLabel("No pending applications.")
            onlineApplications.forEach { application ->
                addTableLabel("${application.proposedSeat}: ${application.profile.name} (${application.profile.race})")
                val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
                    alignmentX = LEFT_ALIGNMENT
                    add(JButton("Admit").apply {
                        isEnabled = !tableOperationInFlight
                        addActionListener { decideApplication(hosted, application, Decision.ADMIT) }
                    })
                    add(JButton("Decline").apply {
                        isEnabled = !tableOperationInFlight
                        addActionListener { decideApplication(hosted, application, Decision.DECLINE) }
                    })
                }
                tablePanel.add(buttons)
            }
        }

        val lobby = onlineScreen as? TableScreen.Lobby
        if (hosted != null && lobby != null) {
            addTableLabel(" ")
            tablePanel.add(JButton("Start Campaign for ${lobby.players.size} Human Seat(s)").apply {
                alignmentX = LEFT_ALIGNMENT
                isEnabled = onlineApplications.isEmpty() && !tableOperationInFlight
                addActionListener { startCampaign(hosted, lobby) }
            })
            if (onlineApplications.isNotEmpty()) addTableLabel("Admit or decline every application before starting.")
        }

        addTableLabel(" ")
        val notice = JTextArea(onlineNotice).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            background = tablePanel.background
            alignmentX = LEFT_ALIGNMENT
        }
        tablePanel.add(notice)
        tablePanel.revalidate()
        tablePanel.repaint()
    }

    private fun addTableLabel(text: String, bold: Boolean = false) {
        tablePanel.add(JLabel(plainText(text)).apply {
            alignmentX = LEFT_ALIGNMENT
            if (bold) font = font.deriveFont(Font.BOLD)
        })
    }

    private fun copySeatInvitation(lease: TableLease?, hosted: HostedTable, seat: GuestSeat) {
        if (lease == null || currentLease !== lease || tableOperationInFlight) return
        tableOperationInFlight = true
        rebuildTablePanel(hosted)
        lease.scope.launch {
            try {
                val invitationText = hosted.invite(seat).forSharing()
                SwingUtilities.invokeLater {
                    if (currentLease !== lease || lease.table !== hosted) return@invokeLater
                    tableOperationInFlight = false
                    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(invitationText), null)
                    onlineNotice = "Seat $seat invitation copied. Share it privately; a new offer replaces earlier offers for that seat."
                    rebuildTablePanel(hosted)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                postTableOperationFailure(lease, hosted, "Could not create seat invitation", failure)
            }
        }
    }

    private fun decideApplication(hosted: HostedTable, application: TableApplication, decision: Decision) {
        val lease = currentLease ?: return
        if (lease.table !== hosted || tableOperationInFlight) return
        tableOperationInFlight = true
        rebuildTablePanel(hosted)
        lease.scope.launch {
            try {
                val handled = hosted.decide(application, decision)
                postTableNotice(
                    lease,
                    hosted,
                    if (handled) "Application ${decision.name.lowercase()} processed."
                    else "Application was stale or already handled."
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                postTableOperationFailure(lease, hosted, "Could not decide application", failure)
            }
        }
    }

    private fun startCampaign(hosted: HostedTable, lobby: TableScreen.Lobby) {
        val lease = currentLease ?: return
        if (lease.table !== hosted || tableOperationInFlight || onlineApplications.isNotEmpty()) return
        tableOperationInFlight = true
        rebuildTablePanel(hosted)
        val race = lease.profile.race
        val settings = GameSettings(humanPlayerCount = lobby.players.size)
        lease.scope.launch {
            try {
                val started = hosted.start(race, settings)
                postTableNotice(
                    lease,
                    hosted,
                    if (started) "Campaign started." else "Campaign could not start. Check pending applications and lobby state."
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                postTableOperationFailure(lease, hosted, "Could not start campaign", failure)
            }
        }
    }

    private fun postTableNotice(lease: TableLease, table: PlayerTable, message: String) {
        SwingUtilities.invokeLater {
            if (currentLease !== lease || lease.table !== table) return@invokeLater
            tableOperationInFlight = false
            onlineNotice = message
            rebuildTablePanel(table)
        }
    }

    private fun postTableOperationFailure(lease: TableLease, table: PlayerTable, prefix: String, failure: Throwable) {
        postTableNotice(lease, table, "$prefix: ${safeMessage(failure)}")
    }

    private fun rebuildDecisionPanel() {
        decisionPanel.removeAll()
        decisionPanel.layout = BoxLayout(decisionPanel, BoxLayout.Y_AXIS)
        decisionPanel.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)

        val screen = onlineScreen
        if (screen !is TableScreen.Playing) {
            addDecisionLabel(if (currentLease == null) "Offline play uses Next Turn." else "No campaign decision is active.")
            decisionPanel.revalidate()
            decisionPanel.repaint()
            return
        }
        addDecisionLabel("Revision ${screen.revision} · ${screen.view.seat}")
        if (commandInFlight) addDecisionLabel("Submitting captured order…")
        val move = onlineMove
        if (move == null) {
            addDecisionLabel("Waiting for this seat's next decision.")
            decisionPanel.revalidate()
            decisionPanel.repaint()
            return
        }

        when (val decision = screen.view.decision) {
            MyDecision.Strategy -> {
                addDecisionLabel("Minimal desktop order palette. End the current strategy turn here.")
                addOrderButton("End Strategy Turn", Order.EndStrategyTurn)
            }
            is MyDecision.Battle -> {
                addDecisionLabel("Orbital battle · round ${decision.turn}")
                decision.winner?.let { winner -> addDecisionLabel("Winner: ${winner.value}") }
                addOrderButton("End Battle Round", Order.Battle(BattleOp.EndRound), legal = decision.winner == null)
                addOrderButton(
                    if (decision.winner == null) "Withdraw / Close Battle" else "Close Finished Battle",
                    Order.Battle(BattleOp.Close)
                )
            }
            is MyDecision.Landing -> {
                addDecisionLabel("Ground invasion · ${decision.troops} troops vs ${decision.garrison}")
                addDecisionLabel("Shields: ${decision.shields} · Tactic: ${decision.tactic.displayName}")
                addOrderButton(
                    "Orbital Bombardment",
                    Order.Landing(LandingOp.Bombard),
                    legal = decision.canBombard && !decision.finished
                )
                addOrderButton("Launch Invasion Wave", Order.Landing(LandingOp.Wave), legal = !decision.finished)
                addOrderButton("Close Invasion", Order.Landing(LandingOp.Close))
            }
            is MyDecision.Event -> {
                addDecisionLabel(decision.title)
                addDecisionLabel(decision.description)
                if (decision.choices.isEmpty()) {
                    addOrderButton("Acknowledge Event", Order.Event(decision.id, EventOp.Acknowledge))
                } else {
                    decision.choices.forEach { choice ->
                        addOrderButton(
                            "${choice.title} — ${choice.effect}",
                            Order.Event(decision.id, EventOp.Choose(choice.id))
                        )
                    }
                }
            }
            MyDecision.Waiting -> addDecisionLabel("Waiting for another seat.")
        }
        decisionPanel.revalidate()
        decisionPanel.repaint()
    }

    private fun addDecisionLabel(text: String) {
        decisionPanel.add(JLabel(plainText(text)).apply { alignmentX = LEFT_ALIGNMENT })
    }

    private fun addOrderButton(text: String, order: Order, legal: Boolean = true) {
        decisionPanel.add(JButton(plainText(text)).apply {
            alignmentX = LEFT_ALIGNMENT
            isEnabled = legal && onlineMove != null && !commandInFlight
            addActionListener {
                val lease = currentLease ?: return@addActionListener
                val table = lease.table ?: return@addActionListener
                val capturedWindow = onlineMove ?: return@addActionListener
                val capturedRevision = onlineBoard?.revision ?: return@addActionListener
                submitOrder(lease, table, capturedWindow, capturedRevision, order)
            }
        })
    }

    private fun submitOrder(
        lease: TableLease,
        table: PlayerTable,
        capturedWindow: MoveWindow,
        capturedRevision: Long,
        order: Order
    ) {
        if (commandInFlight || currentLease !== lease || onlineBoard?.revision != capturedRevision) return
        commandInFlight = true
        rebuildDecisionPanel()
        lease.scope.launch {
            try {
                val receipt = capturedWindow.play(order)
                lease.publishScreen(receipt.position, table)
                SwingUtilities.invokeLater {
                    if (currentLease !== lease || lease.table !== table) return@invokeLater
                    commandInFlight = false
                    onlineNotice = when (val result = receipt.result) {
                        is MoveResult.Accepted -> result.notice?.text ?: "Order accepted at revision ${result.revision}."
                        is MoveResult.Rejected -> "Order rejected at revision ${result.revision}: ${result.reason}."
                    }
                    rebuildDecisionPanel()
                    rebuildTablePanel(table)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                SwingUtilities.invokeLater {
                    if (currentLease !== lease || lease.table !== table) return@invokeLater
                    commandInFlight = false
                    onlineNotice = "Order failed: ${safeMessage(failure)}"
                    rebuildDecisionPanel()
                    rebuildTablePanel(table)
                }
            }
        }
    }

    private fun sendChat() {
        val lease = currentLease ?: return
        val table = lease.table ?: return
        if (chatInFlight || onlineScreen !is TableScreen.Lobby && onlineScreen !is TableScreen.Playing) return
        val text = chatInput.text
        if (text.isBlank() || text.toByteArray(Charsets.UTF_8).size > 256 || text.any { it.code < 0x20 || it.code == 0x7f }) {
            onlineNotice = "Chat must be printable and at most 256 UTF-8 bytes."
            rebuildTablePanel(table)
            return
        }
        chatInFlight = true
        updateButtonStates()
        lease.scope.launch {
            try {
                val accepted = table.sendChat(text)
                SwingUtilities.invokeLater {
                    if (currentLease !== lease || lease.table !== table) return@invokeLater
                    chatInFlight = false
                    if (accepted) chatInput.text = ""
                    onlineNotice = if (accepted) "Chat sent." else "Chat was not accepted by the table."
                    updateButtonStates()
                    rebuildTablePanel(table)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                SwingUtilities.invokeLater {
                    if (currentLease !== lease || lease.table !== table) return@invokeLater
                    chatInFlight = false
                    onlineNotice = "Chat failed: ${safeMessage(failure)}"
                    updateButtonStates()
                    rebuildTablePanel(table)
                }
            }
        }
    }

    private fun updateChat(messages: List<TableChat>) {
        chatArea.text = messages.joinToString("\n") { message ->
            "[${message.seat}] ${message.name}: ${message.text}"
        }
        chatArea.caretPosition = chatArea.document.length
    }

    private fun scanNearbyRooms() {
        if (currentLease != null || discoveryJob != null) return
        stopDiscovery()
        val scanIdentity = discoveryGeneration
        val found = mutableListOf<com.stellarorion.strategy.network.DiscoveredHost>()
        val scanner = UdpGameScanner()
        discoveryScanner = scanner
        try {
            scanner.start(
                onFound = { host ->
                    synchronized(found) {
                        if (found.none { it.hostIp == host.hostIp && it.port == host.port }) found.add(host)
                    }
                }
            )
        } catch (failure: Exception) {
            scanner.stop()
            discoveryScanner = null
            showError("Could not scan for UDP hints", failure)
            return
        }
        discoveryJob = applicationScope.launch {
            try {
                delay(3_500)
                val results = synchronized(found) { found.toList() }
                SwingUtilities.invokeLater {
                    if (discoveryGeneration != scanIdentity || currentLease != null) return@invokeLater
                    discoveryJob = null
                    updateButtonStates()
                    showDiscoveryHints(results)
                }
            } finally {
                scanner.stop()
                if (discoveryScanner === scanner) discoveryScanner = null
            }
        }
        updateButtonStates()
    }

    private fun showDiscoveryHints(results: List<com.stellarorion.strategy.network.DiscoveredHost>) {
        val message = buildString {
            appendLine("UDP announcements are unverified address hints only.")
            appendLine("They cannot authenticate a host and never trigger a connection.")
            appendLine("Ask the host for a private ORION-V2 invitation, then paste it above.")
            appendLine()
            if (results.isEmpty()) {
                append("No Orion announcements were heard on the local network.")
            } else {
                results.forEach { appendLine("UNVERIFIED: ${it.serviceName} — ${it.hostIp}:${it.port}") }
            }
        }
        JOptionPane.showMessageDialog(this, message)
    }

    private fun stopDiscovery() {
        discoveryGeneration++
        discoveryJob?.cancel()
        discoveryJob = null
        discoveryScanner?.stop()
        discoveryScanner = null
    }

    private fun refreshUi() {
        val lease = currentLease
        val state = if (lease == null) localGameState else onlineBoard?.gameState
        if (state == null) {
            statusLabel.text = when (onlineScreen) {
                TableScreen.AwaitingApproval -> "ONLINE  |  AWAITING HOST APPROVAL"
                is TableScreen.Lobby -> "ONLINE LOBBY  |  ${lease?.routeDescription ?: "Opening table"}"
                else -> "ONLINE  |  ${lease?.routeDescription ?: "OPENING TABLE"}"
            }
            infoArea.text = "No campaign is active in this table.\nOffline local state is hidden until you disconnect."
        } else {
            val player = state.empires.firstOrNull { it.id == state.playerEmpireId }
            val onlineNote = if (onlineBoard != null) {
                "  |  REV ${onlineBoard?.revision}  |  ${lease?.routeDescription}"
            } else ""
            statusLabel.text = "TURN ${state.turn}  |  ${player?.name ?: "Empire"}  |  ${player?.bc ?: 0} BC  |  " +
                "${player?.alloys ?: 0} Alloys  |  OS: ${System.getProperty("os.name")}$onlineNote"
            infoArea.text = inspectorText(state, onlineBoard?.observation)
        }

        rebuildTablePanel(lease?.table)
        rebuildDecisionPanel()
        updateButtonStates()
        mapPanel.repaint()
    }

    private fun updateButtonStates() {
        val offline = currentLease == null
        nextTurnButton.isEnabled = offline
        newGameButton.isEnabled = offline
        importButton.isEnabled = offline
        exportButton.isEnabled = offline ||
            currentLease?.table is HostedTable && onlineScreen is TableScreen.Playing
        hostDirectButton.isEnabled = offline
        hostRelayButton.isEnabled = offline
        joinButton.isEnabled = offline
        scanButton.isEnabled = offline && discoveryJob == null
        disconnectButton.isEnabled = !offline || discoveryJob != null
        profileNameField.isEnabled = offline
        profileRaceCombo.isEnabled = offline
        invitationField.isEnabled = offline
        val canChat = !offline && (onlineScreen is TableScreen.Lobby || onlineScreen is TableScreen.Playing)
        chatInput.isEnabled = canChat && !chatInFlight
        chatSendButton.isEnabled = canChat && !chatInFlight
    }

    private fun inspectorText(state: GameState, observation: BoardObservation?): String = buildString {
        appendLine("=== SECTOR INSPECTOR ===")
        if (observation != null) {
            appendLine("Knowledge is explicit: unsurveyed, stale, unknown, and observed empty are different.")
            appendLine()
        }
        val system = state.systems.firstOrNull { it.id == selectedSystemId }
        if (system != null) {
            val age = observationAge(observation, system.id)
            appendLine("System: ${system.name}")
            when (age) {
                ObservationAge.UNSURVEYED -> {
                    appendLine("UNSURVEYED. No current biome, occupation, or system details are known.")
                }
                ObservationAge.STALE -> {
                    appendLine("STALE SURVEY [${system.spectralClass}]. Live occupation and biome may have changed.")
                    if (system.isOrion) appendLine("Recorded as ancient Orion sector.")
                    system.anomaly?.let { appendLine("Recorded anomaly: ${it.title}") }
                }
                ObservationAge.LIVE -> {
                    appendLine("LIVE OBSERVATION [${system.spectralClass}].")
                    if (system.isOrion) appendLine("** ANCIENT ORION SECTOR **")
                    system.anomaly?.let { appendLine("Anomaly: ${it.title}") }
                }
            }
            appendLine()
            if (system.planets.isEmpty()) {
                when (age) {
                    ObservationAge.UNSURVEYED -> appendLine("No planet claims without a survey.")
                    ObservationAge.STALE -> appendLine("No planets recorded in the stale survey.")
                    ObservationAge.LIVE -> appendLine("Observed empty: no surveyed planets or colonies.")
                }
            }
            system.planets.forEach { planet ->
                if (observation == null) {
                    appendLine("* ${planet.name} (${planet.type}, ${planet.mineralRichness})")
                    appendLine("  Pop: ${planet.pops.size}/${planet.maxPopulation}  Owner: ${planet.owner ?: "Unclaimed"}")
                } else {
                    appendLine("* ${planet.name}")
                    appendLine("  Biome: ${biomeText(observation, planet, age)}")
                    appendLine("  Recorded minerals: ${planet.mineralRichness}")
                    appendLine("  Owner: ${ownershipText(state, observation, planet, age)}")
                    if (planet.owner == state.playerEmpireId) {
                        appendLine("  Own population: ${planet.pops.size}/${planet.maxPopulation}")
                    } else if (planet.maxPopulation > 0) {
                        appendLine("  Recorded maximum population: ${planet.maxPopulation}")
                    }
                }
                planet.landmark?.let { appendLine("  Recorded landmark: $it") }
            }
            if (observation != null) {
                val contacts = observation.sightings.count { it.at.value == system.id }
                if (contacts > 0) appendLine("Observed foreign contacts: $contacts (routes and compositions unknown)")
            }
        }
        appendLine("\n=== OWN TURN DIGEST ===")
        state.lastTurnSummary.forEach { appendLine("- $it") }
        observation?.ownFleets?.forEach { fleet ->
            if (fleet.journey == FleetJourney.UnknownTransit) {
                appendLine("- Task Force ${fleet.id.value.takeLast(4).uppercase()}: ${fleet.statusText(state.systems)}")
            }
        }
    }

    private fun observationAge(observation: BoardObservation?, systemId: String): ObservationAge {
        if (observation == null) return ObservationAge.LIVE
        if (observation.surveyedSystems.none { it.value == systemId }) return ObservationAge.UNSURVEYED
        if (observation.liveSystems.none { it.value == systemId }) return ObservationAge.STALE
        return ObservationAge.LIVE
    }

    private fun ownershipText(
        state: GameState,
        observation: BoardObservation,
        planet: Planet,
        age: ObservationAge
    ): String {
        val knowledge = observation.knownOwnership[PlanetId(planet.id)]
        return when (knowledge) {
            is Knowledge.Known -> {
                val owner = knowledge.value
                if (owner == null) "Unowned (observed)"
                else state.empires.firstOrNull { it.id == owner.value }?.name ?: owner.value
            }
            Knowledge.Unknown, null -> when (age) {
                ObservationAge.UNSURVEYED -> "Unknown (unsurveyed)"
                ObservationAge.STALE -> "Unknown (stale survey)"
                ObservationAge.LIVE -> "Unknown (no current occupation claim)"
            }
        }
    }

    private fun biomeText(observation: BoardObservation, planet: Planet, age: ObservationAge): String {
        return when (val knowledge = observation.currentBiomes[PlanetId(planet.id)]) {
            is Knowledge.Known -> knowledge.value.name
            Knowledge.Unknown, null -> when (age) {
                ObservationAge.UNSURVEYED -> "Unknown (unsurveyed)"
                ObservationAge.STALE -> "Unknown (stale survey)"
                ObservationAge.LIVE -> "Unknown (live biome unavailable)"
            }
        }
    }

    private fun selectValidLocalSystem() {
        if (localGameState.systems.none { it.id == selectedSystemId }) {
            selectedSystemId = localGameState.systems.firstOrNull()?.id
        }
    }

    private fun selectValidOnlineSystem() {
        val board = onlineBoard ?: return
        val systems = board.gameState.systems
        if (systems.any { it.id == selectedSystemId }) return
        val ownHome = systems.firstOrNull { system ->
            system.planets.any { it.owner == board.gameState.playerEmpireId }
        }
        val surveyed = systems.firstOrNull { system ->
            board.observation.surveyedSystems.any { it.value == system.id }
        }
        selectedSystemId = (ownHome ?: surveyed ?: systems.firstOrNull())?.id
    }

    private fun showError(prefix: String, failure: Throwable) {
        JOptionPane.showMessageDialog(this, "$prefix: ${safeMessage(failure)}")
    }

    inner class StarmapCanvasPanel : JPanel() {
        init {
            background = Color(3, 7, 18)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(event: MouseEvent) {
                    val state = if (currentLease == null) localGameState else onlineBoard?.gameState
                    val best = state?.systems?.minByOrNull { system ->
                        hypot((system.x * width - event.x).toDouble(), (system.y * height - event.y).toDouble())
                    }
                    if (best != null) {
                        selectedSystemId = best.id
                        refreshUi()
                    }
                }
            })
        }

        override fun paintComponent(graphics: Graphics) {
            super.paintComponent(graphics)
            val g2 = graphics as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val state = if (currentLease == null) localGameState else onlineBoard?.gameState
            if (state == null) {
                g2.color = Color(148, 163, 184)
                g2.drawString("No online campaign view. Local state remains hidden.", 24, 32)
                return
            }

            val observation = onlineBoard?.observation
            state.systems.forEach { system ->
                val sx = (system.x * width).toInt()
                val sy = (system.y * height).toInt()

                system.wormholeTargetId?.let { targetId ->
                    val other = state.systems.firstOrNull { it.id == targetId }
                    if (other != null) {
                        val previous = g2.stroke
                        g2.color = Color(139, 92, 246, 130)
                        g2.stroke = java.awt.BasicStroke(
                            1.4f,
                            java.awt.BasicStroke.CAP_BUTT,
                            java.awt.BasicStroke.JOIN_MITER,
                            10f,
                            floatArrayOf(6f, 6f),
                            0f
                        )
                        g2.drawLine(sx, sy, (other.x * width).toInt(), (other.y * height).toInt())
                        g2.stroke = previous
                    }
                }

                val age = observationAge(observation, system.id)
                val knownOwner = if (observation == null) {
                    system.planets.firstOrNull { it.owner != null }?.owner
                } else {
                    system.planets.firstNotNullOfOrNull { planet ->
                        when (val value = observation.knownOwnership[PlanetId(planet.id)]) {
                            is Knowledge.Known -> value.value?.value
                            Knowledge.Unknown, null -> null
                        }
                    }
                }
                val hasUnknownOwnership = observation != null && system.planets.any { planet ->
                    observation.knownOwnership[PlanetId(planet.id)] !is Knowledge.Known
                }
                val empireColor = state.empires.firstOrNull { it.id == knownOwner }?.colorHex
                g2.color = when {
                    age == ObservationAge.UNSURVEYED -> Color(71, 85, 105)
                    empireColor != null -> Color(empireColor.toInt(), true)
                    hasUnknownOwnership || age == ObservationAge.STALE -> Color(100, 116, 139)
                    else -> Color(148, 163, 184)
                }
                if (system.id == selectedSystemId) g2.drawOval(sx - 15, sy - 15, 30, 30)
                if (age == ObservationAge.UNSURVEYED || hasUnknownOwnership || age == ObservationAge.STALE) {
                    g2.drawOval(sx - 6, sy - 6, 12, 12)
                } else {
                    g2.fillOval(sx - 6, sy - 6, 12, 12)
                }
                if (observation?.sightings?.any { it.at.value == system.id } == true) {
                    g2.color = Color(239, 68, 68)
                    g2.drawOval(sx - 10, sy - 10, 20, 20)
                }
                val guardian = system.guardian?.takeIf { !it.defeated && age == ObservationAge.LIVE }
                if (guardian != null) {
                    g2.color = Color(239, 68, 68)
                    g2.drawString("G", sx - 3, sy - 15)
                }
                val suffix = when {
                    age == ObservationAge.UNSURVEYED -> " [unsurveyed]"
                    age == ObservationAge.STALE -> " [stale]"
                    system.planets.isEmpty() && observation != null -> " [observed empty]"
                    hasUnknownOwnership -> " [ownership unknown]"
                    else -> ""
                }
                g2.color = Color.WHITE
                g2.drawString(system.name + suffix, sx - 16, sy + 20)
            }
        }
    }

    private inner class TableLease(
        val identity: Long,
        val profile: PlayerProfile
    ) : Closeable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val renderPending = AtomicBoolean()
        val latestScreen = AtomicReference<TableScreen>(TableScreen.Connecting)
        val latestApplications = AtomicReference<List<TableApplication>>(emptyList())
        val latestChat = AtomicReference<List<TableChat>>(emptyList())

        @Volatile
        var table: PlayerTable? = null
            private set

        @Volatile
        var routeDescription = "Opening secure table"

        private val resourceLock = Any()
        private var closed = false
        private var advertiser: UdpGameAdvertiser? = null

        fun attach(newTable: PlayerTable): Boolean = synchronized(resourceLock) {
            if (closed) false else {
                table = newTable
                true
            }
        }

        fun advertise(label: String, port: Int) {
            synchronized(resourceLock) {
                if (closed) return
                advertiser = UdpGameAdvertiser().also { it.start(label, port) }
            }
        }

        fun observe(observedTable: PlayerTable) {
            publishScreen(observedTable.screen.value, observedTable)
            latestApplications.set((observedTable as? HostedTable)?.applications?.value.orEmpty())
            latestChat.set(observedTable.chat.value)
            scope.launch {
                observedTable.screen.collect { value -> publishScreen(value, observedTable) }
            }
            if (observedTable is HostedTable) {
                scope.launch {
                    observedTable.applications.collect { value ->
                        if (table !== observedTable) return@collect
                        latestApplications.set(value)
                        requestRender(observedTable)
                    }
                }
            }
            scope.launch {
                observedTable.chat.collect { value ->
                    if (table !== observedTable) return@collect
                    latestChat.set(value)
                    requestRender(observedTable)
                }
            }
        }

        fun publishScreen(value: TableScreen, source: PlayerTable) {
            if (table !== source) return
            val previous = latestScreen.get()
            if (previous is TableScreen.Closed) return
            if (previous is TableScreen.Playing && value is TableScreen.Playing && value.revision < previous.revision) return
            latestScreen.set(value)
            requestRender(source)
        }

        fun requestRender(source: PlayerTable) {
            if (table === source) postTableRender(this, source)
        }

        override fun close() {
            val resources = synchronized(resourceLock) {
                if (closed) return
                closed = true
                val ownedTable = table
                table = null
                ownedTable to advertiser
            }
            scope.cancel()
            resources.second?.stop()
            resources.first?.close()
        }
    }
}

private fun parseEndpoint(host: String, rawPort: String): InetSocketAddress {
    val port = rawPort.trim().toIntOrNull() ?: throw IllegalArgumentException("Port must be a number")
    require(port in 1..65535) { "Port must be in 1..65535" }
    require(host.isNotBlank()) { "Address is required" }
    return InetSocketAddress(InetAddress.getByName(host.trim()), port)
}

private fun requireConcreteBind(address: InetSocketAddress) {
    require(!address.isUnresolved && !address.address.isAnyLocalAddress && !address.address.isMulticastAddress) {
        "Bind a concrete local unicast address instead of a wildcard"
    }
}

private fun endpointText(address: InetSocketAddress): String = "${address.address.hostAddress}:${address.port}"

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

private fun plainText(text: String): String = text.replace("<", "&lt;")

private fun safeMessage(failure: Throwable): String = failure.message?.take(300) ?: failure.javaClass.simpleName

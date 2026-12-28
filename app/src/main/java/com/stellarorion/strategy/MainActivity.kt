package com.stellarorion.strategy

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Handshake
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.stellarorion.strategy.domain.model.GameState
import com.stellarorion.strategy.domain.model.GameStateStatus
import com.stellarorion.strategy.domain.model.MapOverlayMode
import com.stellarorion.strategy.domain.model.RaceId
import com.stellarorion.strategy.domain.model.TreatyKind
import com.stellarorion.strategy.domain.view.*
import com.stellarorion.strategy.network.*
import com.stellarorion.strategy.ui.AppTab
import com.stellarorion.strategy.ui.BoardInteraction
import com.stellarorion.strategy.ui.GameViewModel
import com.stellarorion.strategy.ui.LocalAnimationsEnabled
import com.stellarorion.strategy.ui.LocalAppStrings
import com.stellarorion.strategy.ui.LocalHapticsEnabled
import com.stellarorion.strategy.ui.LocalBoardInteraction
import com.stellarorion.strategy.ui.stringsFor
import com.stellarorion.strategy.ui.components.*
import com.stellarorion.strategy.ui.screens.*
import com.stellarorion.strategy.ui.theme.LocalHudAccent
import com.stellarorion.strategy.ui.theme.MonoNumericStyle
import com.stellarorion.strategy.ui.theme.OrionColors
import com.stellarorion.strategy.ui.theme.StellarOrionTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            val vm: GameViewModel = viewModel()
            val prefs by vm.appPreferences.collectAsState()
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalAppStrings provides stringsFor(prefs.language),
                LocalAnimationsEnabled provides prefs.animationsEnabled,
                LocalHapticsEnabled provides prefs.hapticsEnabled,
                LocalDensity provides androidx.compose.ui.unit.Density(
                    density = density.density,
                    fontScale = density.fontScale * prefs.uiScale.factor
                )
            ) {
                StellarOrionTheme(hudThemeMode = prefs.hudThemeMode) {
                    StellarOrionApp(vm = vm)
                }
            }
        }
    }
}

@Composable
fun StellarOrionApp(vm: GameViewModel) {
    val accent = LocalHudAccent.current
    val board by vm.board.collectAsState()
    val gameState = board.gameState
    val activeTab by vm.activeTab.collectAsState()
    val selectedSystemId by vm.selectedSystemId.collectAsState()
    val selectedCombatUnitId by vm.selectedCombatUnitId.collectAsState()
    val soundEnabled by vm.soundEnabled.collectAsState()
    val statusBanner by vm.statusBanner.collectAsState()
    val saveSlots by vm.saveSlots.collectAsState()
    val eventLogs by vm.eventLogs.collectAsState()
    val savedCustomRaces by vm.savedCustomRaces.collectAsState()
    val achievements by vm.achievements.collectAsState()
    val hudThemeMode by vm.hudThemeMode.collectAsState()
    val mapOverlayMode by vm.mapOverlayMode.collectAsState()
    val showTurnSummary by vm.showTurnSummary.collectAsState()
    val mpState by vm.multiplayerState.collectAsState()
    val mpLifecycle by vm.multiplayerLifecycle.collectAsState()
    val tableScreen by vm.tableScreen.collectAsState()
    val mpApplications by vm.multiplayerApplications.collectAsState()
    val mpChat by vm.multiplayerChat.collectAsState()
    val seatInvitations by vm.seatInvitations.collectAsState()
    val pendingOrder by vm.pendingOrder.collectAsState()
    val prefs by vm.appPreferences.collectAsState()
    val str = LocalAppStrings.current

    var showSaveLoad by remember { mutableStateOf(false) }
    var showCodex by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }
    var showMultiplayer by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showEndTurnConfirm by remember { mutableStateOf(false) }

    val tableOpen = mpLifecycle !is MultiplayerLifecycle.Closed
    val canOrder = board.canMove && !pendingOrder
    val canEndTurn = canOrder && if (board.source == BoardSource.LOCAL) {
        gameState.status == GameStateStatus.PLAYING
    } else {
        (tableScreen as? TableScreen.Playing)?.view?.decision is MyDecision.Strategy
    }
    val canSave = !pendingOrder && gameState.status != GameStateStatus.TITLE &&
        if (tableOpen) board.source == BoardSource.HOSTED_ONLINE && tableScreen is TableScreen.Playing else board.canSave
    val canLoad = board.canLoad && !tableOpen
    val canExport = canSave && board.canExport
    val canImport = canLoad && board.canImport

    LaunchedEffect(showSaveLoad, canSave, canLoad, canExport, canImport) {
        if (showSaveLoad && !canSave && !canLoad && !canExport && !canImport) showSaveLoad = false
    }

    LaunchedEffect(statusBanner) {
        if (statusBanner != null) {
            delay(3200)
            vm.clearBanner()
        }
    }

    val config = LocalConfiguration.current
    val isWide = config.screenWidthDp >= 720

    CompositionLocalProvider(LocalBoardInteraction provides BoardInteraction(board, pendingOrder)) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OrionColors.SpaceBlack)
    ) {
        if (gameState.status == GameStateStatus.TITLE) {
            TitleSetupScreen(
                savedCustomRaces = savedCustomRaces,
                mpConnected = mpState.isConnected,
                onSaveCustomRace = { vm.saveCustomRaceConfig(it) },
                onDeleteCustomRace = { vm.deleteCustomRaceConfig(it) },
                onLaunchCampaign = { raceId, settings -> vm.startGame(raceId, settings) },
                launchEnabled = !tableOpen || (mpState.isHost && tableScreen is TableScreen.Lobby),
                onOpenSaveLoad = { if (canLoad) showSaveLoad = true },
                onOpenMultiplayer = { showMultiplayer = true },
                onOpenSettings = { showSettings = true }
            )
        } else {
            val playerEmpire = gameState.empires.firstOrNull { it.id == gameState.playerEmpireId }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
            ) {
                TopTelemetryBar(
                    turn = gameState.turn,
                    empireName = playerEmpire?.name ?: "Empire",
                    treasuryBc = playerEmpire?.bc ?: 0,
                    alloys = playerEmpire?.alloys ?: 0,
                    crisisActive = gameState.crisis.isActive,
                    actingSeat = (tableScreen as? TableScreen.Playing)?.view?.public?.actingSeat,
                    viewerSeat = (tableScreen as? TableScreen.Playing)?.view?.seat,
                    soundEnabled = soundEnabled,
                    mpConnected = mpState.isConnected,
                    isWide = isWide,
                    nextTurnEnabled = canEndTurn,
                    saveLoadEnabled = canSave || canLoad || canExport || canImport,
                    onNextTurn = {
                        if (prefs.confirmEndTurn) showEndTurnConfirm = true else vm.nextTurn()
                    },
                    onToggleSound = { vm.toggleSound() },
                    onOpenSaveLoad = { showSaveLoad = true },
                    onOpenMultiplayer = { showMultiplayer = true },
                    onOpenCodex = { showCodex = true },
                    onOpenLogs = { showLogs = true },
                    onOpenSettings = { showSettings = true },
                    onReturnTitle = { vm.returnToTitle() }
                )

                if (isWide) {
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        NavigationRail(
                            containerColor = OrionColors.PanelSlate,
                            contentColor = OrionColors.TextSecondary
                        ) {
                            Spacer(Modifier.height(8.dp))
                            AppTab.entries.forEach { tab ->
                                val selected = activeTab == tab
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { vm.selectTab(tab) },
                                    icon = { Icon(tabIcon(tab), contentDescription = tab.label) },
                                    label = { Text(tabLabelShort(str, tab), fontSize = 11.sp, maxLines = 1) },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = accent,
                                        selectedTextColor = accent,
                                        indicatorColor = accent.copy(alpha = 0.16f),
                                        unselectedIconColor = OrionColors.TextSecondary,
                                        unselectedTextColor = OrionColors.TextSecondary
                                    )
                                )
                            }
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            ActiveTabViewport(
                                activeTab = activeTab,
                                gameState = gameState,
                                selectedSystemId = selectedSystemId,
                                mapOverlayMode = mapOverlayMode,
                                vm = vm
                            )
                        }
                    }
                } else {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        ActiveTabViewport(
                            activeTab = activeTab,
                            gameState = gameState,
                            selectedSystemId = selectedSystemId,
                            mapOverlayMode = mapOverlayMode,
                            vm = vm
                        )
                    }
                    NavigationBar(
                        containerColor = OrionColors.PanelSlate,
                        tonalElevation = 0.dp
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { vm.selectTab(tab) },
                                icon = { Icon(tabIcon(tab), contentDescription = tab.label) },
                                label = {
                                    Text(
                                        text = tabLabelShort(str, tab),
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = accent,
                                    selectedTextColor = accent,
                                    indicatorColor = accent.copy(alpha = 0.16f),
                                    unselectedIconColor = OrionColors.TextSecondary,
                                    unselectedTextColor = OrionColors.TextSecondary
                                )
                            )
                        }
                    }
                }
            }
        }

        // Transient feedback toast banner
        statusBanner?.let { msg ->
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeDrawingPadding()
                    .padding(top = 64.dp, start = 16.dp, end = 16.dp),
                color = OrionColors.SurfaceElevated,
                border = BorderStroke(1.dp, accent),
                shape = RoundedCornerShape(10.dp),
                shadowElevation = 6.dp
            ) {
                Text(
                    text = msg,
                    color = OrionColors.TextPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }

        // Hotseat Handoff Privacy Curtain
        if (gameState.awaitingHotseatHandoff) {
            val activeEmp = gameState.empires.firstOrNull { it.id == gameState.playerEmpireId }
            HotseatHandoffDialog(
                commanderName = activeEmp?.name ?: "Next Commander",
                turn = gameState.turn,
                onReady = { vm.confirmHotseatHandoff() }
            )
        }

        // Turn Digest
        gameState.pendingProposal?.let { prop ->
            val fromEmp = gameState.empires.firstOrNull { it.id == prop.fromEmpireId }
            AlertDialog(
                onDismissRequest = { vm.resolveProposal(false) },
                containerColor = OrionColors.PanelSlate,
                titleContentColor = LocalHudAccent.current,
                textContentColor = OrionColors.TextSecondary,
                title = { Text(str.proposalTitle) },
                text = {
                    Text(
                        "${fromEmp?.name ?: "An empire"} proposes a ${prop.kind.title}.\n\n" +
                            when (prop.kind) {
                                TreatyKind.TRADE -> "+35 BC/turn for both empires."
                                TreatyKind.RESEARCH -> "+8% research output per pact for both empires."
                                TreatyKind.NON_AGGRESSION -> "Neither empire may declare war while the pact holds."
                                TreatyKind.ALLIANCE -> "Deep cooperation; allied empires can win a diplomatic victory together."
                            }
                    )
                },
                confirmButton = {
                    Button(onClick = { vm.resolveProposal(true) }, enabled = canOrder) {
                        Text(str.proposalAccept)
                    }
                },
                dismissButton = {
                    OutlinedButton(onClick = { vm.resolveProposal(false) }, enabled = canOrder) {
                        Text(str.proposalDecline)
                    }
                }
            )
        }

        if (showTurnSummary && gameState.activeCombat == null && gameState.activeEvent == null && !gameState.awaitingHotseatHandoff) {
            TurnSummaryDialog(
                turn = gameState.turn,
                summaryItems = gameState.lastTurnSummary,
                onDismiss = { vm.dismissTurnSummary() }
            )
        }

        // Modals
        gameState.activeCombat?.let { combat ->
            TacticalCombatDialog(
                combat = combat,
                playerEmpireId = gameState.playerEmpireId,
                selectedUnitId = selectedCombatUnitId,
                onSelectUnit = { vm.selectCombatUnit(it) },
                onMoveUnit = { gx, gy -> vm.moveCombatUnit(gx, gy) },
                onOverdriveUnit = { vm.overdriveCombatUnit() },
                onRotateUnit = { cw -> vm.rotateCombatUnit(cw) },
                onAttackTarget = { vm.attackCombatTarget(it) },
                onEndTacticalTurn = { vm.endTacticalTurn() },
                onConcludeCombat = { vm.concludeCombat() },
                actionsEnabled = canOrder,
                online = board.source != BoardSource.LOCAL
            )
        }

        gameState.activeInvasion?.let { invasion ->
            InvasionDialog(
                invasion = invasion,
                onSetTactic = { vm.setInvasionTactic(it) },
                onBombard = { vm.bombardInvasion() },
                onStepInvasion = { vm.stepInvasion() },
                onConcludeInvasion = { vm.concludeInvasion() },
                actionsEnabled = canOrder,
                online = board.source != BoardSource.LOCAL
            )
        }

        gameState.activeEvent?.let { ev ->
            EventDialog(
                event = ev,
                onChoose = { vm.resolveEventChoice(it) },
                onDismiss = { vm.dismissEvent() },
                actionsEnabled = canOrder
            )
        }

        if (showMultiplayer) {
            val activeEmp = gameState.empires.firstOrNull { it.id == gameState.playerEmpireId }
            MultiplayerDialog(
                mpState = mpState,
                tableOpen = tableOpen,
                tableScreen = tableScreen,
                applications = mpApplications,
                chatMessages = mpChat,
                invitations = seatInvitations,
                defaultPlayerName = activeEmp?.leader ?: "Commander",
                defaultRace = activeEmp?.race ?: RaceId.TERRAN,
                defaultDirectAddress = vm.directAddressHint(),
                onHostDirect = { label, name, raceId, bind, advertised, port ->
                    vm.hostDirectMultiplayer(name, raceId, label, bind, advertised, port)
                },
                onHostRelay = { label, name, raceId, relay, port, pin, creatorCredential ->
                    vm.hostRelayMultiplayer(name, raceId, label, relay, port, pin, creatorCredential)
                },
                onJoin = { invitation, name, raceId -> vm.joinMultiplayer(invitation, name, raceId) },
                onGenerateInvitation = { vm.generateSeatInvitation(it) },
                onDecide = { application, decision -> vm.decideMultiplayerApplication(application, decision) },
                onScanStart = { vm.startDirectScan() },
                onScanStop = { vm.stopDirectScan() },
                onSendChat = { vm.sendMultiplayerChat(it) },
                onDisconnect = { vm.disconnectMultiplayer() },
                onDismiss = { showMultiplayer = false; vm.stopDirectScan() }
            )
        }

        if (showSettings) {
            SettingsDialog(
                prefs = prefs,
                onUpdate = { updated -> vm.updateAppPreferences { updated } },
                onDismiss = { showSettings = false }
            )
        }

        if (showEndTurnConfirm) {
            AlertDialog(
                onDismissRequest = { showEndTurnConfirm = false },
                containerColor = OrionColors.PanelSlate,
                titleContentColor = OrionColors.TextPrimary,
                textContentColor = OrionColors.TextSecondary,
                title = { Text(str.confirmTurnTitle) },
                text = { Text(str.confirmTurnText) },
                confirmButton = {
                    Button(onClick = { showEndTurnConfirm = false; vm.nextTurn() }, enabled = canEndTurn) {
                        Text(str.endTurnNow)
                    }
                },
                dismissButton = {
                    OutlinedButton(onClick = { showEndTurnConfirm = false }) {
                        Text(str.cancel)
                    }
                }
            )
        }

        if (showSaveLoad) {
            SaveLoadDialog(
                slots = saveSlots,
                canSaveCurrentGame = canSave,
                canLoadCurrentGame = canLoad,
                canExport = canExport,
                canImport = canImport,
                onSaveSlot = { vm.saveToSlot(it) },
                onLoadSlot = { vm.loadFromSlot(it) },
                onExportJson = { callback -> vm.exportCampaignJson(callback) },
                onImportJson = { vm.importCampaignJson(it) },
                onDismiss = { showSaveLoad = false }
            )
        }

        if (showCodex) {
            CodexDialog(
                achievements = achievements,
                currentTheme = hudThemeMode,
                onSetTheme = { vm.setHudTheme(it) },
                onDismiss = { showCodex = false }
            )
        }

        if (showLogs) {
            LogArchiveDialog(logs = eventLogs, onDismiss = { showLogs = false })
        }

        if (gameState.status == GameStateStatus.VICTORY || gameState.status == GameStateStatus.DEFEAT) {
            GameOverDialog(
                isVictory = gameState.status == GameStateStatus.VICTORY,
                victoryType = gameState.victoryType,
                winnerName = board.observation.campaignWinner?.let { winner ->
                    gameState.empires.firstOrNull { it.id == winner.value }?.name
                },
                turn = gameState.turn,
                onReturnToTitle = { vm.returnToTitle() }
            )
        }
    }
    }
}

@Composable
private fun ActiveTabViewport(
    activeTab: AppTab,
    gameState: GameState,
    selectedSystemId: String?,
    mapOverlayMode: MapOverlayMode,
    vm: GameViewModel
) {
    when (activeTab) {
        AppTab.STARMAP -> StarmapScreen(
            gameState = gameState,
            selectedSystemId = selectedSystemId,
            mapOverlayMode = mapOverlayMode,
            onSetMapOverlay = { vm.setMapOverlay(it) },
            onSelectSystem = { vm.selectSystem(it) },
            onColonizePlanet = { sysId, planetId -> vm.colonizePlanet(sysId, planetId) },
            onScanAnomaly = { vm.scanAnomaly(it) },
            onBuildMiningStation = { vm.buildMiningStation(it) },
            onBuildOrUpgradeStarbase = { vm.buildOrUpgradeStarbase(it) },
            onDispatchFleet = { fId, targetId -> vm.dispatchFleet(fId, targetId) },
            onSetFleetFormation = { fId, form -> vm.setFleetFormation(fId, form) },
            onTriggerCombat = { sysId, empId -> vm.triggerCombat(sysId, empId) },
            onEngagePlanet = { vm.engagePlanet(it) },
            onTriggerInvasion = { sysId, planetId, empId -> vm.triggerInvasion(sysId, planetId, empId) },
            onOpenColonyTab = { vm.selectTab(AppTab.COLONIES) }
        )
        AppTab.COLONIES -> ColonyScreen(
            gameState = gameState,
            selectedSystemId = selectedSystemId,
            onUpdateSliders = { pId, f, p, r -> vm.updateColonySliders(pId, f, p, r) },
            onToggleAutoGovernor = { vm.toggleAutoGovernor(it) },
            onRushBuyBuild = { vm.rushBuyBuild(it) },
            onQueueTerraform = { vm.queueTerraform(it) },
            onQueueBuilding = { pId, b -> vm.queueBuilding(pId, b) },
            onQueueShip = { pId, h -> vm.queueShip(pId, h) },
            onQueueCustomShip = { pId, d -> vm.queueCustomShip(pId, d) },
            onQueueMegastructure = { pId, m -> vm.queueMegastructure(pId, m) }
        )
        AppTab.TECH -> TechTreeScreen(
            gameState = gameState,
            onSelectResearch = { vm.selectResearch(it) },
            onSetResearchDirective = { vm.setResearchDirective(it) }
        )
        AppTab.SHIPYARD -> ShipDesignerScreen(
            gameState = gameState,
            onSaveDesign = { n, h, c, a, d, hp, cost -> vm.saveShipDesign(n, h, c, a, d, hp, cost) }
        )
        AppTab.FLEETS -> FleetScreen(
            gameState = gameState,
            onJumpToSystemOnStarmap = { sysId ->
                vm.selectSystem(sysId)
                vm.selectTab(AppTab.STARMAP)
            },
            onSetFleetFormation = { fId, form -> vm.setFleetFormation(fId, form) },
            onToggleAutoExplore = { vm.toggleFleetAutoExplore(it) },
            onMergeSystemFleets = { vm.mergeFleetsInSystem(it) }
        )
        AppTab.DIPLOMACY -> DiplomacyScreen(
            gameState = gameState,
            onDeclareWar = { vm.declareWar(it) },
            onProposePeace = { vm.proposePeace(it) },
            onFormAlliance = { vm.formAlliance(it) },
            onSignNonAggressionPact = { vm.signNonAggressionPact(it) },
            onSignTradeTreaty = { vm.signTradeTreaty(it) },
            onProposeResearchPact = { vm.proposeResearchPact(it) },
            onBreakTreaty = { vm.breakTreaty(it) },
            onExecuteEspionage = { id, m -> vm.executeEspionageMission(id, m) },
            onVoteSenate = { vm.voteSenate(it) },
            onTradeMarket = { res, buy -> vm.tradeMarketResource(res, buy) },
            onSetTaxRate = { vm.setTaxRate(it) },
            onSetGovernment = { vm.setGovernment(it) },
            onTogglePolicy = { vm.togglePolicy(it) },
            onHireLeader = { vm.hireLeader(it) }
        )
    }
}

@Composable
private fun TopTelemetryBar(
    turn: Int,
    empireName: String,
    treasuryBc: Int,
    alloys: Int,
    crisisActive: Boolean,
    actingSeat: Seat?,
    viewerSeat: Seat?,
    soundEnabled: Boolean,
    mpConnected: Boolean,
    isWide: Boolean,
    nextTurnEnabled: Boolean,
    saveLoadEnabled: Boolean,
    onNextTurn: () -> Unit,
    onToggleSound: () -> Unit,
    onOpenSaveLoad: () -> Unit,
    onOpenMultiplayer: () -> Unit,
    onOpenCodex: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    onReturnTitle: () -> Unit
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    Surface(
        color = OrionColors.PanelSlate,
        border = BorderStroke(1.dp, if (crisisActive) OrionColors.CrimsonDanger else OrionColors.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                Column {
                    Text(str.turn.uppercase(), style = MaterialTheme.typography.labelMedium, fontSize = 10.sp)
                    Text("$turn", style = MonoNumericStyle.copy(fontSize = 15.sp), color = accent)
                }
                Column {
                    Text("BC", style = MaterialTheme.typography.labelMedium, fontSize = 10.sp)
                    Text("$treasuryBc", style = MonoNumericStyle.copy(fontSize = 15.sp), color = OrionColors.AmberGold)
                }
                Column {
                    Text("ALLOYS", style = MaterialTheme.typography.labelMedium, fontSize = 10.sp)
                    Text("$alloys", style = MonoNumericStyle.copy(fontSize = 15.sp), color = OrionColors.EmeraldSuccess)
                }
                if (isWide) {
                    Text(
                        text = if (crisisActive) "CRISIS: $empireName" else empireName,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (crisisActive) OrionColors.CrimsonDanger else OrionColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            var menuExpanded by remember { mutableStateOf(false) }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenMultiplayer, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.Hub, contentDescription = "LAN Multiplayer", tint = if (mpConnected) OrionColors.EmeraldSuccess else OrionColors.TextSecondary)
                }
                IconButton(onClick = onOpenSaveLoad, enabled = saveLoadEnabled, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.Save, contentDescription = "Save / Load / Sync", tint = accent)
                }
                if (isWide) {
                    IconButton(onClick = onOpenLogs, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Default.History, contentDescription = "Chronicle Log", tint = OrionColors.TextPrimary)
                    }
                    IconButton(onClick = onOpenCodex, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Default.MenuBook, contentDescription = "Codex & Themes", tint = OrionColors.TextPrimary)
                    }
                    IconButton(onClick = onToggleSound, modifier = Modifier.size(44.dp)) {
                        Icon(if (soundEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff, contentDescription = "Audio", tint = OrionColors.TextPrimary)
                    }
                    IconButton(onClick = onReturnTitle, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Default.Home, contentDescription = "Title Menu", tint = OrionColors.TextSecondary)
                    }
                } else {
                    Box {
                        IconButton(onClick = onOpenSettings, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Default.Settings, contentDescription = str.settings, tint = OrionColors.TextPrimary)
                        }
                        IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Command Menu", tint = OrionColors.TextPrimary)
                        }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }, containerColor = OrionColors.SurfaceElevated) {
                            DropdownMenuItem(
                                text = { Text(str.settings) },
                                leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                onClick = { menuExpanded = false; onOpenSettings() }
                            )
                            DropdownMenuItem(
                                text = { Text(str.multiplayer) },
                                leadingIcon = { Icon(Icons.Default.Hub, contentDescription = null, tint = if (mpConnected) OrionColors.EmeraldSuccess else accent) },
                                onClick = { menuExpanded = false; onOpenMultiplayer() }
                            )
                            DropdownMenuItem(
                                text = { Text(str.chronicleLog) },
                                leadingIcon = { Icon(Icons.Default.History, contentDescription = null) },
                                onClick = { menuExpanded = false; onOpenLogs() }
                            )
                            DropdownMenuItem(
                                text = { Text(str.codexThemes) },
                                leadingIcon = { Icon(Icons.Default.MenuBook, contentDescription = null) },
                                onClick = { menuExpanded = false; onOpenCodex() }
                            )
                            DropdownMenuItem(
                                text = { Text(if (soundEnabled) str.soundOff else str.soundOn) },
                                leadingIcon = { Icon(if (soundEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff, contentDescription = null) },
                                onClick = { menuExpanded = false; onToggleSound() }
                            )
                            DropdownMenuItem(
                                text = { Text(str.quitToTitle) },
                                leadingIcon = { Icon(Icons.Default.Home, contentDescription = null) },
                                onClick = { menuExpanded = false; onReturnTitle() }
                            )
                        }
                    }
                }
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = onNextTurn,
                    enabled = nextTurnEnabled,
                    modifier = Modifier.height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF021017)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when {
                            actingSeat == null -> if (isWide) str.nextTurn.uppercase() else str.turn.uppercase()
                            actingSeat == viewerSeat -> "YOUR TURN"
                            else -> "WAIT ${actingSeat.name}"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

private fun tabIcon(tab: AppTab): ImageVector = when (tab) {
    AppTab.STARMAP -> Icons.Default.Star
    AppTab.COLONIES -> Icons.Default.Public
    AppTab.TECH -> Icons.Default.Science
    AppTab.SHIPYARD -> Icons.Default.Build
    AppTab.FLEETS -> Icons.Default.RocketLaunch
    AppTab.DIPLOMACY -> Icons.Default.Handshake
}

/** Compact tab labels for the narrow bottom bar / rail (localized). */
private fun tabLabelShort(str: com.stellarorion.strategy.ui.AppStrings, tab: AppTab): String = when (tab) {
    AppTab.STARMAP -> str.tabStarmap
    AppTab.COLONIES -> str.tabColonies
    AppTab.TECH -> str.tabResearch
    AppTab.SHIPYARD -> str.tabShipyard
    AppTab.FLEETS -> str.tabFleets
    AppTab.DIPLOMACY -> str.tabDiplomacy
}

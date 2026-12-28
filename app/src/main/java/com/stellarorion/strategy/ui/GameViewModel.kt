package com.stellarorion.strategy.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stellarorion.strategy.audio.NativeSoundEngine
import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.data.local.*
import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import com.stellarorion.strategy.domain.view.*
import com.stellarorion.strategy.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

enum class AppTab(val label: String) {
    STARMAP("Starmap"),
    COLONIES("Colonies"),
    TECH("Research"),
    SHIPYARD("Shipyard"),
    FLEETS("Fleets"),
    DIPLOMACY("Diplomacy")
}

class GameViewModel(application: Application) : AndroidViewModel(application) {

    private val db = OrionDatabase.getInstance(application)
    private val dao = db.orionDao()
    val sound = NativeSoundEngine(application)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _gameState = MutableStateFlow(GameState())
    val gameState: StateFlow<GameState> = _gameState.asStateFlow()

    private var localRevision = 0L
    private var localState: GameState
        get() = _gameState.value
        set(value) {
            localRevision++
            _board.value = localBoard(value, localRevision)
            _gameState.value = value
        }
    private val _board = MutableStateFlow(localBoard(GameState()))
    val board: StateFlow<UiGameBoard> = _board.asStateFlow()

    private val _activeTab = MutableStateFlow(AppTab.STARMAP)
    val activeTab: StateFlow<AppTab> = _activeTab.asStateFlow()

    private val _selectedSystemId = MutableStateFlow<String?>(null)
    val selectedSystemId: StateFlow<String?> = _selectedSystemId.asStateFlow()

    private val _selectedCombatUnitId = MutableStateFlow<String?>("atk_1")
    val selectedCombatUnitId: StateFlow<String?> = _selectedCombatUnitId.asStateFlow()

    private val _soundEnabled = MutableStateFlow(true)
    val soundEnabled: StateFlow<Boolean> = _soundEnabled.asStateFlow()

    private val prefsStore = AppPreferencesStore(application)
    private val _appPreferences = MutableStateFlow(prefsStore.load())
    val appPreferences: StateFlow<AppPreferences> = _appPreferences.asStateFlow()

    private val _hudThemeMode = MutableStateFlow(_appPreferences.value.hudThemeMode)
    val hudThemeMode: StateFlow<HudThemeMode> = _hudThemeMode.asStateFlow()

    private val _mapOverlayMode = MutableStateFlow(_appPreferences.value.mapOverlayMode)
    val mapOverlayMode: StateFlow<MapOverlayMode> = _mapOverlayMode.asStateFlow()

    init {
        sound.soundEnabled = _appPreferences.value.soundEnabled
    }

    private val _showTurnSummary = MutableStateFlow(false)
    val showTurnSummary: StateFlow<Boolean> = _showTurnSummary.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val mpManager = MultiplayerSyncManager(application)
    val multiplayerState: StateFlow<MultiplayerUiState> = mpManager.uiState
    val multiplayerLifecycle: StateFlow<MultiplayerLifecycle> = mpManager.lifecycleState
    val multiplayerApplications: StateFlow<List<TableApplication>> = mpManager.applications
    val multiplayerChat: StateFlow<List<TableChat>> = mpManager.chatMessages
    val seatInvitations: StateFlow<Map<GuestSeat, String>> = mpManager.invitations

    private data class OnlinePosition(
        val generation: Long,
        val position: TableScreen.Playing
    )

    private var onlinePosition: OnlinePosition? = null
    private var onlineRevision = -1L
    private val _tableScreen = MutableStateFlow<TableScreen?>(null)
    val tableScreen: StateFlow<TableScreen?> = _tableScreen.asStateFlow()
    private val _pendingOrder = MutableStateFlow(false)
    val pendingOrder: StateFlow<Boolean> = _pendingOrder.asStateFlow()

    init {
        viewModelScope.launch {
            mpManager.activeTable.collectLatest { active ->
                onlinePosition = null
                onlineRevision = -1L
                _pendingOrder.value = false
                _tableScreen.value = null
                _board.value.resetForTableChange(attached = active != null)?.let(::publishLocal)
                if (active == null) return@collectLatest
                active.table.screen.collect { screen ->
                    if (mpManager.activeTable.value?.generation != active.generation) return@collect
                    _tableScreen.value = screen
                    when (screen) {
                        is TableScreen.Playing -> publishOnline(active, screen)
                        TableScreen.Closed -> {
                            onlinePosition = null
                            _statusBanner.value = "Table closed. Rejoin with a fresh invitation."
                            if (_board.value.source != BoardSource.LOCAL) publishLocal(GameState())
                        }
                        else -> onlinePosition = null
                    }
                }
            }
        }
    }

    val saveSlots: StateFlow<List<SaveSlotEntity>> = dao.observeSaveSlots()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val eventLogs: StateFlow<List<EventLogEntity>> = dao.observeEventLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val savedCustomRaces: StateFlow<List<CustomRaceConfig>> = dao.observeCustomRaces()
        .map { list ->
            list.mapNotNull { entity ->
                runCatching { json.decodeFromString<CustomRaceConfig>(entity.serializedConfig) }.getOrNull()
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val achievements: StateFlow<List<AchievementEntity>> = dao.observeAchievements()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun selectTab(tab: AppTab) {
        sound.playClick()
        _activeTab.value = tab
    }

    fun setHudTheme(mode: HudThemeMode) {
        sound.playClick()
        updateAppPreferences { it.copy(hudThemeMode = mode) }
    }

    fun setMapOverlay(mode: MapOverlayMode) {
        updateAppPreferences { it.copy(mapOverlayMode = mode) }
    }

    fun toggleSound() {
        updateAppPreferences { it.copy(soundEnabled = !it.soundEnabled) }
        sound.soundEnabled = _appPreferences.value.soundEnabled
    }

    /** Central preference mutation: persists to SharedPreferences and syncs legacy flows. */
    fun updateAppPreferences(transform: (AppPreferences) -> AppPreferences) {
        val next = transform(_appPreferences.value)
        _appPreferences.value = next
        prefsStore.save(next)
        _soundEnabled.value = next.soundEnabled
        _hudThemeMode.value = next.hudThemeMode
        _mapOverlayMode.value = next.mapOverlayMode
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun dismissTurnSummary() {
        sound.playClick()
        _showTurnSummary.value = false
    }

    fun confirmHotseatHandoff() {
        sound.playClick()
        if (mpManager.activeTable.value != null) return
        val state = _gameState.value
        localState = state.copy(awaitingHotseatHandoff = false)
        val playerHome = state.systems.firstOrNull { s -> s.planets.any { it.owner == state.playerEmpireId } }
        if (playerHome != null) _selectedSystemId.value = playerHome.id
    }

    // ==================== MULTIPLAYER CONTROLS ====================
    fun hostDirectMultiplayer(
        name: String,
        raceId: RaceId,
        label: String,
        bindAddress: String,
        advertisedAddress: String,
        port: Int = DirectNet.DEFAULT_SESSION_PORT
    ) {
        sound.playClick()
        if (!canOpenTable()) return
        mpManager.hostDirect(label, name, raceId, bindAddress, advertisedAddress, port)
    }

    fun hostRelayMultiplayer(
        name: String,
        raceId: RaceId,
        label: String,
        relayAddress: String,
        port: Int = DirectNet.DEFAULT_SESSION_PORT,
        certificatePin: String,
        creatorCredential: String
    ) {
        sound.playClick()
        if (!canOpenTable()) return
        mpManager.hostRelay(label, name, raceId, relayAddress, port, certificatePin, creatorCredential)
    }

    fun joinMultiplayer(privateInvitation: String, name: String, raceId: RaceId) {
        sound.playClick()
        if (!canOpenTable()) return
        mpManager.joinWithInvitation(privateInvitation, name, raceId)
    }

    private fun canOpenTable(): Boolean {
        if (_gameState.value.status == GameStateStatus.TITLE) return true
        _statusBanner.value = "Return to the title before opening an online table."
        return false
    }

    fun directAddressHint(): String = mpManager.detectLocalIpAddress()

    fun startDirectScan() {
        sound.playClick()
        mpManager.startDirectScan()
    }

    fun stopDirectScan() = mpManager.stopDirectScan()

    fun generateSeatInvitation(seat: GuestSeat) = mpManager.createInvitation(seat)

    fun decideMultiplayerApplication(application: TableApplication, decision: Decision) =
        mpManager.decide(application, decision)

    fun sendMultiplayerChat(msg: String) = mpManager.sendChat(msg)

    fun disconnectMultiplayer() {
        sound.playClick()
        mpManager.disconnect()
        onlinePosition = null
        _pendingOrder.value = false
        _tableScreen.value = null
        if (_board.value.source != BoardSource.LOCAL) publishLocal(GameState())
    }

    // ==================== CUSTOM RACES ====================
    fun saveCustomRaceConfig(config: CustomRaceConfig) {
        sound.playClick()
        viewModelScope.launch {
            val payload = withContext(Dispatchers.Default) { json.encodeToString(config) }
            dao.upsertCustomRace(CustomRaceEntity(config.id, config.name, payload))
            _statusBanner.value = "Saved custom empire '${config.name}'."
        }
    }

    fun deleteCustomRaceConfig(id: String) {
        sound.playClick()
        viewModelScope.launch {
            dao.deleteCustomRace(id)
        }
    }

    fun startGame(raceId: RaceId, settings: GameSettings) {
        sound.playVictory()
        val active = mpManager.activeTable.value
        if (active != null) {
            if (active !is ActiveTable.Hosting) {
                _statusBanner.value = "Only the host can start this campaign."
            } else if (_tableScreen.value !is TableScreen.Lobby) {
                _statusBanner.value = "The online campaign is not waiting in its lobby."
            } else {
                viewModelScope.launch {
                    if (!mpManager.startHosted(raceId, settings)) {
                        _statusBanner.value = "The host could not start the campaign. Resolve pending applications first."
                    }
                }
            }
            return
        }
        val generation = mpManager.localCampaignGeneration()
        if (generation == null) {
            _statusBanner.value = "Wait for the online table attempt to finish before starting an offline campaign."
            return
        }
        val started = mpManager.runLocalCampaign(generation) {
            val initial = GameEngine.createNewGame(raceId, settings)
            publishLocal(initial)
            _selectedSystemId.value = initial.systems.firstOrNull()?.id
            _activeTab.value = AppTab.STARMAP
            _showTurnSummary.value = false

            if (raceId == RaceId.CUSTOM) unlockAchievement("custom_empire")
            if (settings.humanPlayerCount > 1) unlockAchievement("hotseat_launch")

            viewModelScope.launch {
                dao.clearLogs()
                val trait = GameData.resolveEffectiveRaceTrait(raceId, settings.customRace)
                dao.insertLogs(
                    listOf(
                        EventLogEntity(
                            turn = 1,
                            category = "SYSTEM",
                            message = "Turn 1: ${trait.name} (${settings.galaxyShape.displayName}, ${settings.researchMode.displayName}) launched."
                        )
                    )
                )
            }
        }
        if (!started) {
            _statusBanner.value = "Wait for the online table attempt to finish before starting an offline campaign."
        }
    }

    fun returnToTitle() {
        sound.playClick()
        val wasOnline = mpManager.activeTable.value != null || _board.value.source != BoardSource.LOCAL
        mpManager.disconnect()
        onlinePosition = null
        _pendingOrder.value = false
        _tableScreen.value = null
        if (wasOnline) {
            publishLocal(GameState())
            _selectedSystemId.value = null
        } else {
            localState = _gameState.value.copy(status = GameStateStatus.TITLE)
        }
    }

    fun selectSystem(systemId: String?) {
        sound.playClick()
        _selectedSystemId.value = systemId
    }

    fun nextTurn() {
        sound.playTurnEnd()
        if (submitOnline { Order.EndStrategyTurn }) return
        val prevTurn = _gameState.value.turn
        val result = GameEngine.processNextTurn(_gameState.value)
        publishLocal(result.nextState)
        if (result.nextState.status == GameStateStatus.VICTORY) unlockAchievement("victory_achieved")

        val prefs = _appPreferences.value
        if (prefs.autosaveEnabled &&
            result.nextState.turn % prefs.autosaveInterval.turns == 0
        ) {
            saveToSlot(AUTOSAVE_SLOT)
            _statusBanner.value = if (prefs.language == AppLanguage.GERMAN) {
                "Autospeichern: Runde ${result.nextState.turn}"
            } else {
                "Autosaved at turn ${result.nextState.turn}"
            }
        }

        val nextCombat = result.nextState.activeCombat
        if (nextCombat != null) {
            _selectedCombatUnitId.value = nextCombat.units.firstOrNull {
                it.empireId == result.nextState.playerEmpireId
            }?.id
        } else if (result.nextState.turn > prevTurn && !result.nextState.awaitingHotseatHandoff) {
            _showTurnSummary.value = true
        }

        viewModelScope.launch {
            val entities = result.generatedLogs.map { msg ->
                EventLogEntity(
                    turn = result.nextState.turn,
                    category = when {
                        msg.contains("[EVENT]") -> "EVENT"
                        msg.contains("[SENATE]") -> "SENATE"
                        msg.contains("[CRISIS]") -> "CRISIS"
                        msg.contains("[WAR]") || msg.contains("[PEACE]") || msg.contains("[INVASION]") -> "WAR"
                        else -> "TURN"
                    },
                    message = msg
                )
            }
            if (entities.isNotEmpty()) dao.insertLogs(entities)
        }
    }

    // ==================== GOVERNMENT, POLICIES & LEADERS ====================
    fun setGovernment(gov: GovernmentType) {
        sound.playClick()
        if (submitOnline { Order.Empire(EmpireOp.Government(gov)) }) return
        val state = _gameState.value
        localState = state.copy(
            empires = state.empires.map { if (it.id == state.playerEmpireId) it.copy(government = gov) else it }
        )
        _statusBanner.value = "Adopted ${gov.displayName}."
    }

    fun togglePolicy(edict: PolicyEdict) {
        sound.playClick()
        if (submitOnline { position ->
            Order.Empire(EmpireOp.Policy(edict, on = edict !in position.view.me.policies))
        }) return
        val state = _gameState.value
        localState = state.copy(
            empires = state.empires.map { emp ->
                if (emp.id != state.playerEmpireId) emp else {
                    val next = if (emp.activePolicies.contains(edict)) emp.activePolicies - edict
                    else (emp.activePolicies + edict).take(3)
                    emp.copy(activePolicies = next)
                }
            }
        )
    }

    fun hireLeader(leaderId: String) {
        sound.playVictory()
        if (submitOnline { Order.Empire(EmpireOp.Recruit(LeaderId(leaderId))) }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val candidate = player.availableLeaders.firstOrNull { it.id == leaderId } ?: return
        if (player.bc < candidate.hireCostBc) {
            _statusBanner.value = "Need ${candidate.hireCostBc} BC to recruit ${candidate.name}."
            return
        }
        val autoTarget = when (candidate.role) {
            LeaderRole.ADMIRAL -> state.fleets.firstOrNull { it.empireId == player.id }?.id
            LeaderRole.GOVERNOR -> state.systems.flatMap { it.planets }.firstOrNull { it.owner == player.id }?.id
            LeaderRole.SCIENTIST -> "empire_science"
        }
        val hired = candidate.copy(assignedTargetId = autoTarget)
        val updatedEmpires = state.empires.map { emp ->
            if (emp.id != player.id) emp else emp.copy(
                bc = emp.bc - candidate.hireCostBc,
                leaders = emp.leaders + hired,
                availableLeaders = emp.availableLeaders.filterNot { it.id == leaderId }
            )
        }
        val updatedFleets = if (hired.role == LeaderRole.ADMIRAL && autoTarget != null) {
            state.fleets.map { if (it.id == autoTarget) it.copy(admiralId = hired.id) else it }
        } else state.fleets
        localState = state.copy(empires = updatedEmpires, fleets = updatedFleets)
        unlockAchievement("hire_leader")
        _statusBanner.value = "Recruited ${hired.name} (${hired.role.displayName})."
    }

    // ==================== COLONIZATION & STARMAP ====================
    fun colonizePlanet(systemId: String, planetId: String) {
        sound.playClick()
        if (submitOnline { Order.AtPlanet(PlanetId(planetId), OrbitOp.SETTLE) }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        // Colonization requires a colony ship in orbit of the target system; it is consumed on use.
        val targetSystem = state.systems.firstOrNull { it.id == systemId }
        val activeGuardian = targetSystem?.guardian?.takeIf { !it.defeated }
        if (activeGuardian != null) {
            _statusBanner.value = "The ${activeGuardian.name} (power ${activeGuardian.power}) blocks colonization of ${targetSystem.name}. Destroy it first!"
            sound.playClick()
            return
        }
        val carrier = state.fleets.firstOrNull { f ->
            f.empireId == player.id && f.originSystemId == systemId && f.targetSystemId == null &&
                f.ships.any { GameEngine.hullOf(it.designId, player) == HullSize.COLONY_SHIP && it.count > 0 }
        }
        if (carrier == null) {
            _statusBanner.value = "Requires a colony ship in orbit of ${systemName(systemId)} to colonize."
            return
        }
        val updatedSystems = state.systems.map { sys ->
            if (sys.id != systemId) sys
            else sys.copy(
                exploredBy = (sys.exploredBy + player.id).distinct(),
                planets = sys.planets.map { p ->
                    if (p.id != planetId || p.owner != null) p
                    else p.copy(
                        owner = player.id,
                        pops = listOf(
                            PopUnit("pop_${UUID.randomUUID().toString().take(6)}", player.race, PopJob.WORKER, 85),
                            PopUnit("pop_${UUID.randomUUID().toString().take(6)}", player.race, PopJob.SCIENTIST, 85)
                        )
                    )
                }
            )
        }
        val updatedFleets = state.fleets.mapNotNull { f ->
            if (f.id != carrier.id) return@mapNotNull f
            val ships = f.ships.mapNotNull { s ->
                if (GameEngine.hullOf(s.designId, player) == HullSize.COLONY_SHIP) {
                    val remaining = s.count - 1
                    if (remaining > 0) s.copy(count = remaining) else null
                } else s
            }
            if (ships.isEmpty()) null else f.copy(ships = ships)
        }
        localState = state.copy(systems = updatedSystems, fleets = updatedFleets)
        unlockAchievement("first_colony")
        logMessage("Colonized new planet in ${systemName(systemId)} (colony ship consumed).")
        _statusBanner.value = "Colony established in ${systemName(systemId)}."
    }

    fun scanAnomaly(systemId: String) {
        sound.playVictory()
        if (submitOnline { Order.System(BeaconId(systemId), SystemOp.SCAN) }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val sys = state.systems.firstOrNull { it.id == systemId } ?: return
        val anomaly = sys.anomaly ?: return
        if (sys.anomalyScannedBy.contains(player.id)) return

        val updatedEmpires = state.empires.map { emp ->
            if (emp.id != player.id) emp else when (anomaly) {
                AnomalyType.PRECURSOR_RUINS -> {
                    val tid = emp.currentTechId
                    val map = emp.techProgress.toMutableMap()
                    if (tid != null) map[tid] = (map[tid] ?: 0) + 180
                    emp.copy(bc = emp.bc + 100, techProgress = map)
                }
                AnomalyType.ANCIENT_SHIPYARD -> emp.copy(alloys = emp.alloys + 80, neutronium = emp.neutronium + 10)
                AnomalyType.XENON_CRYSTAL_VEIN -> emp.copy(xenon = emp.xenon + 15)
                AnomalyType.SUBSPACE_RIFT -> emp.copy(antimatter = emp.antimatter + 10)
                AnomalyType.PIRATE_CACHE -> emp.copy(bc = emp.bc + 250)
            }
        }
        val updatedSystems = state.systems.map {
            if (it.id == systemId) it.copy(anomalyScannedBy = it.anomalyScannedBy + player.id, exploredBy = (it.exploredBy + player.id).distinct())
            else it
        }
        localState = state.copy(empires = updatedEmpires, systems = updatedSystems)
        _statusBanner.value = "Anomaly scanned: ${anomaly.rewardDesc}"
        logMessage("Scanned ${anomaly.title} in ${sys.name}: ${anomaly.rewardDesc}.")
    }

    fun buildMiningStation(systemId: String) {
        sound.playClick()
        if (submitOnline { Order.System(BeaconId(systemId), SystemOp.MINE) }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val sys = state.systems.firstOrNull { it.id == systemId } ?: return
        if (!sys.hasAsteroidBelt || sys.miningStationOwner != null) return
        if (player.bc < 100) {
            _statusBanner.value = "Requires 100 BC to build an Orbital Mining Rig."
            return
        }
        val updatedSystems = state.systems.map {
            if (it.id == systemId) it.copy(miningStationOwner = player.id) else it
        }
        val updatedEmpires = state.empires.map {
            if (it.id == player.id) it.copy(bc = it.bc - 100) else it
        }
        localState = state.copy(systems = updatedSystems, empires = updatedEmpires)
        _statusBanner.value = "Asteroid Mining Rig operational (+10 Alloys, +12 BC/turn)."
    }

    fun buildOrUpgradeStarbase(systemId: String) {
        sound.playClick()
        if (submitOnline { Order.System(BeaconId(systemId), SystemOp.STARBASE) }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val sys = state.systems.firstOrNull { it.id == systemId }
        // Starbases guard own colonies only.
        if (sys == null || sys.planets.none { it.owner == player.id }) {
            _statusBanner.value = "Starbases can only be built over your own colonies."
            return
        }
        if (player.bc < 150) {
            _statusBanner.value = "Requires 150 BC to build or upgrade a Starbase."
            return
        }
        val updatedSystems = state.systems.map { s ->
            if (s.id != systemId) s
            else {
                val sb = s.starbase
                val nextSb = if (sb == null) {
                    Starbase("sb_${UUID.randomUUID().toString().take(6)}", systemId, "${s.name} Starbase", 1, 100, 40)
                } else {
                    sb.copy(level = min(3, sb.level + 1), shieldStrength = sb.shieldStrength + 100, weaponPower = sb.weaponPower + 50)
                }
                s.copy(starbase = nextSb)
            }
        }
        val updatedEmpires = state.empires.map { if (it.id == player.id) it.copy(bc = it.bc - 150) else it }
        localState = state.copy(systems = updatedSystems, empires = updatedEmpires)
        unlockAchievement("first_starbase")
        logMessage("Starbase constructed/upgraded at ${systemName(systemId)}.")
    }

    fun dispatchFleet(fleetId: String, targetSystemId: String) {
        sound.playClick()
        if (submitOnline { Order.Fleet(FleetId(fleetId), FleetOp.Send(BeaconId(targetSystemId))) }) return
        val state = _gameState.value
        val targetSys = state.systems.firstOrNull { it.id == targetSystemId }
        val fleet = state.fleets.firstOrNull { it.id == fleetId } ?: return
        val originSys = state.systems.firstOrNull { it.id == fleet.originSystemId }
        val isWormholeJump = originSys?.wormholeTargetId == targetSystemId
        val updatedFleets = state.fleets.map { f ->
            if (f.id == fleetId) {
                val dist = if (targetSys != null) hypot(targetSys.x - f.x, targetSys.y - f.y).toFloat() else 0.3f
                val owner = state.empires.firstOrNull { it.id == f.empireId }
                val travelTurns = if (isWormholeJump) 1
                else if (owner != null) GameEngine.travelTurns(dist, owner)
                else max(1, ceil(dist * 7.5f).toInt())
                f.copy(targetSystemId = targetSystemId, progress = 0, currentTurn = 0, totalTurns = travelTurns, autoExplore = false)
            } else f
        }
        localState = state.copy(fleets = updatedFleets)
        val targetName = targetSys?.name ?: targetSystemId
        _statusBanner.value = if (isWormholeJump) "Wormhole transit initiated to $targetName (1 Turn)!" else "Fleet dispatched toward $targetName."
    }

    fun setFleetFormation(fleetId: String, formation: BattleFormation) {
        sound.playClick()
        if (submitOnline { Order.Fleet(FleetId(fleetId), FleetOp.Formation(formation)) }) return
        val state = _gameState.value
        localState = state.copy(
            fleets = state.fleets.map { if (it.id == fleetId) it.copy(formation = formation) else it }
        )
        _statusBanner.value = "Formation set: ${formation.displayName}"
    }

    fun toggleFleetAutoExplore(fleetId: String) {
        sound.playClick()
        if (submitOnline { position ->
            val current = position.view.ownFleets.firstOrNull { it.id.value == fleetId }?.exploring ?: return@submitOnline null
            Order.Fleet(FleetId(fleetId), FleetOp.Explore(!current))
        }) return
        val state = _gameState.value
        localState = state.copy(
            fleets = state.fleets.map { if (it.id == fleetId) it.copy(autoExplore = !it.autoExplore) else it }
        )
    }

    fun mergeFleetsInSystem(systemId: String) {
        sound.playClick()
        if (submitOnline { Order.System(BeaconId(systemId), SystemOp.MERGE) }) return
        val state = _gameState.value
        val playerFleetsHere = state.fleets.filter {
            it.empireId == state.playerEmpireId && it.originSystemId == systemId && it.targetSystemId == null
        }
        if (playerFleetsHere.size < 2) {
            _statusBanner.value = "Need at least 2 stationary fleets in system to merge."
            return
        }
        val combinedShips = mutableMapOf<String, Int>()
        playerFleetsHere.forEach { f ->
            f.ships.forEach { s -> combinedShips[s.designId] = (combinedShips[s.designId] ?: 0) + s.count }
        }
        val master = playerFleetsHere.first().copy(
            ships = combinedShips.entries.map { FleetShip(it.key, it.value) }
        )
        val mergedIds = playerFleetsHere.drop(1).map { it.id }.toSet()
        localState = state.copy(
            fleets = state.fleets.filterNot { mergedIds.contains(it.id) }.map { if (it.id == master.id) master else it }
        )
        _statusBanner.value = "Merged ${playerFleetsHere.size} task forces into Armada ${master.id.takeLast(4).uppercase()}!"
    }

    fun updateColonySliders(planetId: String, food: Int, prod: Int, research: Int) {
        if (submitOnline {
            Order.Colony(
                PlanetId(planetId),
                ColonyOp.Allocate(Weight.from(food), Weight.from(prod), Weight.from(research))
            )
        }) return
        val total = (food + prod + research).coerceAtLeast(1)
        val normFood = ((food * 100f) / total).toInt().coerceIn(0, 100)
        val normProd = ((prod * 100f) / total).toInt().coerceIn(0, 100)
        val normRes = (100 - normFood - normProd).coerceIn(0, 100)
        val state = _gameState.value
        val updatedSystems = state.systems.map { sys ->
            sys.copy(
                planets = sys.planets.map { p ->
                    if (p.id == planetId) p.copy(foodAlloc = normFood, prodAlloc = normProd, researchAlloc = normRes) else p
                }
            )
        }
        localState = state.copy(systems = updatedSystems)
    }

    fun toggleAutoGovernor(planetId: String) {
        sound.playClick()
        if (submitOnline { position ->
            val current = position.view.ownColonies.firstOrNull { it.id.value == planetId }?.governor ?: return@submitOnline null
            Order.Colony(PlanetId(planetId), ColonyOp.Governor(!current))
        }) return
        val state = _gameState.value
        localState = state.copy(
            systems = state.systems.map { sys ->
                sys.copy(planets = sys.planets.map { p -> if (p.id == planetId) p.copy(autoGovernor = !p.autoGovernor) else p })
            }
        )
    }

    fun queueBuilding(planetId: String, buildingType: BuildingType) {
        sound.playClick()
        if (submitOnline { Order.Colony(PlanetId(planetId), ColonyOp.Enqueue(Project.Building(buildingType))) }) return
        val bDef = GameData.BUILDINGS[buildingType] ?: return
        enqueueItem(planetId, BuildQueueItem(BuildItemType.BUILDING, buildingType.name, 0, bDef.cost))
    }

    fun queueShip(planetId: String, hullSize: HullSize) {
        sound.playClick()
        if (submitOnline { Order.Colony(PlanetId(planetId), ColonyOp.Enqueue(Project.Hull(hullSize))) }) return
        val hDef = GameData.SHIP_HULLS[hullSize] ?: return
        enqueueItem(planetId, BuildQueueItem(BuildItemType.SHIP, hullSize.name.lowercase(), 0, hDef.cost))
    }

    fun queueCustomShip(planetId: String, design: ShipDesign) {
        sound.playClick()
        if (submitOnline {
            Order.Colony(PlanetId(planetId), ColonyOp.Enqueue(Project.Blueprint(DesignId(design.id))))
        }) return
        enqueueItem(planetId, BuildQueueItem(BuildItemType.SHIP, design.name, 0, design.cost, designId = design.id))
    }

    fun queueTerraform(planetId: String) {
        sound.playClick()
        if (submitOnline { Order.Colony(PlanetId(planetId), ColonyOp.Enqueue(Project.Terraform)) }) return
        enqueueItem(planetId, BuildQueueItem(BuildItemType.TERRAFORM, "Planetary Terraforming", 0, 220))
        unlockAchievement("terraform_world")
    }

    fun queueMegastructure(planetId: String, type: MegastructureType) {
        sound.playVictory()
        if (submitOnline { Order.Colony(PlanetId(planetId), ColonyOp.Enqueue(Project.Mega(type))) }) return
        enqueueItem(planetId, BuildQueueItem(BuildItemType.MEGASTRUCTURE, type.name, 0, type.cost))
        unlockAchievement("megastructure_built")
    }

    private fun enqueueItem(planetId: String, item: BuildQueueItem) {
        val state = _gameState.value
        val updatedSystems = state.systems.map { sys ->
            sys.copy(
                planets = sys.planets.map { p ->
                    if (p.id != planetId) p
                    else if (p.currentBuild == null) p.copy(currentBuild = item)
                    else if (p.buildQueue.size < 5) p.copy(buildQueue = p.buildQueue + item)
                    else p
                }
            )
        }
        localState = state.copy(systems = updatedSystems)
        _statusBanner.value = "Queued ${item.itemId} on colony."
    }

    fun rushBuyBuild(planetId: String) {
        sound.playClick()
        if (submitOnline { Order.Colony(PlanetId(planetId), ColonyOp.Rush) }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val planet = state.systems.flatMap { it.planets }.firstOrNull { it.id == planetId } ?: return
        val cur = planet.currentBuild ?: return
        val remaining = (cur.cost - cur.progress).coerceAtLeast(1)
        val bcCost = remaining * 2
        if (player.bc < bcCost) {
            _statusBanner.value = "Need $bcCost BC to rush-complete ${cur.itemId}."
            return
        }
        val updatedSystems = state.systems.map { sys ->
            sys.copy(
                planets = sys.planets.map { p ->
                    if (p.id == planetId) p.copy(currentBuild = cur.copy(progress = cur.cost)) else p
                }
            )
        }
        val updatedEmpires = state.empires.map { if (it.id == player.id) it.copy(bc = it.bc - bcCost) else it }
        localState = state.copy(systems = updatedSystems, empires = updatedEmpires)
        _statusBanner.value = "Rush-bought ${cur.itemId} for $bcCost BC! Completes next turn."
    }

    fun setTaxRate(rate: Int) {
        if (submitOnline { Order.Empire(EmpireOp.Tax(TaxPercent.from(rate))) }) return
        val clamped = rate.coerceIn(0, 50)
        val state = _gameState.value
        localState = state.copy(
            empires = state.empires.map { if (it.id == state.playerEmpireId) it.copy(taxRate = clamped) else it }
        )
    }

    fun setResearchDirective(directive: ResearchDirective) {
        sound.playClick()
        if (submitOnline { Order.Empire(EmpireOp.Directive(directive)) }) return
        val state = _gameState.value
        localState = state.copy(
            empires = state.empires.map { if (it.id == state.playerEmpireId) it.copy(researchDirective = directive) else it }
        )
    }

    fun selectResearch(techId: String) {
        sound.playClick()
        if (submitOnline { Order.Empire(EmpireOp.Research(TechId(techId))) }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val tech = GameData.TECHNOLOGIES.firstOrNull { it.id == techId } ?: return
        if (player.lockedTechIds.contains(techId)) {
            _statusBanner.value = "Tech locked by MoO2 Exclusive Branch Choice."
            return
        }
        val missing = tech.prereqs.filter { !player.researchedTechs.contains(it) }
        if (missing.isNotEmpty()) {
            _statusBanner.value = "Requires: ${missing.joinToString { id -> GameData.TECHNOLOGIES.firstOrNull { it.id == id }?.name ?: id }}"
            return
        }
        val bank = player.researchPoints
        localState = GameEngine.selectResearch(state, techId)
        _statusBanner.value = if (bank > 0) "Researching ${tech.name} (+$bank banked RP applied)." else "Now researching ${tech.name}."
    }

    fun saveShipDesign(name: String, hull: HullSize, components: List<String>, attack: Int, defense: Int, hp: Int, cost: Int) {
        sound.playClick()
        if (submitOnline {
            Order.Empire(
                EmpireOp.Blueprint(
                    BlueprintSpec.from(
                        DisplayName.parse(name.ifBlank { "Custom ${hull.name}" }),
                        hull,
                        components.map(::ComponentId)
                    )
                )
            )
        }) return
        val state = _gameState.value
        val resolvedComps = components.mapNotNull { id -> GameData.SHIP_COMPONENTS.firstOrNull { it.id == id } }
        val special = resolvedComps.firstOrNull { it.special != SpecialModule.NONE }?.special ?: SpecialModule.NONE
        val speed = max(1, resolvedComps.filter { it.type == ComponentType.ENGINE }.sumOf { it.power } + 1)
        val design = ShipDesign(
            id = "design_${UUID.randomUUID().toString().take(6)}",
            empireId = state.playerEmpireId,
            name = name.ifBlank { "Custom ${hull.name}" },
            hull = hull,
            components = components,
            attack = attack,
            defense = defense,
            hp = hp,
            speed = speed,
            cost = cost,
            special = special
        )
        val updatedEmpires = state.empires.map { emp ->
            if (emp.id == state.playerEmpireId) emp.copy(customDesigns = emp.customDesigns + design) else emp
        }
        localState = state.copy(empires = updatedEmpires)
        _statusBanner.value = "Blueprint '${design.name}' saved to imperial dockyards."
    }

    fun tradeMarketResource(resource: String, buy: Boolean) {
        sound.playClick()
        if (submitOnline {
            val mapped = when (resource) {
                "alloys" -> Resource.ALLOYS
                "neutronium" -> Resource.NEUTRONIUM
                "xenon" -> Resource.XENON
                "antimatter" -> Resource.ANTIMATTER
                else -> return@submitOnline null
            }
            Order.Empire(EmpireOp.Market(mapped, if (buy) MarketSide.BUY else MarketSide.SELL))
        }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val updated = when (resource) {
            "alloys" -> if (buy && player.bc >= 80) player.copy(bc = player.bc - 80, alloys = player.alloys + 40)
            else if (!buy && player.alloys >= 40) player.copy(bc = player.bc + 60, alloys = player.alloys - 40) else null
            "neutronium" -> if (buy && player.bc >= 120) player.copy(bc = player.bc - 120, neutronium = player.neutronium + 10)
            else if (!buy && player.neutronium >= 10) player.copy(bc = player.bc + 90, neutronium = player.neutronium - 10) else null
            "xenon" -> if (buy && player.bc >= 120) player.copy(bc = player.bc - 120, xenon = player.xenon + 10)
            else if (!buy && player.xenon >= 10) player.copy(bc = player.bc + 90, xenon = player.xenon - 10) else null
            "antimatter" -> if (buy && player.bc >= 160) player.copy(bc = player.bc - 160, antimatter = player.antimatter + 5)
            else if (!buy && player.antimatter >= 5) player.copy(bc = player.bc + 120, antimatter = player.antimatter - 5) else null
            else -> null
        }
        if (updated == null) {
            _statusBanner.value = "Insufficient funds or resource stock for market exchange."
            return
        }
        localState = state.copy(empires = state.empires.map { if (it.id == player.id) updated else it })
        _statusBanner.value = "${if (buy) "Purchased" else "Sold"} $resource on Galactic Market."
    }

    fun declareWar(targetEmpireId: String) {
        sound.playClick()
        if (submitTreaty(targetEmpireId, TreatyIntent.DECLARE_WAR)) return
        updateDiplomacy(targetEmpireId, DiplomaticStatus.WAR, -100)
        logMessage("War declared against ${empireName(targetEmpireId)}!")
    }

    fun proposePeace(targetEmpireId: String) {
        sound.playClick()
        if (submitTreaty(targetEmpireId, TreatyIntent.PROPOSE_PEACE)) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val target = state.empires.firstOrNull { it.id == targetEmpireId } ?: return
        // An empire whose fleets hold the upper hand keeps fighting; otherwise it signs.
        val aiStrength = GameEngine.empireWarshipStrength(state.fleets, target)
        val ownStrength = GameEngine.empireWarshipStrength(state.fleets, player)
        if (!target.isPlayer && aiStrength >= ownStrength * 1.25 && Random.nextFloat() >= 0.3f) {
            _statusBanner.value = "${empireName(targetEmpireId)} rejects peace: their fleets hold the upper hand."
            logMessage("Peace offer rejected by ${empireName(targetEmpireId)}.")
            return
        }
        updateDiplomacy(targetEmpireId, DiplomaticStatus.PEACE, 35)
        logMessage("Peace treaty signed with ${empireName(targetEmpireId)}.")
    }

    fun formAlliance(targetEmpireId: String) {
        if (submitTreaty(targetEmpireId, TreatyIntent.ALLY)) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val target = state.empires.firstOrNull { it.id == targetEmpireId } ?: return
        val relation = player.relations[target.id] ?: 50
        if (!target.isPlayer && (player.status[target.id] == DiplomaticStatus.WAR || relation < 55)) {
            sound.playClick()
            _statusBanner.value = "${empireName(targetEmpireId)} declines an alliance (relation $relation, needs 55 and peace)."
            return
        }
        sound.playVictory()
        updateDiplomacy(targetEmpireId, DiplomaticStatus.ALLIANCE, max(relation, 85))
        logMessage("Grand Alliance formed with ${empireName(targetEmpireId)}.")
    }

    fun signNonAggressionPact(targetEmpireId: String) {
        if (submitTreaty(targetEmpireId, TreatyIntent.NON_AGGRESSION)) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val target = state.empires.firstOrNull { it.id == targetEmpireId } ?: return
        val relation = player.relations[target.id] ?: 50
        sound.playClick()
        if (!target.isPlayer && (player.status[target.id] == DiplomaticStatus.WAR || relation < 30)) {
            _statusBanner.value = "${empireName(targetEmpireId)} declines a pact (relation $relation, needs 30 and peace)."
            return
        }
        updateDiplomacy(targetEmpireId, DiplomaticStatus.NON_AGGRESSION, max(relation, 45))
        logMessage("Non-Aggression Pact signed with ${empireName(targetEmpireId)}: no war while it holds.")
    }

    fun signTradeTreaty(targetEmpireId: String) {
        sound.playClick()
        if (submitTreaty(targetEmpireId, TreatyIntent.TRADE)) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val target = state.empires.firstOrNull { it.id == targetEmpireId } ?: return
        val relation = player.relations[targetEmpireId] ?: 50
        if (player.tradeRoutes.any { it.partnerEmpireId == targetEmpireId }) return
        if (targetEmpireId != state.playerEmpireId && !target.isPlayer &&
            (player.status[targetEmpireId] == DiplomaticStatus.WAR || relation < 25)
        ) {
            _statusBanner.value = "${empireName(targetEmpireId)} declines a trade pact (relation $relation, needs 25 and peace)."
            logMessage("Trade pact rejected by ${empireName(targetEmpireId)}.")
            return
        }
        val routeId = "tr_${UUID.randomUUID().toString().take(6)}"
        localState = state.copy(
            empires = state.empires.map { emp ->
                when (emp.id) {
                    player.id -> emp.copy(
                        bc = emp.bc + 150,
                        tradeRoutes = emp.tradeRoutes + TradeRoute(routeId, emp.id, targetEmpireId, 35),
                        relations = emp.relations + (targetEmpireId to max(player.relations[targetEmpireId] ?: 50, 40))
                    )
                    targetEmpireId -> emp.copy(
                        tradeRoutes = emp.tradeRoutes + TradeRoute(routeId, emp.id, player.id, 35),
                        relations = emp.relations + (player.id to max(target.relations[player.id] ?: 50, 40))
                    )
                    else -> emp
                }
            }
        )
        logMessage("Trade pact signed with ${empireName(targetEmpireId)} (+35 BC/turn).")
        _statusBanner.value = "Trade pact with ${empireName(targetEmpireId)}: +35 BC/turn."
    }

    fun proposeResearchPact(targetEmpireId: String) {
        sound.playClick()
        if (submitTreaty(targetEmpireId, TreatyIntent.RESEARCH_PACT)) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val target = state.empires.firstOrNull { it.id == targetEmpireId } ?: return
        val relation = player.relations[targetEmpireId] ?: 50
        if (player.researchPactPartners.contains(targetEmpireId)) return
        if (!target.isPlayer && (player.status[targetEmpireId] == DiplomaticStatus.WAR || relation < 40)) {
            _statusBanner.value = "${empireName(targetEmpireId)} declines a research pact (relation $relation, needs 40 and peace)."
            logMessage("Research pact rejected by ${empireName(targetEmpireId)}.")
            return
        }
        localState = state.copy(
            empires = state.empires.map { emp ->
                when (emp.id) {
                    player.id -> emp.copy(
                        researchPactPartners = emp.researchPactPartners + targetEmpireId,
                        relations = emp.relations + (targetEmpireId to max(player.relations[targetEmpireId] ?: 50, 50))
                    )
                    targetEmpireId -> emp.copy(
                        researchPactPartners = emp.researchPactPartners + player.id,
                        relations = emp.relations + (player.id to max(target.relations[player.id] ?: 50, 50))
                    )
                    else -> emp
                }
            }
        )
        logMessage("Research pact signed with ${empireName(targetEmpireId)} (+8% research per pact).")
        _statusBanner.value = "Research pact with ${empireName(targetEmpireId)}: +8% RP."
    }

    /** Betrayal: tear up every treaty with the target. Reputation tanks across the galaxy. */
    fun breakTreaty(targetEmpireId: String) {
        sound.playClick()
        if (submitTreaty(targetEmpireId, TreatyIntent.BREAK_TREATY)) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val hadTreaties = player.tradeRoutes.any { it.partnerEmpireId == targetEmpireId } ||
            player.researchPactPartners.contains(targetEmpireId) ||
            player.status[targetEmpireId] in setOf(DiplomaticStatus.NON_AGGRESSION, DiplomaticStatus.ALLIANCE)
        if (!hadTreaties) {
            _statusBanner.value = "No treaties with ${empireName(targetEmpireId)} to break."
            return
        }
        val wasAllied = player.status[targetEmpireId] == DiplomaticStatus.ALLIANCE
        localState = state.copy(
            empires = state.empires.map { emp ->
                when (emp.id) {
                    player.id -> emp.copy(
                        tradeRoutes = emp.tradeRoutes.filterNot { it.partnerEmpireId == targetEmpireId },
                        researchPactPartners = emp.researchPactPartners - targetEmpireId,
                        status = emp.status + (targetEmpireId to if (wasAllied) DiplomaticStatus.WAR else DiplomaticStatus.PEACE),
                        relations = emp.relations + (targetEmpireId to ((emp.relations[targetEmpireId] ?: 50) - 50).coerceIn(0, 100))
                    )
                    targetEmpireId -> emp.copy(
                        tradeRoutes = emp.tradeRoutes.filterNot { it.partnerEmpireId == player.id },
                        researchPactPartners = emp.researchPactPartners - player.id,
                        status = emp.status + (player.id to if (wasAllied) DiplomaticStatus.WAR else DiplomaticStatus.PEACE),
                        relations = emp.relations + (player.id to 0)
                    )
                    else -> emp.copy(
                        // Casus belli: the whole galaxy takes note of a treaty breaker.
                        relations = emp.relations + (player.id to ((emp.relations[player.id] ?: 50) - 12).coerceIn(0, 100))
                    )
                }
            }
        )
        logMessage("TREACHERY: Treaties with ${empireName(targetEmpireId)} broken${if (wasAllied) " — war!" else ""}. Galaxy reputation damaged.")
        _statusBanner.value = "Treaties with ${empireName(targetEmpireId)} broken${if (wasAllied) " — WAR!" else ""}. Other empires distrust you now."
    }

    /** Answer an AI treaty offer (accept = sign the same treaty the player could sign). */
    fun resolveProposal(accept: Boolean) {
        if (submitOnline { position ->
            val proposal = position.view.public.pendingProposal ?: return@submitOnline null
            Order.Contact(
                EmpireId(proposal.from.value),
                ForeignOp.Treaty(if (accept) TreatyIntent.ACCEPT_PROPOSAL else TreatyIntent.DECLINE_PROPOSAL)
            )
        }) return
        val proposal = _gameState.value.pendingProposal ?: return
        localState = _gameState.value.copy(pendingProposal = null)
        if (accept) {
            when (proposal.kind) {
                TreatyKind.TRADE -> signTradeTreaty(proposal.fromEmpireId)
                TreatyKind.RESEARCH -> proposeResearchPact(proposal.fromEmpireId)
                TreatyKind.NON_AGGRESSION -> signNonAggressionPact(proposal.fromEmpireId)
                TreatyKind.ALLIANCE -> formAlliance(proposal.fromEmpireId)
            }
            logMessage("Accepted ${proposal.kind.title} proposal from ${empireName(proposal.fromEmpireId)}.")
        } else {
            val player = _gameState.value.empires.firstOrNull { it.id == _gameState.value.playerEmpireId }
            val rel = player?.relations?.get(proposal.fromEmpireId) ?: 50
            val currentStatus = player?.status?.get(proposal.fromEmpireId) ?: DiplomaticStatus.PEACE
            updateDiplomacy(proposal.fromEmpireId, currentStatus, rel - 8)
            logMessage("Declined ${proposal.kind.title} proposal from ${empireName(proposal.fromEmpireId)}.")
            _statusBanner.value = "${empireName(proposal.fromEmpireId)} notes your refusal."
        }
    }

    fun executeEspionageMission(targetEmpireId: String, mission: EspionageMission) {
        sound.playClick()
        if (submitOnline { Order.Contact(EmpireId(targetEmpireId), ForeignOp.Spy(mission)) }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        if (player.espionagePoints < mission.costEp) {
            _statusBanner.value = "Requires ${mission.costEp} EP for ${mission.title}."
            return
        }
        val successChance = (0.70 + player.bonuses.espionageBonus).coerceIn(0.3, 0.95)
        val success = Random.nextDouble() < successChance

        var updatedEmpires = state.empires.map { emp ->
            if (emp.id != player.id) emp else emp.copy(espionagePoints = emp.espionagePoints - mission.costEp)
        }
        var updatedSystems = state.systems

        if (success) {
            when (mission) {
                EspionageMission.STEAL_TECH -> {
                    updatedEmpires = updatedEmpires.map { emp ->
                        if (emp.id != player.id) emp else {
                            val tid = emp.currentTechId
                            val map = emp.techProgress.toMutableMap()
                            if (tid != null) map[tid] = (map[tid] ?: 0) + 120
                            emp.copy(techProgress = map)
                        }
                    }
                }
                EspionageMission.SABOTAGE_INDUSTRY -> {
                    updatedSystems = updatedSystems.map { sys ->
                        sys.copy(planets = sys.planets.map { p ->
                            val curBuild = p.currentBuild
                            if (p.owner == targetEmpireId && curBuild != null) {
                                p.copy(currentBuild = curBuild.copy(progress = max(0, curBuild.progress - 60)))
                            } else p
                        })
                    }
                }
                EspionageMission.INCITE_UNREST -> {
                    updatedSystems = updatedSystems.map { sys ->
                        sys.copy(planets = sys.planets.map { p ->
                            if (p.owner == targetEmpireId) p.copy(morale = max(20, p.morale - 25)) else p
                        })
                    }
                }
                EspionageMission.STEAL_MAPS -> {
                    updatedSystems = updatedSystems.map { sys ->
                        if (sys.exploredBy.contains(targetEmpireId) && !sys.exploredBy.contains(player.id)) {
                            sys.copy(exploredBy = sys.exploredBy + player.id)
                        } else sys
                    }
                }
            }
            unlockAchievement("espionage_op")
            _statusBanner.value = "Espionage Success: ${mission.title} against ${empireName(targetEmpireId)}!"
            logMessage("Shadow Ops: ${mission.title} succeeded against ${empireName(targetEmpireId)}.")
        } else {
            _statusBanner.value = "Agent compromised! ${mission.title} failed (-15 Relations)."
            updatedEmpires = updatedEmpires.map { emp ->
                if (emp.id == targetEmpireId) emp.copy(relations = emp.relations + (player.id to ((emp.relations[player.id] ?: 0) - 15))) else emp
            }
        }
        localState = state.copy(empires = updatedEmpires, systems = updatedSystems)
    }

    fun voteSenate(inFavor: Boolean) {
        sound.playVictory()
        if (submitOnline { position ->
            val resolution = position.view.public.senate.resolution ?: return@submitOnline null
            Order.Ballot(resolution.id, inFavor)
        }) return
        val state = _gameState.value
        val res = state.senate.activeResolution ?: return
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val president = state.senate.presidentEmpireId
        val topMilitaryId = state.empires.maxByOrNull { GameEngine.empireWarshipStrength(state.fleets, it) }?.id

        // Council weight: colonies count; the sitting president counts double.
        var votesFor = res.votesFor
        var votesAgainst = res.votesAgainst
        votesFor += if (inFavor) GameEngine.senateVoteWeight(player, state.systems, president) else 0
        votesAgainst += if (!inFavor) GameEngine.senateVoteWeight(player, state.systems, president) else 0

        state.empires.filter { it.id != player.id }.forEach { ai ->
            val weight = GameEngine.senateVoteWeight(ai, state.systems, president)
            val atWar = GameEngine.isAtWar(ai, player) || state.empires.any { it.id != ai.id && GameEngine.isAtWar(ai, it) }
            val aiInFavor = GameEngine.aiSenateVote(res.effectCode, atWar, ai.id == topMilitaryId)
            if (aiInFavor) votesFor += weight else votesAgainst += weight
        }

        val passed = votesFor > votesAgainst
        val nextLaws = if (passed) (state.senate.enactedLaws + res.effectCode).distinct() else state.senate.enactedLaws
        var nextState = state.copy(
            senate = state.senate.copy(activeResolution = null, enactedLaws = nextLaws)
        )
        if (passed && res.effectCode == "res_peace_summit") {
            nextState = GameEngine.enactPeaceSummit(nextState)
        }
        localState = nextState
        unlockAchievement("senate_vote")
        _statusBanner.value = if (passed) "Senate passed '${res.title}' ($votesFor–$votesAgainst)!" else "Senate rejected '${res.title}' ($votesFor–$votesAgainst)."
        logMessage("Galactic Senate ${if (passed) "enacted" else "defeated"} ${res.title} ($votesFor–$votesAgainst). Your weight: ${GameEngine.senateVoteWeight(player, state.systems, president)}.")
    }

    private fun updateDiplomacy(targetEmpireId: String, status: DiplomaticStatus, relationScore: Int) {
        val state = _gameState.value
        val updatedEmpires = state.empires.map { emp ->
            when (emp.id) {
                state.playerEmpireId -> emp.copy(
                    status = emp.status + (targetEmpireId to status),
                    relations = emp.relations + (targetEmpireId to relationScore)
                )
                targetEmpireId -> emp.copy(
                    status = emp.status + (state.playerEmpireId to status),
                    relations = emp.relations + (state.playerEmpireId to relationScore)
                )
                else -> emp
            }
        }
        localState = state.copy(empires = updatedEmpires)
    }

    // ==================== COMBAT & INVASION ====================
    fun engagePlanet(planetId: String) {
        sound.playLaser()
        if (submitOnline { Order.AtPlanet(PlanetId(planetId), OrbitOp.ENGAGE) }) return
        _statusBanner.value = "Planet engagement is available only at an online table."
    }

    fun triggerCombat(systemId: String, enemyEmpireId: String) {
        if (mpManager.activeTable.value != null) {
            val planetId = onlinePosition?.position?.view?.surveys
                ?.firstOrNull { it.at.value == systemId }
                ?.planets?.firstOrNull { sighting ->
                    val occupation = onlinePosition?.position?.view?.surveys
                        ?.firstOrNull { it.at.value == systemId }?.live?.occupations
                        ?.firstOrNull { it.planet == sighting.id }
                    occupation?.ruler?.value == enemyEmpireId
                }?.id?.value
            if (planetId != null) engagePlanet(planetId)
            else _statusBanner.value = "Select a currently observed enemy planet to engage."
            return
        }
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val enemy = state.empires.firstOrNull { it.id == enemyEmpireId } ?: return
        val hasEscort = state.fleets.any {
            it.empireId == player.id && it.originSystemId == systemId && it.targetSystemId == null && GameEngine.warshipStrength(it, player) > 0
        }
        if (!hasEscort) {
            sound.playClick()
            _statusBanner.value = "Orbit Battle needs one of your fleets with warships in orbit of ${systemName(systemId)}."
            return
        }
        sound.playLaser()
        // Firing on an empire is a declaration of war.
        if (!GameEngine.isAtWar(player, enemy)) updateDiplomacy(enemyEmpireId, DiplomaticStatus.WAR, -100)
        val combat = GameEngine.createCombatState(systemId, player.id, enemyEmpireId, _gameState.value) ?: return
        _selectedCombatUnitId.value = combat.units.firstOrNull { it.empireId == player.id }?.id
        localState = _gameState.value.copy(activeCombat = combat)
        unlockAchievement("first_battle")
    }

    fun selectCombatUnit(unitId: String) {
        sound.playClick()
        _selectedCombatUnitId.value = unitId
    }

    fun moveCombatUnit(targetX: Int, targetY: Int) {
        if (submitOnline {
            Order.Battle(BattleOp.Move(UnitId(_selectedCombatUnitId.value ?: return@submitOnline null), Cell.at(targetX, targetY)))
        }) return
        val combat = _gameState.value.activeCombat ?: return
        val unitId = _selectedCombatUnitId.value ?: return
        val updated = GameEngine.moveTacticalUnit(combat, unitId, targetX, targetY)
        if (updated != combat) {
            sound.playClick()
            localState = _gameState.value.copy(activeCombat = updated)
        }
    }

    fun overdriveCombatUnit() {
        if (submitOnline {
            Order.Battle(BattleOp.Boost(UnitId(_selectedCombatUnitId.value ?: return@submitOnline null)))
        }) return
        val combat = _gameState.value.activeCombat ?: return
        val unitId = _selectedCombatUnitId.value ?: return
        val updated = GameEngine.activateOverdrive(combat, unitId)
        if (updated != combat) {
            sound.playLaser()
            localState = _gameState.value.copy(activeCombat = updated)
        }
    }

    fun rotateCombatUnit(clockwise: Boolean) {
        if (submitOnline {
            Order.Battle(BattleOp.Rotate(UnitId(_selectedCombatUnitId.value ?: return@submitOnline null), clockwise))
        }) return
        val combat = _gameState.value.activeCombat ?: return
        val unitId = _selectedCombatUnitId.value ?: return
        val updated = GameEngine.rotateTacticalUnit(combat, unitId, clockwise)
        if (updated != combat) {
            sound.playClick()
            localState = _gameState.value.copy(activeCombat = updated)
        }
    }

    fun attackCombatTarget(targetUnitId: String) {
        if (submitOnline {
            Order.Battle(
                BattleOp.Fire(
                    UnitId(_selectedCombatUnitId.value ?: return@submitOnline null),
                    UnitId(targetUnitId)
                )
            )
        }) return
        val combat = _gameState.value.activeCombat ?: return
        val attackerId = _selectedCombatUnitId.value ?: return
        sound.playLaser()
        sound.playExplosion()
        val updated = GameEngine.resolveTacticalAttack(combat, attackerId, targetUnitId)
        if (updated.winner == _gameState.value.playerEmpireId) sound.playVictory()
        localState = _gameState.value.copy(activeCombat = updated)
        _selectedCombatUnitId.value = updated.units.firstOrNull { it.empireId == _gameState.value.playerEmpireId && !it.hasActed }?.id
    }

    fun endTacticalTurn() {
        if (submitOnline { Order.Battle(BattleOp.EndRound) }) return
        val combat = _gameState.value.activeCombat ?: return
        sound.playClick()
        val updated = GameEngine.endTacticalTurn(combat, _gameState.value.playerEmpireId)
        localState = _gameState.value.copy(activeCombat = updated)
        _selectedCombatUnitId.value = updated.units.firstOrNull { it.empireId == _gameState.value.playerEmpireId }?.id
    }

    fun concludeCombat() {
        sound.playClick()
        if (submitOnline { Order.Battle(BattleOp.Close) }) return
        val state = _gameState.value
        val combat = state.activeCombat
        if (combat?.winner != null) {
            val loserId = if (combat.winner == combat.attackerEmpireId) combat.defenderEmpireId else combat.attackerEmpireId
            val updatedFleets = state.fleets.filterNot { f ->
                f.empireId == loserId && f.originSystemId == combat.systemId && f.targetSystemId == null
            }.map { f ->
                if (f.empireId == combat.winner && f.originSystemId == combat.systemId) {
                    f.copy(ships = f.ships.map { it.copy(xp = it.xp + 30, vetLevel = min(3, (it.xp + 30) / 30)) })
                } else f
            }
            localState = state.copy(fleets = updatedFleets, activeCombat = null)
            logMessage("Orbital battle at ${systemName(combat.systemId)} concluded.")
        } else {
            localState = state.copy(activeCombat = null)
        }
    }

    fun triggerInvasion(systemId: String, planetId: String, enemyEmpireId: String) {
        if (submitOnline { Order.AtPlanet(PlanetId(planetId), OrbitOp.LAND) }) return
        val state = _gameState.value
        val player = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return
        val planet = state.systems.firstOrNull { it.id == systemId }?.planets?.firstOrNull { it.id == planetId } ?: return
        val orbiting = state.fleets.filter { it.empireId == player.id && it.originSystemId == systemId && it.targetSystemId == null }
        // Troops arrive in Troop Invasion Transports; without them there is nothing to land.
        val transports = orbiting.sumOf { GameEngine.transportCount(it, player) }
        if (transports == 0) {
            sound.playClick()
            _statusBanner.value = "Invasion needs Troop Invasion Transports in orbit (${GameData.TROOPS_PER_TRANSPORT} troops per hull)."
            return
        }
        sound.playClick()
        val shieldStrength = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.shield ?: 0 }
        val invasion = InvasionState(
            systemId = systemId,
            planetId = planetId,
            attackerEmpireId = player.id,
            defenderEmpireId = enemyEmpireId,
            attackerTroops = transports * GameData.TROOPS_PER_TRANSPORT,
            defenderTroops = GameEngine.garrisonTroops(planet),
            shieldRemaining = shieldStrength,
            bombardmentAvailable = orbiting.any { GameEngine.warshipStrength(it, player) > 0 },
            transportsCommitted = transports,
            log = listOf("Planetary ground invasion commenced!${if (shieldStrength > 0) " Planetary shields active ($shieldStrength)." else ""}")
        )
        localState = state.copy(activeInvasion = invasion)
    }

    fun setInvasionTactic(tactic: InvasionTactic) {
        sound.playClick()
        if (submitOnline { Order.Landing(LandingOp.Tactic(tactic)) }) return
        val inv = _gameState.value.activeInvasion ?: return
        localState = _gameState.value.copy(activeInvasion = inv.copy(tactic = tactic))
    }

    fun bombardInvasion() {
        if (submitOnline { Order.Landing(LandingOp.Bombard) }) return
        val inv = _gameState.value.activeInvasion ?: return
        sound.playExplosion()
        localState = _gameState.value.copy(activeInvasion = GameEngine.applyOrbitalBombardment(inv))
    }

    fun stepInvasion() {
        if (submitOnline { Order.Landing(LandingOp.Wave) }) return
        val inv = _gameState.value.activeInvasion ?: return
        sound.playLaser()
        sound.playExplosion()
        val updated = GameEngine.resolveInvasionRound(inv)
        if (updated.isFinished && updated.success) sound.playVictory()
        localState = _gameState.value.copy(activeInvasion = updated)
    }

    fun concludeInvasion() {
        if (submitOnline { Order.Landing(LandingOp.Close) }) return
        val inv = _gameState.value.activeInvasion ?: return
        sound.playClick()
        val state = _gameState.value
        val attacker = state.empires.firstOrNull { it.id == inv.attackerEmpireId } ?: return
        // The transports that carried the troops are spent, win or lose.
        var remaining = inv.transportsCommitted
        val updatedFleets = state.fleets.mapNotNull { f ->
            if (remaining == 0 || f.empireId != inv.attackerEmpireId || f.originSystemId != inv.systemId || f.targetSystemId != null) return@mapNotNull f
            val spentHere = min(remaining, GameEngine.transportCount(f, attacker))
            if (spentHere == 0) return@mapNotNull f
            remaining -= spentHere
            var toRemove = spentHere
            val ships = f.ships.mapNotNull { s ->
                val isTransport = GameEngine.hullOf(s.designId, attacker) == HullSize.TRANSPORT_SHIP
                if (!isTransport || toRemove == 0) s
                else {
                    val used = min(toRemove, s.count)
                    toRemove -= used
                    if (s.count > used) s.copy(count = s.count - used) else null
                }
            }
            if (ships.isEmpty()) null else f.copy(ships = ships)
        }
        val updatedSystems = if (!inv.success) state.systems else state.systems.map { sys ->
            if (sys.id != inv.systemId) sys
            else sys.copy(
                planets = sys.planets.map { p ->
                    if (p.id == inv.planetId) {
                        val newPops = p.pops.ifEmpty {
                            listOf(PopUnit("pop_${UUID.randomUUID().toString().take(6)}", attacker?.race ?: RaceId.TERRAN, PopJob.WORKER, 75))
                        }
                        p.copy(owner = inv.attackerEmpireId, pops = newPops, morale = 50, currentBuild = null, buildQueue = emptyList(), blockadedBy = null)
                    } else p
                }
            )
        }
        localState = state.copy(systems = updatedSystems, fleets = updatedFleets, activeInvasion = null)
        if (inv.success) {
            unlockAchievement("first_invasion")
            logMessage("Conquered colony in ${systemName(inv.systemId)} via ground invasion!")
        }
    }

    fun resolveEventChoice(choiceId: String) {
        sound.playVictory()
        if (submitOnline { position ->
            val event = position.view.decision as? MyDecision.Event ?: return@submitOnline null
            Order.Event(event.id, EventOp.Choose(ChoiceId(choiceId)))
        }) return
        localState = GameEngine.applyEventChoice(_gameState.value, choiceId)
    }

    fun dismissEvent() {
        sound.playClick()
        if (submitOnline { position ->
            val event = position.view.decision as? MyDecision.Event ?: return@submitOnline null
            Order.Event(event.id, EventOp.Acknowledge)
        }) return
        localState = _gameState.value.copy(activeEvent = null)
    }

    fun saveToSlot(slotId: Int) {
        sound.playClick()
        val source = _board.value.source
        val generation = mpManager.sessionGeneration
        val active = mpManager.activeTable.value
        if (active == null && _gameState.value.status == GameStateStatus.TITLE) {
            _statusBanner.value = "Start a campaign before saving."
            return
        }
        if (source == BoardSource.JOINED_ONLINE || active is ActiveTable.Joined) {
            _statusBanner.value = "Online guests cannot save a seat view."
            return
        }
        if (active != null && source != BoardSource.HOSTED_ONLINE) {
            _statusBanner.value = "Start the hosted campaign before saving."
            return
        }
        val hostEmpireId = if (active is ActiveTable.Hosting) {
            onlinePosition
                ?.takeIf { it.generation == active.generation }
                ?.position?.view?.me?.card?.id?.value
        } else {
            null
        }
        viewModelScope.launch {
            val state = when (active) {
                null -> _gameState.value
                is ActiveTable.Hosting -> mpManager.snapshotForLocalSave()
                is ActiveTable.Joined -> null
            }
            if (state == null || generation != mpManager.sessionGeneration) {
                _statusBanner.value = "The campaign snapshot is no longer available."
                return@launch
            }
            val metadataEmpireId = when (active) {
                is ActiveTable.Hosting -> hostEmpireId ?: return@launch
                else -> state.playerEmpireId
            }
            val player = state.empires.firstOrNull { it.id == metadataEmpireId } ?: return@launch
            try {
                val payload = withContext(Dispatchers.Default) { json.encodeToString(state) }
                if (generation != mpManager.sessionGeneration) return@launch
                dao.upsertSaveSlot(
                    SaveSlotEntity(
                        slotId = slotId,
                        empireName = player.name,
                        raceName = GameData.RACES[player.race]?.adjective ?: player.race.name,
                        turn = state.turn,
                        treasuryBc = player.bc,
                        updatedAt = System.currentTimeMillis(),
                        serializedState = payload
                    )
                )
                _statusBanner.value = "Saved campaign to Room SQLite Slot $slotId."
            } catch (_: Exception) {
                _statusBanner.value = "Failed to save campaign to Slot $slotId."
            }
        }
    }

    fun loadFromSlot(slotId: Int) {
        sound.playClick()
        val generation = mpManager.localCampaignGeneration()
        if (generation == null || !_board.value.canLoad) {
            _statusBanner.value = "Close the online table before loading a campaign."
            return
        }
        viewModelScope.launch {
            val entity = dao.getSaveSlot(slotId)
            if (!mpManager.isLocalCampaignOperationCurrent(generation)) return@launch
            if (entity == null) {
                _statusBanner.value = "Save Slot $slotId is empty."
                return@launch
            }
            try {
                val loaded = withContext(Dispatchers.Default) {
                    json.decodeFromString<GameState>(entity.serializedState)
                }
                mpManager.runLocalCampaign(generation) {
                    localState = loaded
                    _selectedSystemId.value = loaded.systems.firstOrNull()?.id
                    _statusBanner.value = "Loaded Turn ${loaded.turn} from Slot $slotId."
                }
            } catch (_: Exception) {
                _statusBanner.value = "Save Slot $slotId data is corrupted."
            }
        }
    }

    fun exportCampaignJson(onReady: (String) -> Unit) {
        val source = _board.value.source
        val generation = mpManager.sessionGeneration
        val active = mpManager.activeTable.value
        if (source == BoardSource.JOINED_ONLINE || active is ActiveTable.Joined || !_board.value.canExport) {
            _statusBanner.value = "Online guests cannot export a seat view."
            return
        }
        viewModelScope.launch {
            val state = when (active) {
                null -> _gameState.value
                is ActiveTable.Hosting -> mpManager.snapshotForLocalSave()
                is ActiveTable.Joined -> null
            }
            if (state == null || generation != mpManager.sessionGeneration) {
                _statusBanner.value = "The authoritative campaign snapshot is unavailable."
                return@launch
            }
            val payload = withContext(Dispatchers.Default) { json.encodeToString(state) }
            if (generation != mpManager.sessionGeneration) return@launch
            onReady(payload)
        }
    }

    fun importCampaignJson(raw: String): Boolean {
        val generation = mpManager.localCampaignGeneration()
        if (generation == null || !_board.value.canImport) {
            _statusBanner.value = "Close the online table before importing a campaign."
            return false
        }
        return try {
            val loaded = json.decodeFromString<GameState>(raw.trim())
            mpManager.runLocalCampaign(generation) {
                localState = loaded
                _selectedSystemId.value = loaded.systems.firstOrNull()?.id
                _statusBanner.value = "Imported cross-platform campaign (Turn ${loaded.turn})."
            }
        } catch (_: Exception) {
            _statusBanner.value = "Invalid campaign JSON format."
            false
        }
    }

    private fun publishLocal(state: GameState) {
        localState = state
    }

    private fun publishOnline(active: ActiveTable, position: TableScreen.Playing) {
        if (mpManager.activeTable.value?.generation != active.generation || position.revision < onlineRevision) return
        val source = if (active is ActiveTable.Hosting) BoardSource.HOSTED_ONLINE else BoardSource.JOINED_ONLINE
        onlineRevision = position.revision
        onlinePosition = OnlinePosition(active.generation, position)
        val next = position.view.toUiGameBoard(position.revision, source, canMove = position.move != null)
        _board.value = next
        _gameState.value = next.gameState
        val battle = position.view.decision as? MyDecision.Battle
        if (battle != null && battle.mine.none { it.visible.id.value == _selectedCombatUnitId.value }) {
            _selectedCombatUnitId.value = battle.mine.firstOrNull { !it.acted }?.visible?.id?.value
                ?: battle.mine.firstOrNull()?.visible?.id?.value
        }
        if (_selectedSystemId.value == null || next.gameState.systems.none { it.id == _selectedSystemId.value }) {
            _selectedSystemId.value = next.gameState.systems.firstOrNull()?.id
        }
    }

    private fun submitTreaty(targetEmpireId: String, intent: TreatyIntent): Boolean = submitOnline {
        Order.Contact(EmpireId(targetEmpireId), ForeignOp.Treaty(intent))
    }

    private fun submitOnline(build: (TableScreen.Playing) -> Order?): Boolean {
        val active = mpManager.activeTable.value ?: return false
        val captured = onlinePosition
        if (_pendingOrder.value) {
            _statusBanner.value = "Waiting for the previous order receipt."
            return true
        }
        if (captured == null || captured.generation != active.generation ||
            captured.position.revision != _board.value.revision || captured.position.move == null
        ) {
            _statusBanner.value = "Wait for a current decision owned by your seat."
            return true
        }
        val order = try {
            build(captured.position)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (order == null) {
            _statusBanner.value = "That action is unavailable in the current view."
            return true
        }
        val move = requireNotNull(captured.position.move)
        _pendingOrder.value = true
        viewModelScope.launch {
            val receipt = try {
                withContext(Dispatchers.IO) { move.play(order) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (mpManager.activeTable.value?.generation != active.generation) return@launch
            _pendingOrder.value = false
            if (receipt == null) {
                _statusBanner.value = "The table closed before the order receipt arrived."
                return@launch
            }
            publishOnline(active, receipt.position)
            when (val result = receipt.result) {
                is MoveResult.Accepted -> {
                    result.notice?.achievement?.let(::unlockAchievement)
                    _statusBanner.value = result.notice?.text ?: "Order accepted."
                }
                is MoveResult.Rejected -> _statusBanner.value = "Order rejected: ${result.reason.name.lowercase()}."
            }
        }
        return true
    }

    override fun onCleared() {
        mpManager.close()
        onlinePosition = null
        _pendingOrder.value = false
        _tableScreen.value = null
        if (_board.value.source != BoardSource.LOCAL) publishLocal(GameState())
        super.onCleared()
    }

    private fun unlockAchievement(id: String) {
        val def = GameData.ACHIEVEMENTS_CATALOG.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            dao.unlockAchievement(AchievementEntity(def.id, def.title))
        }
    }

    private fun empireName(id: String): String =
        _gameState.value.empires.firstOrNull { it.id == id }?.name ?: id

    private fun systemName(id: String): String =
        _gameState.value.systems.firstOrNull { it.id == id }?.name ?: id

    private fun logMessage(msg: String) {
        viewModelScope.launch {
            dao.insertLogs(listOf(EventLogEntity(turn = _gameState.value.turn, category = "ACTION", message = msg)))
        }
    }

    companion object {
        /** Dedicated slot for automatic campaign snapshots (not shown as a manual save slot). */
        const val AUTOSAVE_SLOT = 0
    }
}

internal fun UiGameBoard.resetForTableChange(attached: Boolean): GameState? =
    if (attached || source != BoardSource.LOCAL) GameState() else null

internal fun localBoard(state: GameState, revision: Long = 0L): UiGameBoard = UiGameBoard(
    revision = revision,
    source = BoardSource.LOCAL,
    canMove = true,
    gameState = state,
    observation = BoardObservation(
        surveyedSystems = emptySet(),
        liveSystems = emptySet(),
        knownOwnership = emptyMap(),
        currentBiomes = emptyMap(),
        ownFleets = state.localPlayerFleets(),
        sightings = emptyList()
    )
)

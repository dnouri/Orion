package com.stellarorion.strategy.network

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import com.stellarorion.strategy.domain.view.Seat
import com.stellarorion.strategy.domain.view.SeatProjector
import com.stellarorion.strategy.domain.view.SeatView
import com.stellarorion.strategy.domain.view.SeatViewValidator
import com.stellarorion.strategy.network.transport.WireJson
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.encodeToStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.net.ProtocolException
import java.security.SecureRandom
import java.util.EnumMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

sealed interface LedgerStartResult {
    data class Started(
        val sessionGeneration: Long,
        val revision: Long,
        val seatToEmpire: Map<Seat, String>,
        val bindings: Map<Seat, Long>,
        val views: Map<Seat, SeatView>,
        val encodedViews: Map<Seat, ByteArray>
    ) : LedgerStartResult

    data class Failed(val reason: Reason, val message: String) : LedgerStartResult
}

sealed interface LedgerSubmitResult {
    data class Accepted(
        val revision: Long,
        val seq: Long,
        val notice: OwnNotice?,
        val views: Map<Seat, SeatView>,
        val encodedViews: Map<Seat, ByteArray>
    ) : LedgerSubmitResult

    data class Rejected(val reason: Reason, val revision: Long, val seq: Long) : LedgerSubmitResult
}

private class BoundedByteOutputStream(private val limit: Int) : OutputStream() {
    private val buffer = ByteArrayOutputStream(minOf(limit, 4096))

    override fun write(b: Int) {
        require(buffer.size() < limit)
        buffer.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        require(len <= limit - buffer.size())
        buffer.write(b, off, len)
    }

    fun toByteArray(): ByteArray = buffer.toByteArray()
}

class HostLedger(
    private val maxViewBytes: Int = DEFAULT_MAX_VIEW_BYTES
) : Closeable {

    private val closed = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "orion-host-ledger").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    private var world: GameState? = null
    private var seatToEmpire: Map<Seat, String> = emptyMap()
    private var sessionGeneration: Long = 0L
    private var revision: Long = 0L
    private val bindingGeneration = EnumMap<Seat, Long>(Seat::class.java)
    private val lastSequence = EnumMap<Seat, Long>(Seat::class.java)
    private data class Receipt(val seq: Long, val result: WireResult.Accepted)
    private var receipts: Map<Seat, Receipt> = emptyMap()
    private var historicalBiomes: Map<String, Map<String, PlanetType>> = emptyMap()

    suspend fun startGame(
        seatRaces: Map<Seat, RaceId>,
        settings: GameSettings,
        customRace: CustomRaceConfig? = null,
        seatToEmpire: Map<Seat, String> = defaultEmpireIds(seatRaces.keys),
        random: SecureRandom = SecureRandom()
    ): LedgerStartResult = withContext(dispatcher) {
        if (closed.get()) return@withContext LedgerStartResult.Failed(Reason.CLOSED, "Ledger is closed")
        val validationError = validateStartInputs(seatRaces, settings, customRace, seatToEmpire)
        if (validationError != null) {
            return@withContext LedgerStartResult.Failed(Reason.UNAVAILABLE, validationError)
        }
        val created = createNetworkGame(seatRaces, settings, customRace, seatToEmpire, random)
        commitStart(created, seatToEmpire.toMap())
    }

    suspend fun startFromWorld(
        initialWorld: GameState,
        seatToEmpire: Map<Seat, String>
    ): LedgerStartResult = withContext(dispatcher) {
        if (closed.get()) return@withContext LedgerStartResult.Failed(Reason.CLOSED, "Ledger is closed")
        validateSettings(initialWorld.settings, null)?.let {
            return@withContext LedgerStartResult.Failed(Reason.UNAVAILABLE, it)
        }
        if (Seat.HOST !in seatToEmpire) {
            return@withContext LedgerStartResult.Failed(Reason.UNAVAILABLE, "Host seat is required")
        }
        if (seatToEmpire.values.distinct().size != seatToEmpire.size) {
            return@withContext LedgerStartResult.Failed(Reason.UNAVAILABLE, "Seat empire IDs must be unique")
        }
        for (empId in seatToEmpire.values) {
            if (initialWorld.empires.none { it.id == empId && it.isPlayer }) {
                return@withContext LedgerStartResult.Failed(Reason.UNAVAILABLE, "Missing human empire for assigned seat")
            }
        }
        commitStart(initialWorld, seatToEmpire.toMap())
    }

    private fun commitStart(
        candidateWorld: GameState,
        frozenMapping: Map<Seat, String>
    ): LedgerStartResult {
        val candidateHistory = SeatProjector.captureObservedBiomes(candidateWorld, frozenMapping, emptyMap())
        val (views, encoded) = projectAndPreflight(candidateWorld, frozenMapping, candidateHistory, 1L, emptyMap())
            ?: return LedgerStartResult.Failed(Reason.LIMIT, "A seat's position or reply exceeds the online limits")

        val nextSession = sessionGeneration + 1L
        sessionGeneration = nextSession
        world = candidateWorld
        seatToEmpire = frozenMapping
        revision = 1L
        historicalBiomes = candidateHistory
        bindingGeneration.clear()
        lastSequence.clear()
        receipts = emptyMap()
        val bindings = LinkedHashMap<Seat, Long>()
        for (seat in frozenMapping.keys) {
            bindingGeneration[seat] = 1L
            lastSequence[seat] = 0L
            bindings[seat] = 1L
        }
        return LedgerStartResult.Started(
            sessionGeneration = nextSession,
            revision = revision,
            seatToEmpire = frozenMapping,
            bindings = bindings,
            views = views,
            encodedViews = encoded
        )
    }

    suspend fun bindSeat(seat: Seat): Long = withContext(dispatcher) {
        check(!closed.get()) { "Ledger is closed" }
        val next = (bindingGeneration[seat] ?: 0L) + 1L
        bindingGeneration[seat] = next
        lastSequence[seat] = 0L
        receipts = receipts - seat
        next
    }

    suspend fun unbindSeat(seat: Seat) = withContext(dispatcher) {
        if (closed.get()) return@withContext
        val next = (bindingGeneration[seat] ?: 0L) + 1L
        bindingGeneration[seat] = next
        lastSequence[seat] = Long.MAX_VALUE
        receipts = receipts - seat
    }

    suspend fun submit(
        seat: Seat,
        sessionGeneration: Long,
        bindingGeneration: Long,
        seq: Long,
        basedOnRevision: Long,
        order: Order
    ): LedgerSubmitResult = withContext(dispatcher) {
        if (closed.get()) {
            return@withContext LedgerSubmitResult.Rejected(Reason.CLOSED, revision, seq)
        }
        val curWorld = world
            ?: return@withContext LedgerSubmitResult.Rejected(Reason.CLOSED, revision, seq)
        if (sessionGeneration != this@HostLedger.sessionGeneration) {
            return@withContext LedgerSubmitResult.Rejected(Reason.STALE, revision, seq)
        }
        val activeBinding = this@HostLedger.bindingGeneration[seat]
            ?: return@withContext LedgerSubmitResult.Rejected(Reason.STALE, revision, seq)
        if (bindingGeneration != activeBinding) {
            return@withContext LedgerSubmitResult.Rejected(Reason.STALE, revision, seq)
        }
        val prevSeq = lastSequence[seat] ?: 0L
        if (seq <= prevSeq) {
            return@withContext LedgerSubmitResult.Rejected(Reason.STALE, revision, seq)
        }
        if (basedOnRevision != revision) {
            return@withContext LedgerSubmitResult.Rejected(Reason.STALE, revision, seq)
        }
        val actorEmpireId = seatToEmpire[seat]
            ?: return@withContext LedgerSubmitResult.Rejected(Reason.UNAVAILABLE, revision, seq)

        val rememberedPlanets = historicalBiomes[actorEmpireId].orEmpty().keys
        when (val result = OrderRules.apply(curWorld, actorEmpireId, order, rememberedPlanets)) {
            is RuleResult.Rejected -> {
                lastSequence[seat] = seq
                receipts = receipts - seat
                LedgerSubmitResult.Rejected(result.reason, revision, seq)
            }
            is RuleResult.Accepted -> {
                val nextHistory = SeatProjector.captureObservedBiomes(result.next, seatToEmpire, historicalBiomes)
                val nextRevision = revision + 1L
                val nextReceipts = receipts + (seat to Receipt(seq, WireResult.Accepted(nextRevision, result.issuerOnly)))
                val (views, encoded) = projectAndPreflight(result.next, seatToEmpire, nextHistory, nextRevision, nextReceipts)
                    ?: return@withContext LedgerSubmitResult.Rejected(Reason.LIMIT, revision, seq)
                world = result.next
                historicalBiomes = nextHistory
                receipts = nextReceipts
                revision = nextRevision
                lastSequence[seat] = seq
                LedgerSubmitResult.Accepted(
                    revision = revision,
                    seq = seq,
                    notice = result.issuerOnly,
                    views = views,
                    encodedViews = encoded
                )
            }
        }
    }

    suspend fun currentView(seat: Seat): SeatView? = withContext(dispatcher) {
        val cur = world ?: return@withContext null
        if (seat !in seatToEmpire) return@withContext null
        SeatProjector.project(cur, seat, seatToEmpire, historicalBiomes)
    }

    suspend fun currentViews(): Map<Seat, SeatView> = withContext(dispatcher) {
        val cur = world ?: return@withContext emptyMap()
        seatToEmpire.keys.associateWith { seat ->
            SeatProjector.project(cur, seat, seatToEmpire, historicalBiomes)
        }
    }

    suspend fun currentRevision(): Long = withContext(dispatcher) { revision }

    suspend fun currentSessionGeneration(): Long = withContext(dispatcher) { sessionGeneration }

    suspend fun snapshotForLocalSave(): GameState? = withContext(dispatcher) { world }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            dispatcher.close()
            executor.shutdown()
        }
    }

    private fun projectAndPreflight(
        candidateWorld: GameState,
        mapping: Map<Seat, String>,
        history: Map<String, Map<String, PlanetType>>,
        revision: Long,
        replies: Map<Seat, Receipt>
    ): Pair<Map<Seat, SeatView>, Map<Seat, ByteArray>>? = try {
        val views = LinkedHashMap<Seat, SeatView>()
        val encoded = LinkedHashMap<Seat, ByteArray>()
        val rejection = WireResult.Rejected(revision, Reason.entries.maxBy { it.name.length })
        for (seat in mapping.keys) {
            val view = SeatProjector.project(candidateWorld, seat, mapping, history)
            SeatViewValidator.validate(view)
            views[seat] = view
            encoded[seat] = preflight(HostFrame.Position(revision, view))
            preflight(HostFrame.Reply(Long.MAX_VALUE, rejection, revision, view))
            replies[seat]?.let { preflight(HostFrame.Reply(it.seq, it.result, revision, view)) }
        }
        views to encoded
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: ProtocolException) {
        null
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun preflight(frame: HostFrame): ByteArray {
        val out = BoundedByteOutputStream(minOf(maxViewBytes, MAX_VIEW_FRAME_BYTES))
        strictJson.encodeToStream(HostFrame.serializer(), frame, out)
        val body = out.toByteArray()
        WireJson.preflight(body)
        return body
    }

    private fun validateStartInputs(
        seatRaces: Map<Seat, RaceId>,
        settings: GameSettings,
        customRace: CustomRaceConfig?,
        seatToEmpire: Map<Seat, String>
    ): String? {
        if (Seat.HOST !in seatRaces) return "Host seat must be present"
        if (seatRaces.size !in 1..4) return "Online matches support 1 to 4 seats"
        if (seatRaces.keys != seatToEmpire.keys) return "seatRaces and seatToEmpire must have identical seats"
        if (seatToEmpire.values.distinct().size != seatToEmpire.size) return "Empire IDs must be unique"
        for (id in seatToEmpire.values) {
            try {
                EmpireId(id)
            } catch (_: IllegalArgumentException) {
                return "Invalid empire ID format"
            }
        }
        for ((seat, race) in seatRaces) {
            if (seat != Seat.HOST && race == RaceId.CUSTOM) {
                return "Guest seats may only select built-in races"
            }
        }
        return validateSettings(settings, customRace)
    }

    private fun validateSettings(settings: GameSettings, customRace: CustomRaceConfig?): String? {
        if (settings.aiCount !in 0..MAX_AI_COUNT) return "aiCount must be in 0..$MAX_AI_COUNT"
        if (settings.maxTurnsScoreLimit !in 1..MAX_TURN_LIMIT) return "maxTurnsScoreLimit must be in 1..$MAX_TURN_LIMIT"
        try {
            settings.subspeciesId?.let { requireBoundedId(it, "subspecies") }
            for (race in listOfNotNull(settings.customRace, customRace)) {
                requireBoundedId(race.id, "custom race")
                for (name in listOf(race.name, race.adjective, race.leader)) {
                    DisplayName.requireCanonical(name)
                }
                val traits = race.selectedTraitIds
                require(traits.size <= GameData.CUSTOM_TRAITS.size)
                traits.forEach { requireBoundedId(it, "trait") }
                val picked = GameData.CUSTOM_TRAITS.filter { it.id in traits }
                require(picked.size == traits.size && picked.sumOf { it.pickCost } <= 10)
            }
        } catch (_: IllegalArgumentException) {
            return "Invalid online faction settings"
        }
        return null
    }

    companion object {
        const val DEFAULT_MAX_VIEW_BYTES = MAX_VIEW_FRAME_BYTES
        const val MAX_AI_COUNT = OrderRules.MAX_AI_COUNT
        const val MAX_TURN_LIMIT = OrderRules.MAX_TURN_LIMIT
        val strictJson = TableWire.json

        fun defaultEmpireIds(seats: Collection<Seat>): Map<Seat, String> =
            seats.sortedBy { it.ordinal }.associateWith { seat ->
                "emp_${seat.name.lowercase()}"
            }

        fun createNetworkGame(
            seatRaces: Map<Seat, RaceId>,
            settings: GameSettings,
            customRace: CustomRaceConfig? = null,
            seatToEmpire: Map<Seat, String> = defaultEmpireIds(seatRaces.keys),
            random: SecureRandom = SecureRandom()
        ): GameState {
            val orderedSeats = seatRaces.keys.sortedBy { it.ordinal }
            val hostRace = seatRaces.getValue(Seat.HOST)
            val normalizedSettings = settings.copy(
                humanPlayerCount = orderedSeats.size,
                customRace = if (hostRace == RaceId.CUSTOM) customRace ?: settings.customRace else null
            )
            val raw = GameEngine.createNewGame(hostRace, normalizedSettings)

            val rawHumans = raw.empires.filter { it.isPlayer }
            val rawAis = raw.empires.filter { !it.isPlayer }
            val empireIdMap = LinkedHashMap<String, String>()
            val usedEmpIds = mutableSetOf<String>()
            for ((idx, seat) in orderedSeats.withIndex()) {
                val targetId = seatToEmpire.getValue(seat)
                empireIdMap[rawHumans[idx].id] = targetId
                usedEmpIds.add(targetId)
            }
            for (ai in rawAis) {
                if (ai.id == "emp_crisis") {
                    empireIdMap[ai.id] = ai.id
                    usedEmpIds.add(ai.id)
                } else {
                    val anonId = randomUniqueId("emp", usedEmpIds, random)
                    empireIdMap[ai.id] = anonId
                }
            }

            val usedSysIds = mutableSetOf<String>()
            val systemIdMap = raw.systems.associate { it.id to randomUniqueId("sec", usedSysIds, random) }

            val usedPlanetIds = mutableSetOf<String>()
            val planetIdMap = LinkedHashMap<String, String>()
            val usedPopIds = mutableSetOf<String>()
            val popIdMap = LinkedHashMap<String, String>()
            for (sys in raw.systems) {
                for (p in sys.planets) {
                    planetIdMap[p.id] = randomUniqueId("pl", usedPlanetIds, random)
                    for (pop in p.pops) {
                        popIdMap[pop.id] = randomUniqueId("pop", usedPopIds, random)
                    }
                }
            }

            val usedFleetIds = mutableSetOf<String>()
            val fleetIdMap = raw.fleets.associate { it.id to randomUniqueId("flt", usedFleetIds, random) }

            val desiredRaceByOldEmpId = orderedSeats.mapIndexed { idx, seat ->
                rawHumans[idx].id to seatRaces.getValue(seat)
            }.toMap()

            fun mapEmp(id: String): String = empireIdMap[id] ?: id
            fun mapSys(id: String): String = systemIdMap[id] ?: id
            fun mapPlanet(id: String): String = planetIdMap[id] ?: id
            fun mapFleet(id: String): String = fleetIdMap[id] ?: id

            val remappedEmpires = raw.empires.map { emp ->
                val newId = mapEmp(emp.id)
                val seatRace = desiredRaceByOldEmpId[emp.id]
                val raceAdjusted = if (seatRace != null && seatRace != emp.race && seatRace != RaceId.CUSTOM) {
                    val trait = GameData.RACES.getValue(seatRace)
                    val sub = trait.subspecies.firstOrNull()
                    val gov = when (trait.category) {
                        RaceCategory.MECHANICAL -> GovernmentType.TECHNOCRACY
                        RaceCategory.SEMI_MECHANICAL -> GovernmentType.OLIGARCHY
                        RaceCategory.BIOLOGICAL -> GovernmentType.DEMOCRACY
                    }
                    emp.copy(
                        name = trait.name,
                        race = seatRace,
                        category = trait.category,
                        subspeciesId = sub?.id,
                        leader = trait.leader,
                        colorHex = trait.colorHex,
                        government = gov,
                        bonuses = GameData.combineBonuses(trait.bonuses, sub)
                    )
                } else emp

                raceAdjusted.copy(
                    id = newId,
                    relations = emp.relations.mapKeys { mapEmp(it.key) },
                    status = emp.status.mapKeys { mapEmp(it.key) },
                    tradeRoutes = emp.tradeRoutes.map { tr ->
                        tr.copy(empireId = mapEmp(tr.empireId), partnerEmpireId = mapEmp(tr.partnerEmpireId))
                    },
                    researchPactPartners = emp.researchPactPartners.map(::mapEmp),
                    embargoedEmpires = emp.embargoedEmpires.map(::mapEmp),
                    customDesigns = emp.customDesigns.map { d -> d.copy(empireId = mapEmp(d.empireId)) },
                    leaders = emp.leaders.map { ldr ->
                        val mappedTarget = when (ldr.role) {
                            LeaderRole.GOVERNOR -> ldr.assignedTargetId?.let(::mapPlanet)
                            LeaderRole.ADMIRAL -> ldr.assignedTargetId?.let(::mapFleet)
                            LeaderRole.SCIENTIST -> ldr.assignedTargetId
                        }
                        ldr.copy(assignedTargetId = mappedTarget)
                    }
                )
            }

            val newRaceByNewEmpId = remappedEmpires.associate { it.id to it.race }
            val homeBiomeByNewEmpId = remappedEmpires.associate { emp ->
                val biome = if (emp.race == RaceId.CUSTOM && emp.id == seatToEmpire[Seat.HOST]) {
                    normalizedSettings.customRace?.preferredBiome ?: PlanetType.TERRAN
                } else {
                    val trait = GameData.RACES[emp.race]
                    val sub = trait?.subspecies?.firstOrNull { it.id == emp.subspeciesId }
                    sub?.preferredBiome ?: PlanetType.TERRAN
                }
                emp.id to biome
            }

            val publicCoordinates = raw.systems.map { it.x to it.y }.shuffled(random)
            val remappedSystems = raw.systems.mapIndexed { systemIndex, sys ->
                val newSysId = mapSys(sys.id)
                sys.copy(
                    id = newSysId,
                    x = publicCoordinates[systemIndex].first,
                    y = publicCoordinates[systemIndex].second,
                    planets = sys.planets.map { p ->
                        val newOwner = p.owner?.let(::mapEmp)
                        val adjustedType = if (newOwner != null && p.owner in desiredRaceByOldEmpId) {
                            homeBiomeByNewEmpId[newOwner] ?: p.type
                        } else p.type
                        val ownerRace = newOwner?.let { newRaceByNewEmpId[it] }
                        p.copy(
                            id = mapPlanet(p.id),
                            systemId = newSysId,
                            type = adjustedType,
                            owner = newOwner,
                            blockadedBy = p.blockadedBy?.let(::mapEmp),
                            pops = p.pops.map { pop ->
                                pop.copy(
                                    id = popIdMap[pop.id] ?: pop.id,
                                    species = ownerRace ?: pop.species
                                )
                            }
                        )
                    },
                    starbase = sys.starbase?.copy(systemId = newSysId),
                    megastructure = sys.megastructure?.copy(systemId = newSysId),
                    anomalyScannedBy = sys.anomalyScannedBy.map(::mapEmp),
                    exploredBy = sys.planets.mapNotNull { p -> p.owner?.let(::mapEmp) }.distinct(),
                    wormholeTargetId = sys.wormholeTargetId?.let(::mapSys),
                    miningStationOwner = sys.miningStationOwner?.let(::mapEmp),
                    culturalInfluence = sys.culturalInfluence.mapKeys { mapEmp(it.key) },
                    guardian = sys.guardian?.copy(defeatedBy = sys.guardian.defeatedBy?.let(::mapEmp))
                )
            }

            val sensedSystems = GameEngine.revealAroundColonies(remappedSystems)
            val shuffledSystems = sensedSystems.shuffled(random)

            val remappedFleets = raw.fleets.map { f ->
                val originSystemId = mapSys(f.originSystemId)
                val origin = remappedSystems.single { it.id == originSystemId }
                f.copy(
                    id = mapFleet(f.id),
                    empireId = mapEmp(f.empireId),
                    x = origin.x,
                    y = origin.y,
                    originSystemId = originSystemId,
                    targetSystemId = f.targetSystemId?.let(::mapSys)
                )
            }

            val remappedSenate = raw.senate.copy(
                presidentEmpireId = raw.senate.presidentEmpireId.takeIf { it.isNotBlank() }?.let(::mapEmp) ?: ""
            )
            val remappedCrisis = raw.crisis.copy(
                targetSystemId = raw.crisis.targetSystemId?.let(::mapSys)
            )
            val remappedCombat = raw.activeCombat?.let { c ->
                c.copy(
                    systemId = mapSys(c.systemId),
                    attackerEmpireId = mapEmp(c.attackerEmpireId),
                    defenderEmpireId = mapEmp(c.defenderEmpireId),
                    winner = c.winner?.let(::mapEmp),
                    units = c.units.map { u -> u.copy(empireId = mapEmp(u.empireId)) }
                )
            }
            val remappedInvasion = raw.activeInvasion?.let { inv ->
                inv.copy(
                    systemId = mapSys(inv.systemId),
                    planetId = mapPlanet(inv.planetId),
                    attackerEmpireId = mapEmp(inv.attackerEmpireId),
                    defenderEmpireId = mapEmp(inv.defenderEmpireId)
                )
            }
            val remappedProposal = raw.pendingProposal?.let {
                it.copy(fromEmpireId = mapEmp(it.fromEmpireId), targetEmpireId = it.targetEmpireId?.let(::mapEmp))
            }

            return raw.copy(
                playerEmpireId = mapEmp(raw.playerEmpireId),
                awaitingHotseatHandoff = false,
                empires = remappedEmpires,
                systems = shuffledSystems,
                fleets = remappedFleets,
                senate = remappedSenate,
                crisis = remappedCrisis,
                activeCombat = remappedCombat,
                activeInvasion = remappedInvasion,
                pendingProposal = remappedProposal,
                settings = normalizedSettings
            )
        }

        private fun randomUniqueId(prefix: String, used: MutableSet<String>, random: SecureRandom): String {
            val bytes = ByteArray(4)
            while (true) {
                random.nextBytes(bytes)
                val hex = bytes.joinToString("") { "%02x".format(it) }
                val candidate = "${prefix}_$hex"
                if (used.add(candidate)) return candidate
            }
        }
    }
}

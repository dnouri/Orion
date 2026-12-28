package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*

object SeatViewValidator {
    private const val MAX_SYSTEMS = 34
    private const val MAX_PLANETS_PER_SYSTEM = 2
    private const val MAX_POPULATION = 30
    private const val MAX_CRISIS_EMPIRES = 1
    private val maxContacts = Seat.entries.size - 1 + OrderRules.MAX_AI_COUNT + MAX_CRISIS_EMPIRES
    private val technologies = GameData.TECHNOLOGIES.mapTo(mutableSetOf()) { TechId(it.id) }
    private val maxChoices = GameData.RANDOM_EVENTS.maxOf { it.choices.size }

    fun validate(view: SeatView) {
        val contacts = view.others.index(maxContacts) { it.id }.keys
        require(view.me.card.id !in contacts)
        for (card in view.others + view.me.card) {
            DisplayName.requireCanonical(card.name)
            DisplayName.requireCanonical(card.leader)
        }
        val empires = contacts + view.me.card.id
        validateDecision(view, empires)
        val chart = view.chart.index(MAX_SYSTEMS) { it.id }
        require(chart.isNotEmpty())
        for (beacon in view.chart) checkPosition(beacon.x, beacon.y)
        val colonies = view.ownColonies.index(chart.size * MAX_PLANETS_PER_SYSTEM) { it.id }
        val fleets = view.ownFleets.index(OrderRules.MAX_HULLS) { it.id }
        val surveys = view.surveys.index(chart.size) { it.at }
        require(chart.keys.containsAll(surveys.keys))
        validateSurveys(view, surveys, colonies, empires)
        validateEmpire(view.me, contacts, colonies.keys, fleets.keys)
        val designs = view.me.designs.index(OrderRules.MAX_CUSTOM_DESIGNS) { it.id }
        for (design in designs.values) {
            require(GameData.hullForShip(design.id.value) == null)
            require(design.spec.components.size in 1..BlueprintSpec.MAX_COMPONENTS)
            require(design.quote == Shipyard.quote(design.spec, view.me.research.learned))
        }
        val queued = validateColonies(view.ownColonies, designs.keys)
        val built = validateFleets(view, chart.keys, surveys, designs)
        require(queued + built <= OrderRules.MAX_HULLS)
    }

    private fun validateSurveys(
        view: SeatView,
        surveys: Map<BeaconId, Survey>,
        colonies: Map<PlanetId, MyColony>,
        empires: Set<EmpireId>
    ) {
        val planets = mutableSetOf<PlanetId>()
        val owned = mutableSetOf<PlanetId>()
        for (survey in surveys.values) {
            survey.name.checkText()
            survey.knownWormholeTo?.let { require(it != survey.at && it in surveys) }
            val live = survey.live
            val local = survey.planets.index(MAX_PLANETS_PER_SYSTEM) { it.id }
            require(local.isNotEmpty())
            for (planet in local.values) {
                require(planets.add(planet.id))
                planet.name.checkText()
                planet.landmark?.checkText()
                planet.surfaceResource?.checkText()
                if (live == null) require(planet.maxPopulation == null)
                else require(planet.type != null && planet.maxPopulation != null && planet.maxPopulation in 1..MAX_POPULATION)
            }
            if (live == null) continue
            live.mineOwner?.let { require(it in empires) }
            live.guardian?.name?.checkText()
            live.base?.let {
                it.name.checkText()
                require(it.level in 1..3)
            }
            val occupations = live.occupations.index(local.size) { it.planet }
            require(occupations.keys == local.keys)
            for ((id, occupation) in occupations) {
                require(occupation.ruler == null || occupation.ruler in empires)
                if (occupation.ruler == view.me.card.id) {
                    val colony = requireNotNull(colonies[id])
                    require(colony.at == survey.at && colony.maxPopulation == local.getValue(id).maxPopulation)
                    owned.add(id)
                }
            }
        }
        require(owned == colonies.keys)
        view.sightings.index(view.others.size * surveys.size) { it }
        for (sighting in view.sightings) {
            require(sighting.owner != view.me.card.id && sighting.owner in empires)
            require(surveys[sighting.at]?.live != null)
        }
    }

    private fun validateEmpire(me: MyEmpire, contacts: Set<EmpireId>, colonies: Set<PlanetId>, fleets: Set<FleetId>) {
        require(me.policies.size <= OrderRules.MAX_POLICIES)
        me.subspeciesId?.let { requireBoundedId(it, "subspecies") }
        require(me.diplomacy.index(contacts.size) { it.other }.keys == contacts)
        require(me.tradePartnerIds == me.diplomacy.filter { it.trading }.mapTo(mutableSetOf()) { it.other })
        with(me.research) {
            require(current == null || current in technologies)
            require(technologies.containsAll(learned) && technologies.containsAll(locked) && technologies.containsAll(progress.keys))
        }
        with(me.bonuses) {
            require(listOf(research, production, growth, combat, culture, trade, upkeepMod, shieldBonus, empVulnerability, espionageBonus)
                .all { it.isFinite() })
        }
        val maxLeaders = GameData.LEADERS_CATALOG.size
        require(me.council.size <= maxLeaders && me.recruits.size <= maxLeaders)
        require(me.recruits.all { it.member.assignedTargetId == null })
        val leaders = me.council + me.recruits.map { it.member }
        leaders.index(maxLeaders) { it.id }
        for (member in leaders) {
            member.name.checkText()
            member.description.checkText(512)
            require(member.bonusVal.isFinite())
            val target = member.assignedTargetId ?: continue
            when (member.role) {
                LeaderRole.ADMIRAL -> require(FleetId(target) in fleets)
                LeaderRole.GOVERNOR -> require(PlanetId(target) in colonies)
                LeaderRole.SCIENTIST -> require(target == "empire_science")
            }
        }
    }

    private fun validateColonies(colonies: List<MyColony>, designs: Set<DesignId>): Int {
        val pops = mutableSetOf<String>()
        val reserved = mutableSetOf<BeaconId>()
        var queuedHulls = 0
        for (colony in colonies) {
            require(colony.pops.size == colony.population && colony.population in 0..colony.maxPopulation)
            require(colony.food in 0..100 && colony.industry in 0..100 && colony.research in 0..100)
            require(colony.morale in 0..100 && colony.pollution in 0..100)
            for (pop in colony.pops) {
                require(pops.add(requireBoundedId(pop.id, "population")))
                require(pop.happiness in 0..100)
            }
            require(colony.queue.size <= OrderRules.MAX_BUILD_QUEUE)
            require(colony.queue.isEmpty() || colony.building != null)
            for (line in listOfNotNull(colony.building) + colony.queue) {
                line.label.checkText()
                require(line.cost > 0 && line.progress in 0..line.cost)
                when (val project = line.project) {
                    is Project.Blueprint -> {
                        require(project.myDesign in designs)
                        queuedHulls++
                    }
                    is Project.Hull -> queuedHulls++
                    is Project.Mega -> require(reserved.add(colony.at))
                    is Project.Building, Project.Terraform -> Unit
                }
            }
        }
        return queuedHulls
    }

    private fun validateFleets(
        view: SeatView,
        chart: Set<BeaconId>,
        surveys: Map<BeaconId, Survey>,
        designs: Map<DesignId, MyDesign>
    ): Int {
        val admirals = view.me.council.filter { it.role == LeaderRole.ADMIRAL }.map { it.id }
        var hulls = 0
        for (fleet in view.ownFleets) {
            require(fleet.from in chart)
            require(!fleet.canFightInOrbit || fleet.journey == FleetJourney.Stationed)
            when (val journey = fleet.journey) {
                FleetJourney.Stationed -> require(surveys[fleet.from]?.live != null)
                FleetJourney.UnknownTransit -> Unit
                is FleetJourney.Transit -> {
                    require(fleet.from in surveys && journey.to in surveys)
                    checkPosition(journey.x, journey.y)
                    require(journey.progress in 0..100 && journey.currentTurn in 0 until journey.totalTurns)
                }
            }
            require(fleet.admiral == null || fleet.admiral in admirals)
            require(fleet.ships.isNotEmpty())
            fleet.ships.index(designs.size + HullSize.entries.size) { it.designId }
            for (stack in fleet.ships) {
                stack.label.checkText()
                val custom = designs[DesignId(stack.designId)]
                require(stack.hull == (custom?.spec?.hull ?: GameData.hullForShip(stack.designId)?.id))
                require(stack.count in 1..(OrderRules.MAX_HULLS - hulls))
                hulls += stack.count
            }
            require(fleet.troopTransports == fleet.ships.filter { it.hull == HullSize.TRANSPORT_SHIP }.sumOf { it.count })
            require(fleet.colonyShips == fleet.ships.filter { it.hull == HullSize.COLONY_SHIP }.sumOf { it.count })
        }
        return hulls
    }

    private fun validateDecision(view: SeatView, empires: Set<EmpireId>) {
        val board = view.public
        require(board.turn in 1..OrderRules.MAX_TURN_LIMIT)
        require((board.actingSeat == null) == (board.terminalResult != null))
        require((board.actingSeat == view.seat) == (view.decision != MyDecision.Waiting))
        board.terminalResult?.checkText()
        board.winner?.let { require(it in empires && board.terminalResult != null) }
        board.pendingProposal?.let {
            require(view.decision == MyDecision.Strategy && it.turn in 1..board.turn)
            require(it.from != view.me.card.id && it.from in empires)
        }
        board.senate.president?.let { require(it in empires) }
        board.senate.resolution?.let {
            it.title.checkText()
            it.description.checkText(512)
        }
        board.senate.laws.index(16) { requireBoundedId(it, "law") }
        require(view.myDigest.size <= 32)
        view.myDigest.forEach { it.checkText(256) }
        when (val decision = view.decision) {
            is MyDecision.Event -> {
                decision.title.checkText()
                decision.description.checkText(512)
                decision.choices.index(maxChoices) { it.id }
                for (choice in decision.choices) {
                    choice.title.checkText()
                    choice.effect.checkText(256)
                }
            }
            is MyDecision.Battle -> {
                require(decision.turn >= 1 && decision.mine.size <= 5 && decision.hostile.size <= 5)
                val units = decision.mine.map { it.visible } + decision.hostile
                units.index(9) { it.id }
                units.index(9) { it.cell }
                decision.mine.forEach { it.label.checkText(256) }
                for (unit in units) {
                    require(unit.facing in 0..3 && (unit.shieldFacings.isEmpty() || unit.shieldFacings.size == 4))
                }
                when (decision.winner) {
                    null -> require(decision.mine.isNotEmpty() && decision.hostile.isNotEmpty())
                    view.me.card.id -> require(decision.mine.isNotEmpty() && decision.hostile.isEmpty())
                    else -> require(decision.winner in empires && decision.mine.isEmpty() && decision.hostile.isNotEmpty())
                }
            }
            is MyDecision.Landing -> {
                require(decision.troops >= 0 && decision.garrison >= 0 && decision.shields >= 0)
                require(decision.finished == (decision.troops == 0 || decision.garrison == 0))
                require(decision.won == (decision.garrison == 0))
            }
            MyDecision.Waiting, MyDecision.Strategy -> Unit
        }
    }

    private fun checkPosition(x: Float, y: Float) = require(x in 0f..1f && y in 0f..1f)

    private fun String.checkText(maxBytes: Int = DisplayName.MAX_UTF8_BYTES) {
        require(length <= maxBytes && toByteArray(Charsets.UTF_8).size <= maxBytes)
        require(none { it.code < 0x20 || it.code == 0x7f })
    }

    private inline fun <T, K> List<T>.index(maximum: Int, id: (T) -> K): Map<K, T> {
        require(size <= maximum)
        val indexed = associateBy(id)
        require(indexed.size == size)
        return indexed
    }
}

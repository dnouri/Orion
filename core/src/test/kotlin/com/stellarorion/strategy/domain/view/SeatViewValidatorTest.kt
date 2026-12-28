package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import org.junit.Assert.*
import org.junit.Test

class SeatViewValidatorTest {
    private val world = GameEngine.createNewGame(
        RaceId.TERRAN, GameSettings(humanPlayerCount = 2, aiCount = 0, enableFogOfWar = false)
    )
    private val host = world.playerEmpireId
    private val other = world.empires.single { it.id != host }.id
    private val seats = mapOf(Seat.HOST to host, Seat.TWO to other)
    private fun project(state: GameState) = SeatProjector.project(state, Seat.HOST, seats, emptyMap())
    private val view = project(world)
    private val colony = view.ownColonies.single()
    private val home = view.surveys.single { it.at == colony.at }
    private val fleet = view.ownFleets.single()
    private val transit = FleetJourney.Transit(view.sightings.single().at, 0.4f, 0.5f, 25, 4, 1)
    private val moving = fleet.copy(journey = transit, canFightInOrbit = false)
    private val stranger = EmpireId("missing")
    private val absent = BeaconId("absent")

    private fun reject(vararg views: SeatView) {
        views.forEachIndexed { index, candidate ->
            assertThrows("Malformed view $index was accepted", IllegalArgumentException::class.java) {
                SeatViewValidator.validate(candidate)
            }
        }
    }

    private fun withHome(survey: Survey) = view.copy(surveys = view.surveys.map { if (it.at == home.at) survey else it })
    private fun withColony(value: MyColony) = view.copy(ownColonies = listOf(value))
    private fun withFleet(value: MyFleet) = view.copy(ownFleets = listOf(value))

    @Test
    fun duplicatedAndOversizedMapsNeverReachTheBoardAdapter() {
        SeatViewValidator.validate(view)
        reject(
            view.copy(chart = List(2048) { view.chart.first() }),
            view.copy(chart = view.chart + view.chart.first()),
            view.copy(surveys = view.surveys + home),
            view.copy(chart = view.chart + List(35) { Beacon(BeaconId("id$it"), 0.1f, 0.2f) }),
            view.copy(surveys = view.surveys + home.copy(at = absent)),
            withHome(home.copy(planets = home.planets + home.planets.single())),
            view.copy(ownColonies = listOf(colony, colony)),
            view.copy(ownFleets = listOf(fleet, fleet)),
            view.copy(chart = view.chart.map { it.copy(x = Float.NaN) }),
            withFleet(moving.copy(journey = transit.copy(y = Float.POSITIVE_INFINITY))),
            view.copy(others = view.others + view.me.card),
            view.copy(sightings = view.sightings + view.sightings.single())
        )
    }

    @Test
    fun historicalAndLiveReportsRequireConsistentOccupationsBiomesAndReferences() {
        val far = view.surveys.single { it.at == view.sightings.single().at }
        val stale = far.copy(live = null, planets = far.planets.map { it.copy(maxPopulation = null) })
        val surveys = view.surveys.map { if (it.at == far.at) stale else it }
        SeatViewValidator.validate(view.copy(surveys = surveys, sightings = emptyList()))
        val live = home.live!!
        reject(
            view.copy(surveys = surveys),
            view.copy(surveys = surveys + far),
            view.copy(surveys = view.surveys.map { if (it.at == far.at) far.copy(live = null) else it }, sightings = emptyList()),
            withHome(home.copy(live = null)),
            withHome(home.copy(planets = home.planets.map { it.copy(type = null) })),
            withHome(home.copy(knownWormholeTo = absent)),
            view.copy(surveys = listOf(home.copy(knownWormholeTo = far.at)), sightings = emptyList()),
            withHome(home.copy(live = live.copy(occupations = emptyList()))),
            withHome(home.copy(live = live.copy(occupations = listOf(Occupation(colony.id, null))))),
            withHome(home.copy(live = live.copy(mineOwner = stranger))),
            view.copy(ownColonies = emptyList()),
            withColony(colony.copy(at = far.at)),
            withFleet(fleet.copy(from = absent)),
            withFleet(moving.copy(journey = transit.copy(to = absent))),
            withFleet(fleet.copy(admiral = LeaderId("missing"))),
            view.copy(sightings = listOf(FleetSighting(stranger, home.at))),
            view.copy(sightings = listOf(FleetSighting(view.me.card.id, home.at)))
        )
    }

    @Test
    fun measuredJourneysRequireTwoSurveysAndOnlyStationedFleetsCanFightInOrbit() {
        val hidden = withFleet(moving).copy(surveys = listOf(home.copy(knownWormholeTo = null)), sightings = emptyList())
        SeatViewValidator.validate(withFleet(moving))
        SeatViewValidator.validate(hidden.copy(ownFleets = listOf(moving.copy(journey = FleetJourney.UnknownTransit))))
        reject(
            hidden,
            withFleet(moving.copy(journey = transit.copy(progress = 101))),
            withFleet(moving.copy(journey = transit.copy(totalTurns = 0))),
            withFleet(moving.copy(journey = transit.copy(currentTurn = -1))),
            withFleet(moving.copy(journey = transit.copy(currentTurn = 5))),
            withFleet(moving.copy(canFightInOrbit = true)),
            withFleet(fleet.copy(journey = FleetJourney.UnknownTransit, canFightInOrbit = true))
        )
    }

    @Test
    fun queuesDesignsAndFleetStacksAreBoundedAndResolvable() {
        val spec = BlueprintSpec.from(DisplayName.parse("Ship"), HullSize.SCOUT, listOf(ComponentId("engine_nuclear")))
        val design = MyDesign(DesignId("scout_design"), spec, Shipyard.quote(spec, emptySet())!!)
        val line = BuildLine(Project.Blueprint(design.id), "Ship", 0, design.quote.cost)
        val designs = List(32) { design.copy(id = DesignId("id$it")) }
        val full = colony.copy(building = line, queue = List(5) { line })
        SeatViewValidator.validate(withColony(full).copy(me = view.me.copy(designs = listOf(design))))
        SeatViewValidator.validate(view.copy(me = view.me.copy(designs = designs)))
        val oversized = BlueprintSpec.from(spec.name, spec.hull, List(14) { ComponentId("comp_basic") })
        reject(
            withColony(full),
            withColony(full.copy(queue = full.queue + line)).copy(me = view.me.copy(designs = listOf(design))),
            withColony(colony.copy(pops = colony.pops + colony.pops.first(), population = colony.population + 1)),
            view.copy(me = view.me.copy(designs = designs + design)),
            view.copy(me = view.me.copy(designs = listOf(design, design))),
            view.copy(me = view.me.copy(designs = listOf(design.copy(spec = oversized)))),
            view.copy(me = view.me.copy(policies = PolicyEdict.entries.toSet())),
            withFleet(fleet.copy(ships = emptyList())),
            withFleet(fleet.copy(ships = listOf(fleet.ships.first().copy(count = Int.MAX_VALUE)))),
            withFleet(fleet.copy(ships = listOf(fleet.ships.first().copy(designId = "missing")))),
            withFleet(fleet.copy(ships = fleet.ships + fleet.ships.first()))
        )
    }

    @Test
    fun publicAndPrivatePanelsRequireTheSameContactsAndBoundedText() {
        val me = view.me
        reject(
            view.copy(me = me.copy(card = me.card.copy(name = "星".repeat(48)))),
            view.copy(me = me.copy(card = me.card.copy(leader = "x".repeat(49)))),
            view.copy(me = me.copy(council = listOf(me.recruits.first().member))),
            view.copy(me = me.copy(diplomacy = listOf(me.diplomacy.single().copy(other = stranger)))),
            view.copy(me = me.copy(tradePartnerIds = setOf(stranger))),
            view.copy(me = me.copy(research = me.research.copy(current = TechId("missing")))),
            view.copy(me = me.copy(bonuses = me.bonuses.copy(combat = Double.NaN))),
            view.copy(public = view.public.copy(senate = view.public.senate.copy(president = stranger))),
            view.copy(myDigest = List(33) { "Turn" }),
            view.copy(myDigest = listOf("星".repeat(256))),
            withHome(home.copy(name = "x".repeat(4096)))
        )
    }

    @Test
    fun decisionsMatchTheActingSeatAndReferenceExistingParticipants() {
        val battle = GameEngine.createCombatState(home.at.value, host, other, world)!!
        val battleView = project(world.copy(activeCombat = battle))
        val decision = battleView.decision as MyDecision.Battle
        val dilemma = GameData.RANDOM_EVENTS.first { it.choices.isNotEmpty() }
        val event = project(world.copy(activeEvent = dilemma)).decision as MyDecision.Event
        SeatViewValidator.validate(battleView)
        SeatViewValidator.validate(view.copy(decision = event))
        SeatViewValidator.validate(project(world.copy(status = GameStateStatus.DEFEAT)))
        reject(
            view.copy(decision = MyDecision.Waiting),
            view.copy(public = view.public.copy(actingSeat = Seat.TWO)),
            view.copy(public = view.public.copy(terminalResult = "Defeat")),
            view.copy(public = view.public.copy(winner = EmpireId(other))),
            view.copy(public = view.public.copy(pendingProposal = PublicProposal(stranger, TreatyKind.TRADE, 1))),
            view.copy(decision = event.copy(choices = event.choices + event.choices.first())),
            view.copy(decision = decision.copy(winner = stranger)),
            view.copy(decision = decision.copy(winner = EmpireId(other))),
            view.copy(decision = MyDecision.Landing(InvasionTactic.BLITZ, 4, 10, 0, true, finished = false, won = true)),
            view.copy(decision = decision.copy(hostile = listOf(decision.mine.first().visible))),
            view.copy(decision = decision.copy(mine = decision.mine.map {
                it.copy(visible = it.visible.copy(shieldFacings = List(5) { 0 }))
            }))
        )
    }
}

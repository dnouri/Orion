package com.stellarorion.strategy.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stellarorion.strategy.R
import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.ui.components.AnimatedPlanetOrb
import com.stellarorion.strategy.ui.LocalAppStrings
import com.stellarorion.strategy.ui.LocalBoardInteraction
import com.stellarorion.strategy.ui.theme.LocalHudAccent
import com.stellarorion.strategy.ui.theme.MonoNumericStyle
import com.stellarorion.strategy.ui.theme.OrionColors
import kotlin.math.roundToInt

@Composable
fun ColonyScreen(
    gameState: GameState,
    selectedSystemId: String?,
    onUpdateSliders: (String, Int, Int, Int) -> Unit,
    onToggleAutoGovernor: (String) -> Unit,
    onRushBuyBuild: (String) -> Unit,
    onQueueTerraform: (String) -> Unit,
    onQueueBuilding: (String, BuildingType) -> Unit,
    onQueueShip: (String, HullSize) -> Unit,
    onQueueCustomShip: (String, ShipDesign) -> Unit,
    onQueueMegastructure: (String, MegastructureType) -> Unit
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    val playerEmpire = gameState.empires.firstOrNull { it.id == gameState.playerEmpireId }
    val ownedPlanets = remember(gameState.systems, gameState.playerEmpireId) {
        gameState.systems.flatMap { sys ->
            sys.planets.filter { it.owner == gameState.playerEmpireId }
        }
    }

    var selectedPlanetId by remember(selectedSystemId) {
        val fromSys = ownedPlanets.firstOrNull { it.systemId == selectedSystemId }?.id
        mutableStateOf(fromSys ?: ownedPlanets.firstOrNull()?.id)
    }

    val activePlanet = ownedPlanets.firstOrNull { it.id == selectedPlanetId } ?: ownedPlanets.firstOrNull()
    val activeSystem = activePlanet?.let { p -> gameState.systems.firstOrNull { it.id == p.systemId } }
    val config = LocalConfiguration.current
    val isWide = config.screenWidthDp >= 720

    if (activePlanet == null || playerEmpire == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(str.noColonies, style = MaterialTheme.typography.titleMedium, color = OrionColors.TextSecondary)
        }
        return
    }

    if (isWide) {
        Row(
            modifier = Modifier.fillMaxSize().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                modifier = Modifier.width(260.dp).fillMaxHeight(),
                color = OrionColors.PanelSlate,
                border = BorderStroke(1.dp, OrionColors.BorderSubtle),
                shape = RoundedCornerShape(10.dp)
            ) {
                LazyColumn(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text("${str.imperialColonies} (${ownedPlanets.size})", style = MaterialTheme.typography.labelMedium, color = accent)
                    }
                    items(ownedPlanets, key = { it.id }) { planet ->
                        ColonySelectorItem(
                            planet = planet,
                            selected = planet.id == activePlanet.id,
                            onClick = { selectedPlanetId = planet.id }
                        )
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                ColonyDetailHub(
                    planet = activePlanet,
                    system = activeSystem,
                    playerEmpire = playerEmpire,
                    onUpdateSliders = onUpdateSliders,
                    onToggleAutoGovernor = onToggleAutoGovernor,
                    onRushBuyBuild = onRushBuyBuild,
                    onQueueTerraform = onQueueTerraform,
                    onQueueBuilding = onQueueBuilding,
                    onQueueShip = onQueueShip,
                    onQueueCustomShip = onQueueCustomShip,
                    onQueueMegastructure = onQueueMegastructure
                )
            }
        }
    } else {
        Column(modifier = Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ownedPlanets.forEach { planet ->
                    val selected = planet.id == activePlanet.id
                    Surface(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { selectedPlanetId = planet.id },
                        color = if (selected) accent.copy(alpha = 0.2f) else OrionColors.PanelSlate,
                        border = BorderStroke(1.dp, if (selected) accent else OrionColors.BorderSubtle),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Text(planet.name, fontWeight = FontWeight.SemiBold, color = if (selected) accent else OrionColors.TextPrimary)
                            Text("Pop ${planet.pops.size}/${planet.maxPopulation}", style = MonoNumericStyle.copy(fontSize = 11.sp), color = OrionColors.TextSecondary)
                        }
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                ColonyDetailHub(
                    planet = activePlanet,
                    system = activeSystem,
                    playerEmpire = playerEmpire,
                    onUpdateSliders = onUpdateSliders,
                    onToggleAutoGovernor = onToggleAutoGovernor,
                    onRushBuyBuild = onRushBuyBuild,
                    onQueueTerraform = onQueueTerraform,
                    onQueueBuilding = onQueueBuilding,
                    onQueueShip = onQueueShip,
                    onQueueCustomShip = onQueueCustomShip,
                    onQueueMegastructure = onQueueMegastructure
                )
            }
        }
    }
}

@Composable
private fun ColonySelectorItem(planet: Planet, selected: Boolean, onClick: () -> Unit) {
    val accent = LocalHudAccent.current
    Surface(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
        color = if (selected) OrionColors.SurfaceElevated else OrionColors.SpaceBlack,
        border = BorderStroke(1.dp, if (selected) accent else OrionColors.BorderSubtle),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(planet.name, fontWeight = FontWeight.Bold, color = if (selected) accent else OrionColors.TextPrimary)
            Text("${planet.type.name} | Pop ${planet.pops.size}/${planet.maxPopulation}", style = MonoNumericStyle.copy(fontSize = 11.sp), color = OrionColors.TextSecondary)
            Text(
                text = planet.currentBuild?.let { "Building: ${it.itemId}" } ?: "Queue Idle",
                style = MaterialTheme.typography.labelMedium,
                color = if (planet.currentBuild != null) OrionColors.AmberGold else OrionColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ColonyDetailHub(
    planet: Planet,
    system: StarSystem?,
    playerEmpire: Empire,
    onUpdateSliders: (String, Int, Int, Int) -> Unit,
    onToggleAutoGovernor: (String) -> Unit,
    onRushBuyBuild: (String) -> Unit,
    onQueueTerraform: (String) -> Unit,
    onQueueBuilding: (String, BuildingType) -> Unit,
    onQueueShip: (String, HullSize) -> Unit,
    onQueueCustomShip: (String, ShipDesign) -> Unit,
    onQueueMegastructure: (String, MegastructureType) -> Unit
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    val actionsEnabled = LocalBoardInteraction.current?.canOrder != false
    var buildCategoryTab by remember { mutableIntStateOf(0) } // 0 = Buildings, 1 = Hulls, 2 = Blueprints, 3 = Megastructures
    val bannerDrawable = when (planet.type) {
        PlanetType.VOLCANIC, PlanetType.BARREN, PlanetType.ARID -> R.drawable.planet_volcanic_surface
        else -> R.drawable.planet_terran_surface
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        // Planet Banner Card with Animated 3D Orb & Landmarks
        item {
            Surface(
                color = OrionColors.PanelSlate,
                border = BorderStroke(1.dp, if (planet.blockadedBy != null) OrionColors.CrimsonDanger else OrionColors.BorderSubtle),
                shape = RoundedCornerShape(12.dp)
            ) {
                Box(modifier = Modifier.fillMaxWidth().height(150.dp)) {
                    Image(
                        painter = painterResource(id = bannerDrawable),
                        contentDescription = planet.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().alpha(0.45f)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Brush.horizontalGradient(listOf(OrionColors.SpaceBlack.copy(alpha = 0.94f), OrionColors.SpaceBlack.copy(alpha = 0.45f))))
                    )
                    Row(
                        modifier = Modifier.fillMaxSize().padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(planet.name, style = MaterialTheme.typography.headlineMedium, color = OrionColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = "${planet.type.name} • ${planet.mineralRichness.name}${planet.rarityYield?.let { " • $it" } ?: ""}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = OrionColors.AmberGold
                                )
                                planet.landmark?.let { lm ->
                                    Text("Landmark: $lm", style = MaterialTheme.typography.labelMedium, fontSize = 11.sp, color = OrionColors.EmeraldSuccess)
                                }
                                if (planet.blockadedBy != null) {
                                    Text("ORBITAL BLOCKADE (-35% OUTPUT)", style = MaterialTheme.typography.labelMedium, fontSize = 11.sp, color = OrionColors.CrimsonDanger)
                                }
                            }
                            Text(
                                text = "POP ${planet.pops.size}/${planet.maxPopulation}  •  MORALE ${planet.morale}%  •  POLL ${planet.pollution}%",
                                style = MonoNumericStyle.copy(fontSize = 11.sp),
                                color = if (planet.pollution > 45) OrionColors.CrimsonDanger else accent
                            )
                        }
                        AnimatedPlanetOrb(
                            planetType = planet.type,
                            hasRings = planet.landmark != null || system?.megastructure != null,
                            modifier = Modifier.size(104.dp)
                        )
                    }
                }
            }
        }

        // Economy & Governor Card
        item {
            Surface(
                color = OrionColors.PanelSlate,
                border = BorderStroke(1.dp, OrionColors.BorderSubtle),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(str.workforceEcology, style = MaterialTheme.typography.labelMedium, color = accent)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Auto-Governor", fontSize = 12.sp, color = OrionColors.TextSecondary)
                            Switch(
                                checked = planet.autoGovernor,
                                onCheckedChange = { onToggleAutoGovernor(planet.id) },
                                enabled = actionsEnabled
                            )
                        }
                    }
                    AllocationSliderRow("Agriculture / Habitation", planet.foodAlloc, OrionColors.EmeraldSuccess) { v ->
                        onUpdateSliders(planet.id, v, planet.prodAlloc, planet.researchAlloc)
                    }
                    AllocationSliderRow("Industry / Alloys", planet.prodAlloc, OrionColors.AmberGold) { v ->
                        onUpdateSliders(planet.id, planet.foodAlloc, v, planet.researchAlloc)
                    }
                    AllocationSliderRow("Science Labs", planet.researchAlloc, accent) { v ->
                        onUpdateSliders(planet.id, planet.foodAlloc, planet.prodAlloc, v)
                    }

                    if (planet.type != PlanetType.GAIA && playerEmpire.researchedTechs.contains("planet_3")) {
                        OutlinedButton(
                            onClick = { onQueueTerraform(planet.id) },
                            enabled = actionsEnabled,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                            border = BorderStroke(1.dp, OrionColors.EmeraldSuccess)
                        ) {
                            Icon(Icons.Default.Public, contentDescription = null, tint = OrionColors.EmeraldSuccess)
                            Spacer(Modifier.width(6.dp))
                            Text("Terraform Biosphere (220 PROD)", color = OrionColors.EmeraldSuccess)
                        }
                    }
                }
            }
        }

        // Active Construction Progress & Queue
        item {
            Surface(
                color = OrionColors.PanelSlate,
                border = BorderStroke(1.dp, OrionColors.BorderSubtle),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("${str.constructionQueue} (${planet.buildQueue.size}/5)", style = MaterialTheme.typography.labelMedium, color = OrionColors.AmberGold)
                        val cur = planet.currentBuild
                        if (cur != null) {
                            val rushCost = ((cur.cost - cur.progress).coerceAtLeast(1)) * 2
                            OutlinedButton(
                                onClick = { onRushBuyBuild(planet.id) },
                                enabled = actionsEnabled && playerEmpire.bc >= rushCost && cur.progress < cur.cost,
                                modifier = Modifier.heightIn(min = 38.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(Icons.Default.Bolt, contentDescription = null, tint = OrionColors.AmberGold, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Rush ($rushCost BC)", fontSize = 11.sp, color = OrionColors.AmberGold)
                            }
                        }
                    }
                    val cur = planet.currentBuild
                    if (cur != null) {
                        val frac = (cur.progress.toFloat() / cur.cost.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${cur.type.name}: ${cur.itemId}", fontWeight = FontWeight.SemiBold)
                            Text("${cur.progress} / ${cur.cost} PROD", style = MonoNumericStyle, color = OrionColors.AmberGold)
                        }
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                            color = OrionColors.AmberGold,
                            trackColor = OrionColors.SurfaceElevated
                        )
                        if (planet.buildQueue.isNotEmpty()) {
                            Text(
                                text = "Next: " + planet.buildQueue.joinToString(" -> ") { it.itemId },
                                style = MaterialTheme.typography.labelMedium,
                                color = OrionColors.TextSecondary
                            )
                        }
                    } else {
                        Text("Orbital slipways idle. Enqueue buildings or starships below.", color = OrionColors.TextSecondary)
                    }
                }
            }
        }

        // Catalog Category Switcher
        item {
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val tabs = listOf("Buildings (12)", "Hulls (8)", "Designs (${playerEmpire.customDesigns.size})", "Megastructures")
                tabs.forEachIndexed { idx, label ->
                    val selected = buildCategoryTab == idx
                    OutlinedButton(
                        onClick = { buildCategoryTab = idx },
                        modifier = Modifier.heightIn(min = 46.dp),
                        border = BorderStroke(1.dp, if (selected) accent else OrionColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = if (selected) accent.copy(alpha = 0.16f) else Color.Transparent),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Text(label, fontSize = 11.sp, maxLines = 1, color = if (selected) accent else OrionColors.TextSecondary)
                    }
                }
            }
        }

        when (buildCategoryTab) {
            0 -> {
                val buildings = BuildingType.entries.mapNotNull { GameData.BUILDINGS[it] }
                items(buildings, key = { it.id.name }) { building ->
                    val isBuilt = planet.buildings.contains(building.id)
                    val reqTech = building.requiredTechId
                    val techOk = reqTech == null || playerEmpire.researchedTechs.contains(reqTech)
                    Surface(
                        color = OrionColors.PanelSlate,
                        border = BorderStroke(1.dp, if (isBuilt) OrionColors.EmeraldSuccess.copy(alpha = 0.5f) else OrionColors.BorderSubtle),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(building.name, fontWeight = FontWeight.SemiBold, color = OrionColors.TextPrimary)
                                Text(building.description, style = MaterialTheme.typography.bodyMedium, fontSize = 12.sp, color = OrionColors.TextSecondary)
                                Text("Cost: ${building.cost} PROD • Upkeep: ${building.maintenance} BC", style = MonoNumericStyle.copy(fontSize = 11.sp), color = OrionColors.AmberGold)
                            }
                            if (isBuilt) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = "Built", tint = OrionColors.EmeraldSuccess)
                                    Spacer(Modifier.width(4.dp))
                                    Text(str.built, style = MaterialTheme.typography.labelMedium, color = OrionColors.EmeraldSuccess)
                                }
                            } else {
                                Button(
                                    onClick = { onQueueBuilding(planet.id, building.id) },
                                    enabled = actionsEnabled && techOk,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(if (techOk) "Queue" else "Locked")
                                }
                            }
                        }
                    }
                }
            }
            1 -> {
                val hulls = HullSize.entries.mapNotNull { GameData.SHIP_HULLS[it] }
                items(hulls, key = { it.id.name }) { hull ->
                    val reqTech = hull.requiredTechId
                    val techOk = reqTech == null || playerEmpire.researchedTechs.contains(reqTech)
                    Surface(
                        color = OrionColors.PanelSlate,
                        border = BorderStroke(1.dp, OrionColors.BorderSubtle),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(hull.name, fontWeight = FontWeight.SemiBold, color = OrionColors.TextPrimary)
                                Text(
                                    "Cost: ${hull.cost} PROD • Alloys: ${hull.alloyCost} • HP ${hull.hp} • Upkeep ${hull.upkeepBc} BC",
                                    style = MonoNumericStyle.copy(fontSize = 11.sp),
                                    color = accent
                                )
                            }
                            Button(
                                onClick = { onQueueShip(planet.id, hull.id) },
                                enabled = actionsEnabled && techOk,
                                modifier = Modifier.heightIn(min = 48.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = OrionColors.AmberGold, contentColor = Color(0xFF1A1000))
                            ) {
                                Text(if (techOk) "Build" else "Locked")
                            }
                        }
                    }
                }
            }
            2 -> {
                if (playerEmpire.customDesigns.isEmpty()) {
                    item {
                        Text("Design custom warships in the Shipyard tab to build them here.", color = OrionColors.TextSecondary, modifier = Modifier.padding(8.dp))
                    }
                } else {
                    items(playerEmpire.customDesigns, key = { it.id }) { bp ->
                        Surface(
                            color = OrionColors.PanelSlate,
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                    Text(bp.name, fontWeight = FontWeight.Bold, color = OrionColors.TextPrimary)
                                    Text("${bp.hull.name} • ATK ${bp.attack} / DEF ${bp.defense} / HP ${bp.hp} • ${bp.special.name}", style = MonoNumericStyle.copy(fontSize = 11.sp), color = accent)
                                }
                                Button(
                                    onClick = { onQueueCustomShip(planet.id, bp) },
                                    enabled = actionsEnabled,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.RocketLaunch, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Build")
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                val existingMega = system?.megastructure
                if (existingMega != null) {
                    item {
                        Surface(
                            color = OrionColors.SurfaceElevated,
                            border = BorderStroke(1.dp, OrionColors.EmeraldSuccess),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                                Text("SYSTEM MEGASTRUCTURE: ${existingMega.name}", fontWeight = FontWeight.Bold, color = OrionColors.EmeraldSuccess)
                                Text(existingMega.bonus, style = MonoNumericStyle.copy(fontSize = 12.sp), color = OrionColors.AmberGold)
                            }
                        }
                    }
                }
                val techOk = playerEmpire.researchedTechs.contains("mega_1")
                items(MegastructureType.entries, key = { it.name }) { mType ->
                    Surface(
                        color = OrionColors.PanelSlate,
                        border = BorderStroke(1.dp, OrionColors.IndigoAccent.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(mType.displayName, fontWeight = FontWeight.Bold, color = OrionColors.TextPrimary)
                                Text(mType.bonusDesc, fontSize = 12.sp, color = OrionColors.EmeraldSuccess)
                                Text("Cost: ${mType.cost} PROD • Requires Megastructure Engineering", style = MonoNumericStyle.copy(fontSize = 11.sp), color = OrionColors.AmberGold)
                            }
                            Button(
                                onClick = { onQueueMegastructure(planet.id, mType) },
                                enabled = actionsEnabled && techOk && existingMega == null,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (!techOk) "Tech" else if (existingMega != null) "Built" else "Forge")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AllocationSliderRow(label: String, value: Int, accent: Color, onChange: (Int) -> Unit) {
    val interaction = LocalBoardInteraction.current
    val online = interaction?.online == true
    var input by remember(value, online) { mutableFloatStateOf(value.toFloat()) }
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 13.sp, color = OrionColors.TextPrimary)
            Text("${if (online) input.roundToInt() else value}%", style = MonoNumericStyle, color = accent)
        }
        Slider(
            value = if (online) input else value.toFloat(),
            onValueChange = { updated ->
                if (online) input = updated else onChange(updated.roundToInt())
            },
            onValueChangeFinished = { if (online) onChange(input.roundToInt()) },
            enabled = interaction?.canOrder != false,
            valueRange = 0f..100f,
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = OrionColors.SurfaceElevated)
        )
    }
}

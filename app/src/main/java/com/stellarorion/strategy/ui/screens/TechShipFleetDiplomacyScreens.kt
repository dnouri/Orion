package com.stellarorion.strategy.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Handshake
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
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
import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.ui.LocalAppStrings
import com.stellarorion.strategy.ui.LocalBoardInteraction
import com.stellarorion.strategy.ui.theme.LocalHudAccent
import com.stellarorion.strategy.ui.theme.MonoNumericStyle
import com.stellarorion.strategy.ui.theme.OrionColors
import kotlin.math.roundToInt

@Composable
fun TechTreeScreen(
    gameState: GameState,
    onSelectResearch: (String) -> Unit,
    onSetResearchDirective: (ResearchDirective) -> Unit
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    val actionsEnabled = LocalBoardInteraction.current?.canOrder != false
    val player = gameState.empires.firstOrNull { it.id == gameState.playerEmpireId } ?: return
    var selectedCategory by remember { mutableStateOf<TechCategory?>(null) }

    val techs = remember(selectedCategory) {
        if (selectedCategory == null) GameData.TECHNOLOGIES
        else GameData.TECHNOLOGIES.filter { it.category == selectedCategory }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val activeTech = GameData.TECHNOLOGIES.firstOrNull { it.id == player.currentTechId }
        Surface(
            color = OrionColors.PanelSlate,
            border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = buildString {
                            append("ACTIVE RESEARCH PROJECT")
                            if (player.bonuses.creativeResearch) append(" [CREATIVE]")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = accent
                    )
                    Text(
                        text = "${player.researchedTechs.size} / ${GameData.TECHNOLOGIES.size} COMPLETED",
                        style = MonoNumericStyle.copy(fontSize = 11.sp),
                        color = OrionColors.EmeraldSuccess
                    )
                }
                if (gameState.settings.researchMode == ResearchMode.MOO2_EXCLUSIVE && !player.bonuses.creativeResearch) {
                    Text(
                        text = "MoO2 Exclusive Rules: Completing one branch in a Tier pair locks its rival tech.",
                        style = MaterialTheme.typography.labelMedium,
                        fontSize = 11.sp,
                        color = OrionColors.AmberGold
                    )
                }
                if (activeTech != null) {
                    val curProg = player.techProgress[activeTech.id] ?: 0
                    val frac = (curProg.toFloat() / activeTech.cost.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(activeTech.name, fontWeight = FontWeight.Bold)
                        Text("$curProg / ${activeTech.cost} RP", style = MonoNumericStyle, color = accent)
                    }
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                        color = accent,
                        trackColor = OrionColors.SurfaceElevated
                    )
                } else {
                    Text("No active research selected. Pick a discipline below.", color = OrionColors.TextSecondary)
                }

                Text("RESEARCH DIRECTIVE", style = MaterialTheme.typography.labelMedium, fontSize = 10.sp, color = OrionColors.AmberGold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ResearchDirective.entries.forEach { dir ->
                        val active = player.researchDirective == dir
                        OutlinedButton(
                            onClick = { onSetResearchDirective(dir) },
                            enabled = actionsEnabled,
                            modifier = Modifier.heightIn(min = 38.dp),
                            border = BorderStroke(1.dp, if (active) OrionColors.AmberGold else OrionColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (active) OrionColors.AmberGold.copy(alpha = 0.16f) else Color.Transparent
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) {
                            Text(dir.displayName, fontSize = 11.sp, color = if (active) OrionColors.AmberGold else OrionColors.TextSecondary)
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterTabButton("All (${GameData.TECHNOLOGIES.size})", selectedCategory == null) { selectedCategory = null }
            TechCategory.entries.forEach { cat ->
                FilterTabButton(cat.displayName, selectedCategory == cat) { selectedCategory = cat }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            items(techs, key = { it.id }) { tech ->
                val researched = player.researchedTechs.contains(tech.id)
                val lockedOut = player.lockedTechIds.contains(tech.id)
                val active = player.currentTechId == tech.id
                val unlocked = tech.prereqs.all { player.researchedTechs.contains(it) }
                val progress = player.techProgress[tech.id] ?: 0

                Surface(
                    color = OrionColors.PanelSlate,
                    border = BorderStroke(
                        1.dp,
                        when {
                            researched -> OrionColors.EmeraldSuccess.copy(alpha = 0.55f)
                            lockedOut -> OrionColors.CrimsonDanger.copy(alpha = 0.45f)
                            active -> accent
                            else -> OrionColors.BorderSubtle
                        }
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("[T${tech.tier}] ${tech.name}", fontWeight = FontWeight.Bold, color = if (lockedOut) OrionColors.TextSecondary else OrionColors.TextPrimary)
                            Text(
                                text = tech.category.displayName + (tech.exclusiveGroup?.let { " • Pair: $it" } ?: ""),
                                style = MaterialTheme.typography.labelMedium,
                                color = OrionColors.AmberGold
                            )
                            Text(tech.description, style = MaterialTheme.typography.bodyMedium, fontSize = 12.sp, color = OrionColors.TextSecondary)
                            Text("Cost: ${tech.cost} RP  •  Progress: $progress RP", style = MonoNumericStyle.copy(fontSize = 11.sp), color = accent)
                        }

                        when {
                            researched -> Icon(Icons.Default.CheckCircle, contentDescription = "Researched", tint = OrionColors.EmeraldSuccess)
                            lockedOut -> Text("LOCKED (MoO2)", style = MaterialTheme.typography.labelMedium, color = OrionColors.CrimsonDanger)
                            active -> Text("RESEARCHING", style = MaterialTheme.typography.labelMedium, color = accent)
                            !unlocked -> Text("LOCKED", style = MaterialTheme.typography.labelMedium, color = OrionColors.TextSecondary)
                            else -> Button(
                                onClick = { onSelectResearch(tech.id) },
                                enabled = actionsEnabled,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Select")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterTabButton(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val accent = LocalHudAccent.current
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 44.dp),
        border = BorderStroke(1.dp, if (selected) accent else OrionColors.BorderSubtle),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = if (selected) accent.copy(alpha = 0.16f) else OrionColors.PanelSlate),
        contentPadding = PaddingValues(horizontal = 12.dp)
    ) {
        Text(label, fontSize = 12.sp, color = if (selected) accent else OrionColors.TextSecondary)
    }
}

@Composable
fun ShipDesignerScreen(
    gameState: GameState,
    onSaveDesign: (String, HullSize, List<String>, Int, Int, Int, Int) -> Unit
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    val actionsEnabled = LocalBoardInteraction.current?.canOrder != false
    val player = gameState.empires.firstOrNull { it.id == gameState.playerEmpireId } ?: return
    var selectedHullSize by remember { mutableStateOf(HullSize.DESTROYER) }
    var designName by remember { mutableStateOf("Valkyrie Mk-II") }
    var equippedIds by remember { mutableStateOf(listOf("engine_nuclear", "armor_titanium", "weapon_laser")) }

    val hull = GameData.SHIP_HULLS.getValue(selectedHullSize)
    val equippedComponents = equippedIds.mapNotNull { id -> GameData.SHIP_COMPONENTS.firstOrNull { it.id == id } }
    val usedSpace = equippedComponents.sumOf { it.space }
    val attack = equippedComponents.filter { it.type == ComponentType.WEAPON }.sumOf { it.power } +
        equippedComponents.filter { it.type == ComponentType.COMPUTER }.sumOf { it.power / 2 }
    val defense = equippedComponents.filter { it.type == ComponentType.SHIELD || it.type == ComponentType.ARMOR }.sumOf { it.power }
    val totalHp = hull.hp + equippedComponents.filter { it.type == ComponentType.ARMOR }.sumOf { it.power }
    val totalCost = hull.cost + equippedComponents.sumOf { it.cost }
    val specialEquipped = equippedComponents.firstOrNull { it.special != SpecialModule.NONE }?.special ?: SpecialModule.NONE

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 18.dp)
    ) {
        item {
            Surface(color = OrionColors.PanelSlate, border = BorderStroke(1.dp, OrionColors.BorderSubtle), shape = RoundedCornerShape(12.dp)) {
                Box(modifier = Modifier.fillMaxWidth().height(132.dp)) {
                    Image(
                        painter = painterResource(id = R.drawable.warship_dreadnought),
                        contentDescription = "Imperial Shipyard",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().alpha(0.52f)
                    )
                    Box(
                        modifier = Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(OrionColors.SpaceBlack.copy(alpha = 0.92f), Color.Transparent)))
                    )
                    Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text(str.shipyardDesigner, style = MaterialTheme.typography.labelMedium, color = accent)
                            Text(hull.name, style = MaterialTheme.typography.headlineMedium)
                        }
                        Text(
                            text = "ATK $attack • DEF $defense • HP $totalHp • SPC $usedSpace/${hull.space} • ${specialEquipped.name}",
                            style = MonoNumericStyle.copy(fontSize = 11.sp),
                            color = if (usedSpace > hull.space) OrionColors.CrimsonDanger else OrionColors.AmberGold
                        )
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HullSize.entries.forEach { size ->
                    val h = GameData.SHIP_HULLS.getValue(size)
                    FilterTabButton(h.name, selectedHullSize == size) { selectedHullSize = size }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = designName,
                    onValueChange = { designName = it },
                    label = { Text("Class Blueprint Name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { onSaveDesign(designName, selectedHullSize, equippedIds, attack, defense, totalHp, totalCost) },
                    enabled = actionsEnabled && usedSpace <= hull.space && equippedIds.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 54.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF021017))
                ) {
                    Icon(Icons.Default.Save, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Save", fontWeight = FontWeight.Bold)
                }
            }
        }

        item {
            Surface(color = OrionColors.PanelSlate, border = BorderStroke(1.dp, OrionColors.BorderSubtle), shape = RoundedCornerShape(10.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${str.equippedModules} (${equippedComponents.size} / ${hull.defaultSlots})", style = MaterialTheme.typography.labelMedium, color = OrionColors.AmberGold)
                    if (equippedComponents.isEmpty()) {
                        Text("No components installed.", color = OrionColors.TextSecondary)
                    } else {
                        equippedComponents.forEachIndexed { idx, comp ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("${comp.name} (${comp.type.name}, Space ${comp.space})")
                                IconButton(
                                    onClick = { equippedIds = equippedIds.toMutableList().also { it.removeAt(idx) } },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Remove", tint = OrionColors.CrimsonDanger)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Text(str.shipSystems, style = MaterialTheme.typography.labelMedium, color = accent)
        }
        items(GameData.SHIP_COMPONENTS, key = { it.id }) { comp ->
            val fitsSpace = usedSpace + comp.space <= hull.space
            val fitsSlots = equippedIds.size < hull.defaultSlots
            val reqTech = comp.requiredTechId
            val techOk = reqTech == null || player.researchedTechs.contains(reqTech)
            Surface(color = OrionColors.PanelSlate, border = BorderStroke(1.dp, OrionColors.BorderSubtle), shape = RoundedCornerShape(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(comp.name, fontWeight = FontWeight.SemiBold, color = if (techOk) OrionColors.TextPrimary else OrionColors.TextSecondary)
                        Text(
                            "${comp.type.name} • Pwr ${comp.power} • Spc ${comp.space} • ${comp.cost} BC${if (comp.special != SpecialModule.NONE) " • ${comp.special.name}" else ""}",
                            style = MonoNumericStyle.copy(fontSize = 11.sp),
                            color = OrionColors.TextSecondary
                        )
                    }
                    Button(
                        onClick = { equippedIds = equippedIds + comp.id },
                        enabled = techOk && fitsSpace && fitsSlots,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (techOk) "Mount" else "Tech")
                    }
                }
            }
        }

        if (player.customDesigns.isNotEmpty()) {
            item {
                Text("${str.savedBlueprints} (${player.customDesigns.size})", style = MaterialTheme.typography.labelMedium, color = OrionColors.EmeraldSuccess)
            }
            items(player.customDesigns, key = { it.id }) { bp ->
                Surface(color = OrionColors.SurfaceElevated, border = BorderStroke(1.dp, OrionColors.EmeraldSuccess.copy(alpha = 0.4f)), shape = RoundedCornerShape(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(bp.name, fontWeight = FontWeight.Bold)
                            Text("${bp.hull.name} • ATK ${bp.attack} / DEF ${bp.defense} / HP ${bp.hp} • ${bp.special.name}", style = MonoNumericStyle.copy(fontSize = 11.sp), color = OrionColors.TextSecondary)
                        }
                        Text("${bp.cost} BC", style = MonoNumericStyle, color = OrionColors.AmberGold)
                    }
                }
            }
        }
    }
}

@Composable
fun FleetScreen(
    gameState: GameState,
    onJumpToSystemOnStarmap: (String) -> Unit,
    onSetFleetFormation: (String, BattleFormation) -> Unit,
    onToggleAutoExplore: (String) -> Unit,
    onMergeSystemFleets: (String) -> Unit
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    val actionsEnabled = LocalBoardInteraction.current?.canOrder != false
    val player = gameState.empires.firstOrNull { it.id == gameState.playerEmpireId }
    val playerFleets = remember(gameState.fleets, gameState.playerEmpireId) {
        gameState.fleets.filter { it.empireId == gameState.playerEmpireId }
    }
    val mergeableSystems = remember(playerFleets) {
        playerFleets.filter { it.targetSystemId == null }
            .groupBy { it.originSystemId }
            .filter { it.value.size > 1 }
            .keys.toList()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item {
            Text("${str.activeArmadas} (${playerFleets.size})", style = MaterialTheme.typography.labelMedium, color = accent)
        }
        if (mergeableSystems.isNotEmpty()) {
            item {
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    mergeableSystems.forEach { sysId ->
                        val sysName = gameState.systems.firstOrNull { it.id == sysId }?.name ?: sysId
                        Button(
                            onClick = { onMergeSystemFleets(sysId) },
                            enabled = actionsEnabled,
                            modifier = Modifier.heightIn(min = 44.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = OrionColors.AmberGold, contentColor = Color(0xFF1A1000))
                        ) {
                            Icon(Icons.Default.MergeType, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Merge Fleets @ $sysName", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        items(playerFleets, key = { it.id }) { fleet ->
            val originName = gameState.systems.firstOrNull { it.id == fleet.originSystemId }?.name ?: fleet.originSystemId
            val targetName = gameState.systems.firstOrNull { it.id == fleet.targetSystemId }?.name
            val admiral = player?.leaders?.firstOrNull { it.id == fleet.admiralId }
            Surface(color = OrionColors.PanelSlate, border = BorderStroke(1.dp, OrionColors.BorderSubtle), shape = RoundedCornerShape(10.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Task Force ${fleet.id.takeLast(4).uppercase()}", fontWeight = FontWeight.Bold, color = accent)
                            if (admiral != null) {
                                Text("${admiral.name} (Lv.${admiral.level})", style = MaterialTheme.typography.labelMedium, color = OrionColors.EmeraldSuccess)
                            }
                            Text(
                                text = if (targetName != null) "En route: $originName -> $targetName (${fleet.progress}%)" else "Orbiting $originName Sector",
                                style = MaterialTheme.typography.bodyMedium,
                                color = OrionColors.TextSecondary
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { onToggleAutoExplore(fleet.id) },
                                enabled = actionsEnabled,
                                modifier = Modifier.heightIn(min = 48.dp),
                                border = BorderStroke(1.dp, if (fleet.autoExplore) OrionColors.EmeraldSuccess else OrionColors.BorderSubtle),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(16.dp), tint = if (fleet.autoExplore) OrionColors.EmeraldSuccess else OrionColors.TextSecondary)
                                Spacer(Modifier.width(4.dp))
                                Text(if (fleet.autoExplore) "Auto" else "Scout", fontSize = 11.sp, color = if (fleet.autoExplore) OrionColors.EmeraldSuccess else OrionColors.TextSecondary)
                            }
                            OutlinedButton(onClick = { onJumpToSystemOnStarmap(fleet.targetSystemId ?: fleet.originSystemId) }, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                                Icon(Icons.Default.RocketLaunch, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Map", fontSize = 11.sp)
                            }
                        }
                    }
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        fleet.ships.forEach { s ->
                            Surface(color = OrionColors.SurfaceElevated, border = BorderStroke(1.dp, OrionColors.BorderSubtle), shape = RoundedCornerShape(6.dp)) {
                                Text(
                                    text = "${s.count}x ${GameData.shipDisplayName(s.designId, player?.customDesigns ?: emptyList()).uppercase()}${if (s.vetLevel > 0) " ★${s.vetLevel}" else ""}",
                                    style = MonoNumericStyle.copy(fontSize = 11.sp),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    color = OrionColors.AmberGold
                                )
                            }
                        }
                    }
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        BattleFormation.entries.forEach { form ->
                            val active = fleet.formation == form
                            FilterTabButton(form.displayName, active, enabled = actionsEnabled) { onSetFleetFormation(fleet.id, form) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DiplomacyScreen(
    gameState: GameState,
    onDeclareWar: (String) -> Unit,
    onProposePeace: (String) -> Unit,
    onFormAlliance: (String) -> Unit,
    onSignNonAggressionPact: (String) -> Unit,
    onSignTradeTreaty: (String) -> Unit,
    onProposeResearchPact: (String) -> Unit,
    onBreakTreaty: (String) -> Unit,
    onExecuteEspionage: (String, EspionageMission) -> Unit,
    onVoteSenate: (Boolean) -> Unit,
    onTradeMarket: (String, Boolean) -> Unit,
    onSetTaxRate: (Int) -> Unit,
    onSetGovernment: (GovernmentType) -> Unit,
    onTogglePolicy: (PolicyEdict) -> Unit,
    onHireLeader: (String) -> Unit
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    val interaction = LocalBoardInteraction.current
    val player = gameState.empires.firstOrNull { it.id == gameState.playerEmpireId } ?: return
    val rivals = gameState.empires.filter { it.id != player.id }
    val online = interaction?.online == true
    val actionsEnabled = interaction?.canOrder != false
    val voteWeight = if (online) null else GameEngine.senateVoteWeight(player, gameState.systems, gameState.senate.presidentEmpireId)
    val voteWeightLabel = voteWeight?.toString() ?: "unknown"
    val config = LocalConfiguration.current
    val isWide = config.screenWidthDp >= 720

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 18.dp)
    ) {
        // Galactic Senate Banner
        item {
            Surface(
                color = OrionColors.PanelSlate,
                border = BorderStroke(1.dp, OrionColors.IndigoAccent.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Gavel, contentDescription = null, tint = OrionColors.IndigoAccent)
                        Text(str.galacticSenate, style = MaterialTheme.typography.labelMedium, color = OrionColors.IndigoAccent)
                    }
                    val res = gameState.senate.activeResolution
                    val presidentName = gameState.empires.firstOrNull { it.id == gameState.senate.presidentEmpireId }?.name
                    if (presidentName != null) {
                        Text(
                            "${str.senatePresident}: $presidentName • ${str.yourVoteWeight}: $voteWeightLabel",
                            fontSize = 12.sp,
                            color = OrionColors.TextSecondary
                        )
                    }
                    if (res != null) {
                        Text(res.title, fontWeight = FontWeight.Bold, color = OrionColors.TextPrimary)
                        Text(res.description, fontSize = 12.sp, color = OrionColors.TextSecondary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onVoteSenate(true) },
                                enabled = actionsEnabled,
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = OrionColors.EmeraldSuccess, contentColor = Color(0xFF02160E))
                            ) {
                                Text("${str.voteAye} (w+$voteWeightLabel)", fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                            Button(
                                onClick = { onVoteSenate(false) },
                                enabled = actionsEnabled,
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = OrionColors.CrimsonDanger, contentColor = Color.White)
                            ) {
                                Text("${str.voteNay} (w+$voteWeightLabel)", fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        }
                    } else {
                        Text(
                            "Next Senate Resolution on Turn ${gameState.senate.nextSessionTurn}. Enacted Laws: ${gameState.senate.enactedLaws.size}",
                            fontSize = 12.sp,
                            color = OrionColors.TextSecondary
                        )
                    }
                }
            }
        }

        // Imperial Treasury Tax & Galactic Market
        item {
            Surface(
                color = OrionColors.PanelSlate,
                border = BorderStroke(1.dp, OrionColors.AmberGold.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(str.treasuryMarket, style = MaterialTheme.typography.labelMedium, color = OrionColors.AmberGold)
                    Text(
                        "Alloys: ${player.alloys}  •  Neutronium: ${player.neutronium}  •  Xenon: ${player.xenon}  •  Antimatter: ${player.antimatter}",
                        style = MonoNumericStyle.copy(fontSize = 11.sp),
                        color = accent
                    )
                    var taxInput by remember(player.taxRate, online) { mutableFloatStateOf(player.taxRate.toFloat()) }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Imperial Tax Rate: ${if (online) taxInput.roundToInt() else player.taxRate}%", fontSize = 13.sp)
                        Text("Espionage Pool: ${player.espionagePoints} EP", style = MonoNumericStyle, color = OrionColors.IndigoAccent)
                    }
                    Slider(
                        value = if (online) taxInput else player.taxRate.toFloat(),
                        onValueChange = { value ->
                            if (online) taxInput = value else onSetTaxRate(value.roundToInt())
                        },
                        onValueChangeFinished = { if (online) onSetTaxRate(taxInput.roundToInt()) },
                        enabled = actionsEnabled,
                        valueRange = 0f..50f
                    )
                    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("alloys" to "Alloys (80 BC)", "neutronium" to "Neutr. (120 BC)", "xenon" to "Xenon (120 BC)", "antimatter" to "AntiM (160 BC)").forEach { (key, label) ->
                            OutlinedButton(
                                onClick = { onTradeMarket(key, true) },
                                enabled = actionsEnabled,
                                modifier = Modifier.heightIn(min = 42.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text("Buy $label", fontSize = 11.sp, color = OrionColors.EmeraldSuccess)
                            }
                            OutlinedButton(
                                onClick = { onTradeMarket(key, false) },
                                enabled = actionsEnabled,
                                modifier = Modifier.heightIn(min = 42.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text("Sell $key", fontSize = 11.sp, color = OrionColors.AmberGold)
                            }
                        }
                    }
                }
            }
        }

        // Imperial Government & Policy Edicts
        item {
            Surface(
                color = OrionColors.PanelSlate,
                border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("IMPERIAL GOVERNMENT & EDICTS (SCORE: ${player.empireScore})", style = MaterialTheme.typography.labelMedium, color = accent)
                    Text("${player.government.displayName}: ${player.government.desc}", fontSize = 12.sp, color = OrionColors.EmeraldSuccess)
                    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GovernmentType.entries.forEach { gov ->
                            FilterTabButton(gov.name.replace("_", " "), player.government == gov, enabled = actionsEnabled) { onSetGovernment(gov) }
                        }
                    }
                    Text("ACTIVE POLICY EDICTS (${player.activePolicies.size}/3)", style = MaterialTheme.typography.labelMedium, fontSize = 10.sp, color = OrionColors.AmberGold)
                    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PolicyEdict.entries.forEach { edict ->
                            val active = player.activePolicies.contains(edict)
                            OutlinedButton(
                                onClick = { onTogglePolicy(edict) },
                                enabled = actionsEnabled,
                                modifier = Modifier.heightIn(min = 42.dp),
                                border = BorderStroke(1.dp, if (active) OrionColors.EmeraldSuccess else OrionColors.BorderSubtle),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (active) OrionColors.EmeraldSuccess.copy(alpha = 0.16f) else Color.Transparent
                                ),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Text("${edict.title} (-${edict.upkeepBc} BC)", fontSize = 11.sp, color = if (active) OrionColors.EmeraldSuccess else OrionColors.TextSecondary)
                            }
                        }
                    }
                }
            }
        }

        // Council & Hireable Leaders
        item {
            Surface(
                color = OrionColors.PanelSlate,
                border = BorderStroke(1.dp, OrionColors.AmberGold.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("IMPERIAL COUNCIL & HEROES (${player.leaders.size} ACTIVE)", style = MaterialTheme.typography.labelMedium, color = OrionColors.AmberGold)
                    player.leaders.forEach { ldr ->
                        Surface(color = OrionColors.SurfaceElevated, shape = RoundedCornerShape(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${ldr.name} (${ldr.role.displayName} Lv.${ldr.level})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = OrionColors.EmeraldSuccess)
                                    Text("${ldr.bonusDesc} • XP ${ldr.xp}", fontSize = 11.sp, color = OrionColors.TextSecondary)
                                }
                            }
                        }
                    }
                    if (player.availableLeaders.isNotEmpty()) {
                        Text("AVAILABLE RECRUITS", style = MaterialTheme.typography.labelMedium, fontSize = 10.sp, color = accent)
                        player.availableLeaders.take(3).forEach { cand ->
                            Surface(color = OrionColors.SpaceBlack, border = BorderStroke(1.dp, OrionColors.BorderSubtle), shape = RoundedCornerShape(8.dp)) {
                                Row(modifier = Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text("${cand.name} (${cand.role.displayName})", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                        Text(cand.bonusDesc, fontSize = 11.sp, color = OrionColors.TextSecondary)
                                    }
                                    Button(
                                        onClick = { onHireLeader(cand.id) },
                                        enabled = actionsEnabled && player.bc >= cand.hireCostBc,
                                        modifier = Modifier.heightIn(min = 44.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp)
                                    ) {
                                        Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("${cand.hireCostBc} BC", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Text("RIVAL EMPIRES & COVERT OPS", style = MaterialTheme.typography.labelMedium, color = accent)
        }

        items(rivals, key = { it.id }) { rival ->
            val empColor = Color(rival.colorHex)
            val status = player.status[rival.id] ?: DiplomaticStatus.PEACE
            val relation = player.relations[rival.id] ?: 0
            val hasTrade = player.tradeRoutes.any { it.partnerEmpireId == rival.id }
            val systemsCount = gameState.systems.count { s -> s.planets.any { it.owner == rival.id } }
            val systemsLabel = if (online) "System count unavailable" else "$systemsCount Systems"

            Surface(
                color = OrionColors.PanelSlate,
                border = BorderStroke(1.dp, empColor.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rival.name, style = MaterialTheme.typography.titleMedium, color = empColor)
                            Text("${rival.category.displayName} • Leader: ${rival.leader} • $systemsLabel", style = MaterialTheme.typography.bodyMedium, fontSize = 12.sp, color = OrionColors.TextSecondary)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(status.name, style = MaterialTheme.typography.labelMedium, color = if (status == DiplomaticStatus.WAR) OrionColors.CrimsonDanger else OrionColors.EmeraldSuccess)
                            Text("Rel: $relation", style = MonoNumericStyle.copy(fontSize = 12.sp), color = OrionColors.TextPrimary)
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (status == DiplomaticStatus.WAR) {
                            Button(
                                onClick = { onProposePeace(rival.id) },
                                enabled = actionsEnabled,
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = OrionColors.EmeraldSuccess, contentColor = Color(0xFF02160E))
                            ) {
                                Icon(Icons.Default.Handshake, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Peace", maxLines = 1)
                            }
                        } else {
                            Button(
                                onClick = { onDeclareWar(rival.id) },
                                enabled = actionsEnabled,
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = OrionColors.CrimsonDanger, contentColor = Color.White)
                            ) {
                                Icon(Icons.Default.Warning, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("War", maxLines = 1)
                            }
                        }

                        if (status != DiplomaticStatus.ALLIANCE && status != DiplomaticStatus.WAR) {
                            OutlinedButton(
                                onClick = { onFormAlliance(rival.id) },
                                enabled = actionsEnabled,
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp)
                            ) {
                                Text("Alliance", fontSize = 12.sp, maxLines = 1)
                            }
                        }

                        if (status != DiplomaticStatus.ALLIANCE && status != DiplomaticStatus.WAR && status != DiplomaticStatus.NON_AGGRESSION) {
                            // A pact keeps the rival from declaring war while it holds.
                            OutlinedButton(
                                onClick = { onSignNonAggressionPact(rival.id) },
                                enabled = actionsEnabled,
                                modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                                border = BorderStroke(1.dp, OrionColors.IndigoAccent)
                            ) {
                                Text("Pact", fontSize = 12.sp, color = OrionColors.IndigoAccent, maxLines = 1)
                            }
                        }

                        OutlinedButton(
                            onClick = { onSignTradeTreaty(rival.id) },
                            enabled = actionsEnabled && !hasTrade && status != DiplomaticStatus.WAR,
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            border = BorderStroke(1.dp, OrionColors.AmberGold)
                        ) {
                            Text(
                                text = if (hasTrade) "Trade On" else "Trade (+35)",
                                color = if (hasTrade) OrionColors.EmeraldSuccess else OrionColors.AmberGold,
                                fontSize = if (isWide) 12.sp else 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Research pact & treaty betrayal row
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val hasResearch = player.researchPactPartners.contains(rival.id)
                        OutlinedButton(
                            onClick = { onProposeResearchPact(rival.id) },
                            enabled = actionsEnabled && !hasResearch && status != DiplomaticStatus.WAR,
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            border = BorderStroke(1.dp, OrionColors.EmeraldSuccess)
                        ) {
                            Text(
                                text = if (hasResearch) "RP +8% On" else str.researchPact,
                                color = if (hasResearch) OrionColors.EmeraldSuccess else OrionColors.EmeraldSuccess,
                                fontSize = if (isWide) 12.sp else 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = { onBreakTreaty(rival.id) },
                            enabled = actionsEnabled && (hasTrade || hasResearch || status == DiplomaticStatus.NON_AGGRESSION || status == DiplomaticStatus.ALLIANCE),
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            border = BorderStroke(1.dp, OrionColors.CrimsonDanger)
                        ) {
                            Text(str.breakTreaty, color = OrionColors.CrimsonDanger, fontSize = if (isWide) 12.sp else 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    // Covert Espionage Row
                    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EspionageMission.entries.forEach { mission ->
                            OutlinedButton(
                                onClick = { onExecuteEspionage(rival.id, mission) },
                                enabled = actionsEnabled && player.espionagePoints >= mission.costEp,
                                modifier = Modifier.heightIn(min = 38.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(14.dp), tint = OrionColors.IndigoAccent)
                                Spacer(Modifier.width(4.dp))
                                Text("${mission.title} (${mission.costEp} EP)", fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

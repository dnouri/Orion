package com.stellarorion.strategy.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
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
import com.stellarorion.strategy.ui.LocalAppStrings
import com.stellarorion.strategy.ui.components.NebulaShaderBackdrop
import com.stellarorion.strategy.ui.theme.LocalHudAccent
import com.stellarorion.strategy.ui.theme.MonoNumericStyle
import com.stellarorion.strategy.ui.theme.OrionColors
import com.stellarorion.strategy.ui.theme.portraitResForRace
import java.util.UUID
import kotlin.math.roundToInt

@Composable
fun TitleSetupScreen(
    savedCustomRaces: List<CustomRaceConfig>,
    mpConnected: Boolean = false,
    onSaveCustomRace: (CustomRaceConfig) -> Unit,
    onDeleteCustomRace: (String) -> Unit,
    onLaunchCampaign: (RaceId, GameSettings) -> Unit,
    launchEnabled: Boolean = true,
    onOpenSaveLoad: () -> Unit,
    onOpenMultiplayer: () -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    var selectedRace by remember { mutableStateOf(RaceId.TERRAN) }
    var selectedSubspeciesId by remember { mutableStateOf<String?>("terran_core") }
    var categoryFilter by remember { mutableStateOf<RaceCategory?>(null) }

    var customConfig by remember {
        mutableStateOf(
            CustomRaceConfig(
                id = "custom_${UUID.randomUUID().toString().take(5)}",
                name = "Nova Vanguard",
                adjective = "Vanguard",
                leader = "Archon Lyra"
            )
        )
    }

    var galaxySize by remember { mutableStateOf(GalaxySize.MEDIUM) }
    var galaxyShape by remember { mutableStateOf(GalaxyShape.SPIRAL) }
    var difficulty by remember { mutableStateOf(Difficulty.NORMAL) }
    var humanPlayers by remember { mutableIntStateOf(1) }
    var aiCount by remember { mutableIntStateOf(3) }
    var randomEvents by remember { mutableStateOf(true) }
    var enableFog by remember { mutableStateOf(true) }
    var enableCrisis by remember { mutableStateOf(true) }
    var researchMode by remember { mutableStateOf(ResearchMode.FULL_TREE) }

    val config = LocalConfiguration.current
    val isWide = config.screenWidthDp >= 720
    val scrollState = rememberScrollState()

    val effectiveTrait = remember(selectedRace, customConfig) {
        GameData.resolveEffectiveRaceTrait(selectedRace, customConfig)
    }

    val launchSettings = {
        onLaunchCampaign(
            selectedRace,
            GameSettings(
                galaxySize = galaxySize,
                galaxyShape = galaxyShape,
                difficulty = difficulty,
                aiCount = aiCount,
                humanPlayerCount = humanPlayers,
                randomEventsEnabled = randomEvents,
                enableFogOfWar = enableFog,
                enableCrisis = enableCrisis,
                researchMode = researchMode,
                subspeciesId = selectedSubspeciesId,
                customRace = if (selectedRace == RaceId.CUSTOM) customConfig else null
            )
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OrionColors.SpaceBlack)
    ) {
        Image(
            painter = painterResource(id = R.drawable.galactic_starmap_bg),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .alpha(0.32f)
        )
        NebulaShaderBackdrop(accentColor = accent)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            OrionColors.SpaceBlack.copy(alpha = 0.52f),
                            OrionColors.SpaceBlack.copy(alpha = 0.90f)
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "STELLAR ORION 4X",
                        style = MaterialTheme.typography.headlineMedium,
                        color = accent
                    )
                    Text(
                        text = "28 Civilizations • Cross-Platform LAN • AGSL Shaders",
                        style = MaterialTheme.typography.labelMedium,
                        color = OrionColors.TextSecondary
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onOpenMultiplayer,
                        border = BorderStroke(1.dp, if (mpConnected) OrionColors.EmeraldSuccess else OrionColors.AmberGold.copy(alpha = 0.7f)),
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Icon(Icons.Default.Hub, contentDescription = null, tint = if (mpConnected) OrionColors.EmeraldSuccess else OrionColors.AmberGold, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(if (mpConnected) "LAN On" else "LAN Coop", fontSize = 12.sp, color = if (mpConnected) OrionColors.EmeraldSuccess else OrionColors.TextPrimary)
                    }
                    OutlinedButton(
                        onClick = onOpenSaveLoad,
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(str.load, fontSize = 12.sp, color = OrionColors.TextPrimary)
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        border = BorderStroke(1.dp, OrionColors.BorderSubtle),
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = str.settings, tint = OrionColors.TextPrimary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(str.settings, fontSize = 12.sp, color = OrionColors.TextPrimary)
                    }
                }
            }

            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1.45f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        RaceSelectionSection(
                            selectedRace = selectedRace,
                            categoryFilter = categoryFilter,
                            onFilterChange = { categoryFilter = it },
                            onSelect = { r ->
                                selectedRace = r
                                selectedSubspeciesId = GameData.RACES[r]?.subspecies?.firstOrNull()?.id
                            }
                        )
                        if (selectedRace == RaceId.CUSTOM) {
                            CustomRaceBuilderPanel(
                                config = customConfig,
                                savedConfigs = savedCustomRaces,
                                onChange = { customConfig = it },
                                onSave = { onSaveCustomRace(customConfig) },
                                onLoadSaved = { customConfig = it },
                                onDeleteSaved = onDeleteCustomRace
                            )
                        } else {
                            SubspeciesSelectorPanel(
                                race = effectiveTrait,
                                selectedSubId = selectedSubspeciesId,
                                onSelectSub = { selectedSubspeciesId = it }
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CampaignConfigPanel(
                            selectedRace = effectiveTrait,
                            galaxySize = galaxySize,
                            onGalaxySizeChange = { galaxySize = it },
                            galaxyShape = galaxyShape,
                            onGalaxyShapeChange = { galaxyShape = it },
                            difficulty = difficulty,
                            onDifficultyChange = { difficulty = it },
                            humanPlayers = humanPlayers,
                            onHumanPlayersChange = { humanPlayers = it },
                            aiCount = aiCount,
                            onAiCountChange = { aiCount = it },
                            randomEvents = randomEvents,
                            onRandomEventsChange = { randomEvents = it },
                            enableFog = enableFog,
                            onEnableFogChange = { enableFog = it },
                            enableCrisis = enableCrisis,
                            onEnableCrisisChange = { enableCrisis = it },
                            researchMode = researchMode,
                            onResearchModeChange = { researchMode = it },
                            onLaunch = launchSettings,
                            launchEnabled = launchEnabled
                        )
                    }
                }
            } else {
                RaceSelectionSection(
                    selectedRace = selectedRace,
                    categoryFilter = categoryFilter,
                    onFilterChange = { categoryFilter = it },
                    onSelect = { r ->
                        selectedRace = r
                        selectedSubspeciesId = GameData.RACES[r]?.subspecies?.firstOrNull()?.id
                    }
                )
                if (selectedRace == RaceId.CUSTOM) {
                    CustomRaceBuilderPanel(
                        config = customConfig,
                        savedConfigs = savedCustomRaces,
                        onChange = { customConfig = it },
                        onSave = { onSaveCustomRace(customConfig) },
                        onLoadSaved = { customConfig = it },
                        onDeleteSaved = onDeleteCustomRace
                    )
                } else {
                    SubspeciesSelectorPanel(
                        race = effectiveTrait,
                        selectedSubId = selectedSubspeciesId,
                        onSelectSub = { selectedSubspeciesId = it }
                    )
                }
                CampaignConfigPanel(
                    selectedRace = effectiveTrait,
                    galaxySize = galaxySize,
                    onGalaxySizeChange = { galaxySize = it },
                    galaxyShape = galaxyShape,
                    onGalaxyShapeChange = { galaxyShape = it },
                    difficulty = difficulty,
                    onDifficultyChange = { difficulty = it },
                    humanPlayers = humanPlayers,
                    onHumanPlayersChange = { humanPlayers = it },
                    aiCount = aiCount,
                    onAiCountChange = { aiCount = it },
                    randomEvents = randomEvents,
                    onRandomEventsChange = { randomEvents = it },
                    enableFog = enableFog,
                    onEnableFogChange = { enableFog = it },
                    enableCrisis = enableCrisis,
                    onEnableCrisisChange = { enableCrisis = it },
                    researchMode = researchMode,
                    onResearchModeChange = { researchMode = it },
                    onLaunch = launchSettings,
                    launchEnabled = launchEnabled
                )
            }
        }
    }
}

@Composable
private fun RaceSelectionSection(
    selectedRace: RaceId,
    categoryFilter: RaceCategory?,
    onFilterChange: (RaceCategory?) -> Unit,
    onSelect: (RaceId) -> Unit
) {
    val accent = LocalHudAccent.current
    Text(
        text = "SELECT IMPERIAL CIVILIZATION (28 RACES + CUSTOM)",
        style = MaterialTheme.typography.labelMedium,
        color = accent
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        CategoryChip("All (29)", categoryFilter == null && selectedRace != RaceId.CUSTOM) {
            onFilterChange(null)
        }
        RaceCategory.entries.forEach { cat ->
            CategoryChip(cat.displayName, categoryFilter == cat) {
                onFilterChange(cat)
            }
        }
        CategoryChip("Custom Builder", selectedRace == RaceId.CUSTOM) {
            onFilterChange(null)
            onSelect(RaceId.CUSTOM)
        }
    }

    val races = remember(categoryFilter) {
        RaceId.entries
            .map { GameData.RACES.getValue(it) }
            .filter { r ->
                if (categoryFilter == null) true
                else r.id == RaceId.CUSTOM || r.category == categoryFilter
            }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        races.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                pair.forEach { race ->
                    RaceCard(
                        race = race,
                        selected = race.id == selectedRace,
                        onClick = { onSelect(race.id) },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun CategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val accent = LocalHudAccent.current
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 42.dp),
        border = BorderStroke(1.dp, if (selected) accent else OrionColors.BorderSubtle),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) accent.copy(alpha = 0.18f) else OrionColors.PanelSlate
        ),
        contentPadding = PaddingValues(horizontal = 12.dp)
    ) {
        Text(label, fontSize = 12.sp, color = if (selected) accent else OrionColors.TextSecondary)
    }
}

@Composable
private fun RaceCard(
    race: RaceTrait,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = Color(race.colorHex)
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        color = if (selected) OrionColors.SurfaceElevated else OrionColors.PanelSlate,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) accent else OrionColors.BorderSubtle
        ),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (race.id == RaceId.CUSTOM) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(accent.copy(alpha = 0.22f))
                        .border(1.dp, accent, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Tune, contentDescription = "Custom Race", tint = accent)
                }
            } else {
                Image(
                    painter = painterResource(id = portraitResForRace(race.id, race.category)),
                    contentDescription = race.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, accent, RoundedCornerShape(8.dp))
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = race.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = OrionColors.TextPrimary
                )
                Text(
                    text = "${race.category.displayName} • ${race.leader}",
                    style = MaterialTheme.typography.labelMedium,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = accent
                )
                val bonusText = buildString {
                    if (race.bonuses.research != 0.0) append("RES ${(race.bonuses.research * 100).roundToInt()}% ")
                    if (race.bonuses.production != 0.0) append("PRD ${(race.bonuses.production * 100).roundToInt()}% ")
                    if (race.bonuses.combat != 0.0) append("CMB ${(race.bonuses.combat * 100).roundToInt()}% ")
                    if (race.bonuses.trade != 0.0) append("TRD ${(race.bonuses.trade * 100).roundToInt()}% ")
                    if (race.bonuses.growth != 0.0) append("GRW ${(race.bonuses.growth * 100).roundToInt()}% ")
                }.trim()
                Text(
                    text = bonusText.ifBlank { "Custom Trait Matrix" },
                    style = MonoNumericStyle.copy(fontSize = 10.sp),
                    color = OrionColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SubspeciesSelectorPanel(
    race: RaceTrait,
    selectedSubId: String?,
    onSelectSub: (String) -> Unit
) {
    if (race.subspecies.isEmpty()) return
    Surface(
        color = OrionColors.PanelSlate,
        border = BorderStroke(1.dp, OrionColors.BorderSubtle),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "SUBSPECIES BRANCH (${race.adjective.uppercase()})",
                style = MaterialTheme.typography.labelMedium,
                color = OrionColors.AmberGold
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                race.subspecies.forEach { sub ->
                    val active = selectedSubId == sub.id
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectSub(sub.id) },
                        color = if (active) OrionColors.SurfaceElevated else OrionColors.SpaceBlack,
                        border = BorderStroke(if (active) 1.5.dp else 1.dp, if (active) OrionColors.AmberGold else OrionColors.BorderSubtle),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(sub.name, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = if (active) OrionColors.AmberGold else OrionColors.TextPrimary)
                            Text("PRO: ${sub.pros}", fontSize = 11.sp, color = OrionColors.EmeraldSuccess)
                            Text("CON: ${sub.cons}", fontSize = 11.sp, color = OrionColors.CrimsonDanger)
                            Text("Home: ${sub.preferredBiome.name}", style = MonoNumericStyle.copy(fontSize = 10.sp), color = OrionColors.TextSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomRaceBuilderPanel(
    config: CustomRaceConfig,
    savedConfigs: List<CustomRaceConfig>,
    onChange: (CustomRaceConfig) -> Unit,
    onSave: () -> Unit,
    onLoadSaved: (CustomRaceConfig) -> Unit,
    onDeleteSaved: (String) -> Unit
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    val usedPicks = GameData.CUSTOM_TRAITS
        .filter { config.selectedTraitIds.contains(it.id) }
        .sumOf { it.pickCost }
    val maxPicks = 10

    Surface(
        color = OrionColors.PanelSlate,
        border = BorderStroke(1.5.dp, accent.copy(alpha = 0.7f)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(str.customRaceArchitect, style = MaterialTheme.typography.labelMedium, color = accent)
                Text(
                    "PICKS: $usedPicks / $maxPicks",
                    style = MonoNumericStyle,
                    color = if (usedPicks > maxPicks) OrionColors.CrimsonDanger else OrionColors.EmeraldSuccess
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = config.name,
                    onValueChange = { onChange(config.copy(name = it)) },
                    label = { Text(str.empireName) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = config.leader,
                    onValueChange = { onChange(config.copy(leader = it)) },
                    label = { Text(str.leader) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RaceCategory.entries.forEach { cat ->
                    val active = config.category == cat
                    OutlinedButton(
                        onClick = { onChange(config.copy(category = cat)) },
                        modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                        border = BorderStroke(1.dp, if (active) accent else OrionColors.BorderSubtle),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Text(cat.displayName, fontSize = 11.sp, maxLines = 1, color = if (active) accent else OrionColors.TextSecondary)
                    }
                }
            }

            // Trait Picker Grid
            GameData.CUSTOM_TRAITS.chunked(2).forEach { pair ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    pair.forEach { trait ->
                        val picked = config.selectedTraitIds.contains(trait.id)
                        val canPick = picked || (usedPicks + trait.pickCost <= maxPicks)
                        val isFlaw = trait.pickCost < 0
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = canPick) {
                                    val nextIds = if (picked) config.selectedTraitIds - trait.id else config.selectedTraitIds + trait.id
                                    onChange(config.copy(selectedTraitIds = nextIds))
                                },
                            color = if (picked) accent.copy(alpha = 0.16f) else OrionColors.SpaceBlack,
                            border = BorderStroke(1.dp, if (picked) accent else OrionColors.BorderSubtle),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(trait.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(trait.description, fontSize = 10.sp, color = if (isFlaw) OrionColors.CrimsonDanger else OrionColors.TextSecondary, maxLines = 1)
                                }
                                if (picked) Icon(Icons.Default.Check, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                                else Text("${if (trait.pickCost > 0) "+" else ""}${trait.pickCost}", style = MonoNumericStyle.copy(fontSize = 11.sp), color = if (isFlaw) OrionColors.EmeraldSuccess else OrionColors.AmberGold)
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onSave,
                    enabled = usedPicks <= maxPicks,
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(str.saveCustomTemplate)
                }
            }

            if (savedConfigs.isNotEmpty()) {
                Text(str.savedTemplates, style = MaterialTheme.typography.labelMedium, color = OrionColors.TextSecondary)
                savedConfigs.forEach { saved ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { onLoadSaved(saved) }) {
                            Text("${saved.name} (${saved.category.displayName})")
                        }
                        IconButton(onClick = { onDeleteSaved(saved.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = OrionColors.CrimsonDanger)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CampaignConfigPanel(
    selectedRace: RaceTrait,
    galaxySize: GalaxySize,
    onGalaxySizeChange: (GalaxySize) -> Unit,
    galaxyShape: GalaxyShape,
    onGalaxyShapeChange: (GalaxyShape) -> Unit,
    difficulty: Difficulty,
    onDifficultyChange: (Difficulty) -> Unit,
    humanPlayers: Int,
    onHumanPlayersChange: (Int) -> Unit,
    aiCount: Int,
    onAiCountChange: (Int) -> Unit,
    randomEvents: Boolean,
    onRandomEventsChange: (Boolean) -> Unit,
    enableFog: Boolean,
    onEnableFogChange: (Boolean) -> Unit,
    enableCrisis: Boolean,
    onEnableCrisisChange: (Boolean) -> Unit,
    researchMode: ResearchMode,
    onResearchModeChange: (ResearchMode) -> Unit,
    onLaunch: () -> Unit,
    launchEnabled: Boolean
) {
    val accent = LocalHudAccent.current
    val str = LocalAppStrings.current
    Surface(
        color = OrionColors.PanelSlate,
        border = BorderStroke(1.dp, OrionColors.BorderSubtle),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(str.campaignParameters, style = MaterialTheme.typography.labelMedium, color = OrionColors.AmberGold)
            Text(selectedRace.description, style = MaterialTheme.typography.bodyMedium, color = OrionColors.TextSecondary)

            // Galaxy Size
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(str.galaxyScale, style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        GalaxySize.SMALL to "Small (14)",
                        GalaxySize.MEDIUM to "Medium (24)",
                        GalaxySize.MASSIVE to "Massive (34)"
                    ).forEach { (size, label) ->
                        val active = galaxySize == size
                        OutlinedButton(
                            onClick = { onGalaxySizeChange(size) },
                            modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            border = BorderStroke(1.dp, if (active) accent else OrionColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (active) accent.copy(alpha = 0.16f) else Color.Transparent
                            ),
                            contentPadding = PaddingValues(horizontal = 4.dp)
                        ) {
                            Text(label, fontSize = 11.sp, color = if (active) accent else OrionColors.TextSecondary, maxLines = 1)
                        }
                    }
                }
            }

            // Galaxy Shape
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(str.galaxyTopology, style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GalaxyShape.entries.forEach { shape ->
                        val active = galaxyShape == shape
                        OutlinedButton(
                            onClick = { onGalaxyShapeChange(shape) },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            border = BorderStroke(1.dp, if (active) OrionColors.IndigoAccent else OrionColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (active) OrionColors.IndigoAccent.copy(alpha = 0.18f) else Color.Transparent
                            ),
                            contentPadding = PaddingValues(horizontal = 4.dp)
                        ) {
                            Text(shape.name.take(6), fontSize = 11.sp, color = if (active) OrionColors.IndigoAccent else OrionColors.TextSecondary, maxLines = 1)
                        }
                    }
                }
            }

            // Difficulty
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(str.difficulty, style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Difficulty.entries.forEach { diff ->
                        val active = difficulty == diff
                        OutlinedButton(
                            onClick = { onDifficultyChange(diff) },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            border = BorderStroke(1.dp, if (active) OrionColors.AmberGold else OrionColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (active) OrionColors.AmberGold.copy(alpha = 0.16f) else Color.Transparent
                            )
                        ) {
                            Text(diff.name, fontSize = 11.sp, color = if (active) OrionColors.AmberGold else OrionColors.TextSecondary)
                        }
                    }
                }
            }

            // Hotseat Humans
            NumberSelectorRow("Human Players (Hotseat)", humanPlayers, listOf(1, 2, 3, 4), accent, onHumanPlayersChange)
            NumberSelectorRow("Rival AI Empires", aiCount, listOf(1, 2, 3, 4), OrionColors.AmberGold, onAiCountChange)

            // Research Mode (MoO2 Exclusive vs Full Tree)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(str.researchRules, style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ResearchMode.entries.forEach { rm ->
                        val active = researchMode == rm
                        OutlinedButton(
                            onClick = { onResearchModeChange(rm) },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            border = BorderStroke(1.dp, if (active) accent else OrionColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (active) accent.copy(alpha = 0.16f) else Color.Transparent
                            ),
                            contentPadding = PaddingValues(horizontal = 4.dp)
                        ) {
                            Text(rm.displayName, fontSize = 11.sp, color = if (active) accent else OrionColors.TextSecondary, maxLines = 1)
                        }
                    }
                }
            }

            ToggleRow("Fog of War Sensors", "Systems stay veiled until scouted", enableFog, onEnableFogChange)
            ToggleRow("Endgame Void Crisis", "Synthetic armada arrives mid-late game", enableCrisis, onEnableCrisisChange)
            ToggleRow("Galactic Random Events", "Precursor relics, booms, pirate raids", randomEvents, onRandomEventsChange)

            Button(
                onClick = onLaunch,
                enabled = launchEnabled,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF021017)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(str.launchCampaign, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun NumberSelectorRow(
    label: String,
    value: Int,
    options: List<Int>,
    accent: Color,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { count ->
                val active = value == count
                Surface(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable { onChange(count) },
                    color = if (active) accent.copy(alpha = 0.22f) else OrionColors.SurfaceElevated,
                    border = BorderStroke(1.dp, if (active) accent else OrionColors.BorderSubtle),
                    shape = CircleShape
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("$count", style = MonoNumericStyle, color = if (active) accent else OrionColors.TextPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.labelMedium, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

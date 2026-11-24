package app.fit100companion.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.fit100companion.TestClock
import app.fit100companion.export.SessionExporter
import app.fit100companion.insights.SessionAnalysis
import app.fit100companion.model.SportKind
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.parse.SwimRecordParser
import app.fit100companion.sample.SampleData
import app.fit100companion.snapshot
import app.fit100companion.ui.analysis.AnalysisContent
import app.fit100companion.ui.analysis.AnalysisUiState
import app.fit100companion.ui.analysis.Selection
import app.fit100companion.ui.sport.ActivityImage
import app.fit100companion.ui.sport.ActivityImagePlaceholder
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AnalysisContentTest {
    @get:Rule
    val compose = createComposeRule()

    private val sample = SampleData.generate(LocalDateTime.now(TestClock), TestClock.zone)
    private val run = sample.sessions.first { it.title?.contains("intervals") == true }
    private val exporter = SessionExporter()

    private fun show(session: app.fit100companion.model.TrainingSession, onSelection: (Selection) -> Unit = {}): () -> Selection {
        var selection by mutableStateOf(Selection())
        val state = AnalysisUiState.Ready(SessionAnalysis(session), isSample = true)
        compose.setContent {
            Fit100CompanionTheme(darkTheme = false) {
                AnalysisContent(
                    state = state,
                    selection = selection,
                    tilesEnabled = false,
                    onBack = {},
                    onSelectMoment = { selection = Selection(offsetSeconds = it); onSelection(selection) },
                    onToggleSplit = { selection = if (selection.splitNumber == it) Selection() else Selection(splitNumber = it) },
                    onClearSelection = { selection = Selection() },
                    onEnableTiles = {},
                    exportFormats = { exporter.availableFormats(session) },
                    onExport = {},
                )
            }
        }
        return { selection }
    }

    @Test
    fun `tapping a chart picks that moment and shows its value and the mini map`() {
        val selection = show(run)
        compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag("chart-PACE"))
        compose.onNodeWithTag("chart-PACE").performTouchInput { click(center) }
        val picked = selection().offsetSeconds
        assertNotNull(picked)
        // Tapping the middle of the plot area lands in the second half of the session (left axis gutter).
        val duration = run.summary.durationSeconds.toInt()
        assert(picked in duration / 3..duration * 2 / 3) { "picked $picked of $duration" }
        compose.onNodeWithTag("mini-map").assertIsDisplayed()
        compose.snapshot("analysis-chart-selected")
        compose.onNodeWithTag("analysis").performScrollToNode(androidx.compose.ui.test.hasText("Clear selection"))
        compose.onNodeWithText("Clear selection").performClick()
        assertNull(selection().offsetSeconds)
    }

    @Test
    fun `tapping a split selects it and tapping again clears it`() {
        val selection = show(run)
        compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag("splits"))
        compose.onNodeWithTag("split-2").performClick()
        assertEquals(2, selection().splitNumber)
        compose.snapshot("analysis-split-selected")
        compose.onNodeWithTag("split-2").performClick()
        assertNull(selection().splitNumber)
    }

    @Test
    fun `a pool swim shows its lengths, pool, strokes and SWOLF, and its laps`() {
        val laps = listOf(listOf(25, 30, 18, 48), listOf(25, 32, 19, 51), listOf(25, 31, 18, 49), listOf(25, 35, 20, 55))
        val swim = SwimRecordParser().parse(RecordFixtures.swimRecord(LocalDateTime.of(2015, 11, 14, 7, 30), laps, restSeconds = 40), TestClock.zone)
        show(swim)
        listOf("Lengths", "Pool length", "Strokes", "Avg SWOLF", "Rest").forEach { label ->
            compose.onNode(hasAnyAncestor(hasTestTag("details")) and hasText(label)).assertIsDisplayed()
        }
        compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag("swim-laps"))
        compose.onNodeWithTag("swim-lap-4", useUnmergedTree = true).assertIsDisplayed()
        compose.snapshot("analysis-pool-swim")
    }

    @Test
    fun `an indoor session offers no gpx export`() {
        val treadmill = sample.sessions.single { it.sport.kind == SportKind.TREADMILL }
        show(treadmill)
        compose.onNodeWithTag("share").performClick()
        compose.onNodeWithTag("export-FIT").assertIsDisplayed()
        compose.onNodeWithTag("export-GPX").assertDoesNotExist()
    }

    @Test
    fun `every sport has its own image`() {
        compose.setContent {
            Fit100CompanionTheme(darkTheme = false) {
                Column(Modifier.padding(8.dp)) {
                    (SportKind.entries.map<SportKind, SportKind?> { it } + null).chunked(4).forEach { row ->
                        Row {
                            row.forEach { kind ->
                                Column(Modifier.padding(4.dp)) {
                                    val m = Modifier.size(92.dp).clip(RoundedCornerShape(16.dp))
                                    if (kind == null) ActivityImagePlaceholder(m) else ActivityImage(kind, m)
                                    Text(kind?.name?.take(12) ?: "placeholder", style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("YOGA").assertExists()
        compose.snapshot("sport-images")
    }
}

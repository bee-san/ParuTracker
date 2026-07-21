package app.parutracker.feature.timeline

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.parutracker.core.designsystem.ParuTrackerTheme
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun uncachedOfflineDayExplainsThatHistoryIsUnavailable() {
        val date = LocalDate.of(2026, 7, 21)
        val state = TimelineUiState(
            members = listOf(TimelineMember("user-1", "Alex")),
            selectedMemberId = "user-1",
            selectedDate = date,
            today = date,
            timezone = ZoneId.of("UTC"),
            phase = TimelineLoadPhase.FAILURE,
            isOffline = true,
            errorMessage = "You are offline and this day is not saved on this device.",
        )

        compose.setContent {
            ParuTrackerTheme {
                TimelineContent(
                    state = state,
                    actions = noOpTimelineActions(),
                    contentPadding = PaddingValues(),
                )
            }
        }

        compose.onNodeWithText("Timeline unavailable").assertIsDisplayed()
        compose.onNodeWithText("You are offline and this day is not saved on this device.")
            .assertIsDisplayed()
    }
}

private fun noOpTimelineActions() = TimelineActions(
    onSelectMember = {},
    onPreviousDay = {},
    onNextDay = {},
    onSelectDate = {},
    onReturnToToday = {},
    onRefresh = {},
    onLoadMore = {},
    onFocus = {},
    onEditActivity = {},
    onReviewVisit = {},
    onCloseActivityEditor = {},
    onSelectActivitySegment = {},
    onCorrectActivity = {},
    onRevertActivity = {},
    onCloseVisitEditor = {},
    onSetVisitName = {},
    onSelectVisitPlace = {},
    onSetApplyToSimilarVisits = {},
    onConfirmVisit = {},
    onDeclineVisit = {},
    onSaveVisit = {},
)

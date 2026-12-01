package com.bistaitrader.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = TestApp::class)
class AppUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        TestEnv.now = TestEnv.NOW
        val c = (androidx.test.core.app.ApplicationProvider.getApplicationContext<BistApp>()).container
        runBlocking { c.settings.update { it.copy(watchlist = listOf("XU100", "THYAO", "AKBNK", "ASELS")) } }
    }

    @After fun tearDown() { scenario?.close() }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitTag("screen_market")
    }

    /**
     * Waits for [cond] while letting the paused Robolectric main looper advance in 50 ms steps
     * (coroutines resumed on Main and delays then run as on a device). On timeout the visible
     * texts are dumped so the CI log shows what the app was doing.
     */
    private fun waitOrDump(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            compose.waitForIdle()
            if (cond()) return
            if (System.nanoTime() > deadline) {
                val texts = compose.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                    .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text)?.map { t -> t.text }.orEmpty() }
                val p = runCatching { runBlocking { container().trading.portfolioNow() } }.getOrNull()
                throw AssertionError("Timeout waiting for $what\nscreen=${texts.take(80)}\nnotices=${TestEnv.notices.takeLast(10)}\n" +
                    "orders=${p?.orders}\npositions=${p?.positions}\nbot=${container().trading.botStatus.value}")
            }
            Thread.sleep(10)
            looper.idleFor(50, TimeUnit.MILLISECONDS)
        }
    }

    private fun waitTag(tag: String, timeoutMs: Long = 30_000) =
        waitOrDump("tag $tag", timeoutMs) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitText(text: String, timeoutMs: Long = 30_000) =
        waitOrDump("text $text", timeoutMs) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun tab(route: String) { compose.onNodeWithTag("tab_$route").performClick(); waitTag("screen_$route") }

    private fun container() = androidx.test.core.app.ApplicationProvider.getApplicationContext<BistApp>().container

    @Test fun appStartsWithWatchlistAndSourceBanner() {
        launch()
        waitTag("row_THYAO")
        compose.onNodeWithTag("source_banner").assertIsDisplayed()
        waitText("Test sitesi")
        waitText("15 dk gecikmeli")
        waitText("Herkese açık site – kişisel kullanım")
        waitText("Seans: Sürekli işlem")
        // Prices arrive from the (fake) delayed site.
        waitText("₺")
    }

    @Test fun allScreensOpen() {
        launch()
        for (t in listOf("analysis", "portfolio", "bot", "settings", "market")) tab(t)
        tab("settings")
        compose.onNodeWithTag("data_source").assertIsDisplayed()
        compose.onNodeWithTag("costs").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("rules").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("notifications").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("battery").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("mute_1h").performScrollTo().performClick()
        waitOrDump("muted", 10_000) { runBlocking { container().settings.current().mutedUntil > 0 } }
    }

    @Test fun detailChartSignalAndMarketOrderFills() {
        launch()
        waitTag("row_THYAO")
        compose.onNodeWithTag("row_THYAO").performClick()
        waitTag("candle_chart")
        val chart = compose.onNodeWithTag("candle_chart")
        chart.performTouchInput { swipeRight() }
        chart.performTouchInput { swipeLeft() }
        waitTag("signal_stance")
        compose.onNodeWithTag("qty").performScrollTo().performTextReplacement("5")
        compose.onNodeWithTag("place_order").performScrollTo().performClick()
        waitOrDump("THYAO position", 30_000) { runBlocking { container().trading.portfolioNow().positions.any { it.symbol == "THYAO" && it.qty == 5L } } }
        tab("portfolio")
        compose.onNodeWithTag("positions").performScrollTo()
        waitText("THYAO · 5 lot")
    }

    @Test fun limitOrderIsPendingAndCanBeCancelledFromPortfolio() {
        launch()
        waitTag("row_AKBNK")
        compose.onNodeWithTag("row_AKBNK").performClick()
        waitTag("order_form")
        compose.onNodeWithTag("type_LIMIT").performScrollTo().performClick()
        val price = runBlocking { FakePublicSource().quote("AKBNK").price }
        compose.onNodeWithTag("limit").performScrollTo().performTextReplacement(String.format(java.util.Locale.ROOT, "%.2f", price * 0.95).replace('.', ','))
        compose.onNodeWithTag("place_order").performScrollTo().performClick()
        waitOrDump("pending order", 30_000) { runBlocking { container().trading.portfolioNow().pendingOrders.size == 1 } }
        tab("portfolio")
        val id = runBlocking { container().trading.portfolioNow().pendingOrders.single().id }
        compose.onNodeWithTag("cancel_$id").performScrollTo().performClick()
        waitOrDump("cancelled", 30_000) { runBlocking { container().trading.portfolioNow().pendingOrders.isEmpty() } }
    }

    @Test fun analysisRunsEvaluationAndShowsHonestVerdict() {
        launch()
        tab("analysis")
        compose.onNodeWithTag("run_evaluation").performClick()
        waitTag("report", 60_000)
        compose.onNodeWithTag("verdict").assertIsDisplayed()
        waitText("garanti etmez")
    }

    @Test fun botSwitchRunsCheckImmediately() {
        launch()
        tab("bot")
        compose.onNodeWithTag("bot_switch").performClick()
        waitOrDump("bot status", 30_000) { container().trading.botStatus.value.isNotEmpty() }
        compose.onNodeWithTag("bot_status").performScrollTo()
        assertTrue(runBlocking { container().settings.current().bot.enabled })
    }

    @Config(qualifiers = "w320dp-h568dp-mdpi")
    @Test fun smallPhoneLayout() {
        launch()
        waitTag("row_THYAO")
        for (t in listOf("analysis", "portfolio", "bot", "settings")) tab(t)
    }

    @Config(qualifiers = "w800dp-h1280dp-xhdpi")
    @Test fun tabletLayout() {
        launch()
        waitTag("row_THYAO")
        compose.onNodeWithTag("row_THYAO").performClick()
        waitTag("candle_chart")
        tab("portfolio")
    }
}

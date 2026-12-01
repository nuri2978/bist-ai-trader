package com.bistaitrader.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bistaitrader.app.data.AppDatabase
import com.bistaitrader.app.data.DocumentEntity
import com.bistaitrader.app.data.RoomBarStore
import com.bistaitrader.app.data.SettingsRepository
import com.bistaitrader.core.data.LicensedApiProvider
import com.bistaitrader.core.data.SelectionState
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.portfolio.Owner
import com.bistaitrader.core.strategy.StrategyId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(application = TestApp::class)
class DataLayerTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun reset() { TestEnv.now = TestEnv.NOW; TestEnv.notices.clear() }

    @Test fun migrationFrom1To2KeepsUserData() {
        val name = "migration_test.db"
        ctx.deleteDatabase(name)
        val raw = SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(name).apply { parentFile?.mkdirs() }, null)
        V1_SCHEMA.forEach(raw::execSQL)
        raw.execSQL("INSERT INTO documents (`key`, json, updatedAt) VALUES ('portfolio', '{\"cash\":12345.0,\"initialCash\":100000.0}', 1)")
        raw.execSQL("INSERT INTO bars VALUES ('public', 'THYAO', '1d', 1000, 1.0, 2.0, 0.5, 1.5, 10.0)")
        raw.execSQL("INSERT INTO reports (symbol, timeframe, json, createdAt) VALUES ('THYAO', '1d', '{}', 5)")
        raw.execSQL("INSERT INTO signal_events (symbol, timeframe, signal, strategy, price, reasons, barTime, createdAt) VALUES ('THYAO','1d','AL','MACD',1.0,'',1,1)")
        raw.version = 1
        raw.close()

        val db = Room.databaseBuilder(ctx, AppDatabase::class.java, name).addMigrations(AppDatabase.MIGRATION_1_2).allowMainThreadQueries().build()
        runBlocking {
            assertTrue(db.documents().get("portfolio")!!.json.contains("12345"))
            assertEquals(1, db.bars().count())
            assertEquals("", db.reports().get("THYAO", "1d")!!.note)
            assertEquals(1, db.events().observeSignals(10).first().size)
            assertTrue(db.events().observeSource(10).first().isEmpty())
        }
        db.close()
    }

    @Test fun roomBarStoreUpsertsTrimsAndKeepsSourcesApart() = runBlocking {
        val db = AppDatabase.build(ctx, inMemory = true)
        val store = RoomBarStore(db.bars())
        val bars = (1..10).map { Candle(it * 1000L, 1.0, 2.0, 0.5, 1.0 + it, 1.0) }
        store.upsert("public", "X", Timeframe.D1, bars)
        store.upsert("public", "X", Timeframe.D1, listOf(bars.last().copy(close = 99.0)))
        store.upsert("licensed", "X", Timeframe.D1, bars.take(2))
        assertEquals(10_000L, store.lastTime("public", "X", Timeframe.D1))
        assertEquals(99.0, store.latest("public", "X", Timeframe.D1, 1).single().close, 0.0)
        store.trim("public", "X", Timeframe.D1, 4)
        assertEquals(7_000L, store.firstTime("public", "X", Timeframe.D1))
        assertEquals(2, store.latest("licensed", "X", Timeframe.D1, 100).size)
        db.close()
    }

    @Test fun apiKeyIsStoredOnlyEncrypted() = runBlocking {
        val file = File(ctx.filesDir, "keytest.preferences_pb")
        val store = PreferenceDataStoreFactory.create { file }
        val repo = SettingsRepository(store, FakeCipher())
        repo.update { it.copy(licensedUrl = "https://api.example") }
        repo.setApiKey("super-secret-123")
        val stored = store.data.first()[stringPreferencesKey("api_key_encrypted")]!!
        assertFalse(stored.contains("super-secret-123"))
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("super-secret-123"))
        assertEquals("super-secret-123", repo.dataSettings().licensedKey)
        repo.setApiKey(null)
        assertFalse(repo.dataSettings().licensedConfigured)
    }

    @Test fun botEntersImmediatelyInBuyZone() = runBlocking {
        val c = (ctx as BistApp).container
        c.settings.update { it.copy(watchlist = listOf("THYAO"), strategyOverride = mapOf("THYAO" to StrategyId.BUY_HOLD), bot = it.bot.copy(enabled = true)) }
        c.trading.resetPortfolio(100_000.0)
        val result = c.trading.runCycle()
        assertTrue(result, result.contains("tamamlandı"))
        val p = c.trading.portfolioNow()
        val pos = p.positions.single()
        assertEquals(Owner.BOT, pos.owner)
        assertTrue(p.cash < 100_000.0)
        assertTrue(c.trading.botStatus.value.single().status.contains("AL bölgesinde"))
        // Strategy switches to cash → the bot closes its own position.
        c.settings.update { it.copy(strategyOverride = mapOf("THYAO" to StrategyId.RSI_REVERSION)) }
        val sig = c.trading.signal("THYAO", Timeframe.D1)
        if (!sig.inBuyZone) {
            c.trading.runCycle()
            assertTrue(c.trading.portfolioNow().positions.none { it.owner == Owner.BOT })
        }
        assertTrue(TestEnv.notices.isNotEmpty())
    }

    @Test fun licensedApiIsUsedExclusivelyAndFailureAsksTheUser() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        server.start()
        val c = (ctx as BistApp).container
        c.settings.update { it.copy(licensedUrl = server.url("/").toString()) }
        c.settings.setApiKey("k")
        val before = TestEnv.sourceCalls
        assertTrue(c.trading.provider() is LicensedApiProvider)
        runCatching { c.trading.bars("THYAO", Timeframe.D1, force = true) }
        assertTrue(c.trading.selection.value is SelectionState.LicensedFailing)
        assertEquals(null, c.trading.provider())
        assertEquals(before, TestEnv.sourceCalls) // the public site was never called
        c.settings.update { it.copy(publicFallbackApproved = true) }
        assertNotNull(c.trading.provider())
        server.shutdown()
    }

    @Test fun manualLimitOrderCanBeCancelled() = runBlocking {
        val c = (ctx as BistApp).container
        c.trading.resetPortfolio(50_000.0)
        val q = FakePublicSource().quote("AKBNK")
        c.trading.placeOrder(com.bistaitrader.core.portfolio.OrderRequest("AKBNK", com.bistaitrader.core.portfolio.Side.BUY,
            com.bistaitrader.core.portfolio.OrderType.LIMIT, 10, limitPrice = q.price * 0.95))
        val o = c.trading.portfolioNow().pendingOrders.single()
        c.trading.cancelOrder(o.id)
        assertTrue(c.trading.portfolioNow().pendingOrders.isEmpty())
        c.db.documents().put(DocumentEntity("x", "{}", 0))
    }

    companion object {
        /** Schema version 1 exactly as Room generates it for the V1 entities. */
        val V1_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `bars` (`source` TEXT NOT NULL, `symbol` TEXT NOT NULL, `timeframe` TEXT NOT NULL, `time` INTEGER NOT NULL, `open` REAL NOT NULL, `high` REAL NOT NULL, `low` REAL NOT NULL, `close` REAL NOT NULL, `volume` REAL NOT NULL, PRIMARY KEY(`source`, `symbol`, `timeframe`, `time`))",
            "CREATE TABLE IF NOT EXISTS `documents` (`key` TEXT NOT NULL, `json` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`key`))",
            "CREATE TABLE IF NOT EXISTS `reports` (`symbol` TEXT NOT NULL, `timeframe` TEXT NOT NULL, `json` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`symbol`, `timeframe`))",
            "CREATE TABLE IF NOT EXISTS `signal_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `symbol` TEXT NOT NULL, `timeframe` TEXT NOT NULL, `signal` TEXT NOT NULL, `strategy` TEXT NOT NULL, `price` REAL NOT NULL, `reasons` TEXT NOT NULL, `barTime` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
    }
}

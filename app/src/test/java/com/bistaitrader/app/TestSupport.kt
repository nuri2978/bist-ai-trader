package com.bistaitrader.app

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.bistaitrader.app.data.AppDatabase
import com.bistaitrader.app.data.AppNotice
import com.bistaitrader.app.data.AppSettings
import com.bistaitrader.app.data.Notifier
import com.bistaitrader.app.security.KeyCipher
import com.bistaitrader.core.data.PublicSource
import com.bistaitrader.core.market.ISTANBUL
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Quote
import com.bistaitrader.core.model.Timeframe
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Base64
import java.util.UUID
import kotlin.math.sin

object TestEnv {
    /** Tuesday 1 Dec 2026, 11:00 Istanbul: continuous trading. */
    val NOW: Long = ZonedDateTime.of(LocalDate.parse("2026-12-01"), LocalTime.of(11, 0), ISTANBUL).toInstant().toEpochMilli()
    @Volatile var now: Long = NOW
    val notices = java.util.concurrent.CopyOnWriteArrayList<AppNotice>()
    @Volatile var sourceCalls = 0
}

/** Reversible stand-in for the Android Keystore (not available under Robolectric). */
class FakeCipher : KeyCipher {
    override fun encrypt(plain: String) = "enc:" + Base64.getEncoder().encodeToString(plain.reversed().toByteArray())
    override fun decrypt(blob: String) = runCatching { String(Base64.getDecoder().decode(blob.removePrefix("enc:"))).reversed() }.getOrNull()
}

/** Deterministic delayed "site": ~300 daily bars per symbol ending the previous trading day. */
class FakePublicSource : PublicSource {
    override val name = "Test sitesi"
    override val delayMinutes = 15
    override fun supports(tf: Timeframe) = tf == Timeframe.D1

    fun series(symbol: String): List<Candle> {
        val seed = symbol.hashCode() % 7
        val out = ArrayList<Candle>()
        var d = LocalDate.parse("2026-11-30")
        val days = ArrayList<LocalDate>()
        while (days.size < 320) { if (d.dayOfWeek.value <= 5) days += d; d = d.minusDays(1) }
        days.reverse()
        days.forEachIndexed { i, day ->
            val base = if (symbol.startsWith("XU")) 10_000.0 else 100.0
            val p = base * (1 + 0.08 * sin((i + seed) / 9.0) + 0.0006 * i)
            val prev = base * (1 + 0.08 * sin((i - 1 + seed) / 9.0) + 0.0006 * (i - 1))
            val t = ZonedDateTime.of(day, LocalTime.MIDNIGHT, ISTANBUL).toInstant().toEpochMilli()
            out += Candle(t, round(prev), round(maxOf(p, prev) * 1.004), round(minOf(p, prev) * 0.996), round(p), 1e6)
        }
        return out
    }

    private fun round(x: Double) = Math.round(x * 20) / 20.0

    override suspend fun bars(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): List<Candle> {
        TestEnv.sourceCalls++
        return series(symbol).filter { it.time in fromMs..toMs }
    }

    override suspend fun quote(symbol: String): Quote {
        TestEnv.sourceCalls++
        val s = series(symbol)
        return Quote(symbol, s.last().close, s[s.size - 2].close, TestEnv.now)
    }
}

fun testContainer(context: Context, inMemoryDb: Boolean = true): AppContainer = AppContainer(
    context,
    db = AppDatabase.build(context, inMemory = inMemoryDb),
    cipher = FakeCipher(),
    publicSources = listOf(FakePublicSource()),
    notifier = object : Notifier { override fun notify(n: AppNotice, settings: AppSettings) { TestEnv.notices += n } },
    limiter = com.bistaitrader.core.data.RateLimiter(clock = { TestEnv.now }, perSymbolMs = 0, globalGapMs = 0),
    store = PreferenceDataStoreFactory.create { File(context.filesDir, "test-${UUID.randomUUID()}.preferences_pb") },
    clock = { TestEnv.now },
)

/** Robolectric application with test wiring. */
class TestApp : BistApp() {
    override fun onCreate() {
        overrides = { testContainer(it) }
        super.onCreate()
    }
}

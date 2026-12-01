package com.bistaitrader.app

import android.app.Application
import android.content.Context
import com.bistaitrader.app.background.AndroidNotifier
import com.bistaitrader.app.background.CheckWorker
import com.bistaitrader.app.data.AppDatabase
import com.bistaitrader.app.data.Notifier
import com.bistaitrader.app.data.RoomBarStore
import com.bistaitrader.app.data.SettingsRepository
import com.bistaitrader.app.data.TradingRepository
import com.bistaitrader.app.data.settingsStore
import com.bistaitrader.app.security.AndroidKeystoreCipher
import com.bistaitrader.app.security.KeyCipher
import com.bistaitrader.core.data.DataSourceManager
import com.bistaitrader.core.data.HttpFetcher
import com.bistaitrader.core.data.LicensedApiProvider
import com.bistaitrader.core.data.MarketDataService
import com.bistaitrader.core.data.PublicSource
import com.bistaitrader.core.data.PublicWebProvider
import com.bistaitrader.core.data.RateLimiter
import com.bistaitrader.core.data.sources.MynetSource
import com.bistaitrader.core.portfolio.VirtualBroker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

/** Manual dependency wiring. Tests replace pieces through [BistApp.overrides]. */
/**
 * Politeness for the public site: the per-symbol limit (one request per stock per minute) is
 * enforced by [MynetSource]'s one-minute page cache, the [RateLimiter] adds a gap between any
 * two requests and the exponential back-off after 429/403.
 */
class AppContainer(
    context: Context,
    db: AppDatabase? = null,
    cipher: KeyCipher? = null,
    publicSources: List<PublicSource>? = null,
    notifier: Notifier? = null,
    limiter: RateLimiter? = null,
    store: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>? = null,
    clock: () -> Long = System::currentTimeMillis,
) {
    val clock: () -> Long = clock
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val http = HttpFetcher()
    val db: AppDatabase = db ?: AppDatabase.build(context)
    val settings = SettingsRepository(store ?: context.settingsStore, cipher ?: AndroidKeystoreCipher())
    val publicProvider = PublicWebProvider(publicSources ?: listOf(MynetSource(http, clock = clock)), limiter ?: RateLimiter(clock, perSymbolMs = 0))
    val manager = DataSourceManager(publicProvider) { url, key -> LicensedApiProvider(url, key, http) }
    val market = MarketDataService(RoomBarStore(this.db.bars()), { runBlocking { settings.current().rules } }, clock)
    val broker = VirtualBroker({ runBlocking { settings.current().rules } }, { runBlocking { settings.current().costs } })
    val notifier: Notifier = notifier ?: AndroidNotifier(context)
    val trading = TradingRepository(this.db, settings, manager, publicProvider, market, broker, this.notifier, scope, clock)
}

open class BistApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = overrides?.invoke(this) ?: AppContainer(this)
        CheckWorker.schedule(this)
    }

    companion object {
        /** Set by tests before the Application is created. */
        @Volatile var overrides: ((Context) -> AppContainer)? = null
    }
}

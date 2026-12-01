package com.bistaitrader.core

import com.bistaitrader.core.backtest.BacktestConfig
import com.bistaitrader.core.backtest.DailyRules
import com.bistaitrader.core.backtest.EvaluationReport
import com.bistaitrader.core.backtest.Evaluator
import com.bistaitrader.core.data.BarValidator
import com.bistaitrader.core.data.HttpFetcher
import com.bistaitrader.core.data.sources.MynetSource
import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.CostModel
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.model.Watchlists
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Informational check against the REAL public source (runs only with LIVE_SOURCES=1, in a
 * separate CI step that may fail without failing the build). One request per symbol, 2 s apart.
 * Writes build/live-report.md with the honest test-period results.
 */
class LiveSourcesTest {
    @Test fun realDataReport() = runBlocking {
        assumeTrue(System.getenv("LIVE_SOURCES") == "1")
        val rules = BistRules.DEFAULT
        val costs = CostModel()
        val src = MynetSource(HttpFetcher())
        val now = System.currentTimeMillis()
        val out = StringBuilder()
        out.appendLine("# Gerçek veri raporu (${Fmt.dateTime(now)})\n")
        out.appendLine("Kaynak: ${src.name} (herkese açık site, ≥${src.delayMinutes} dk gecikmeli, kişisel kullanım). Zaman dilimi: günlük mumlar.")
        out.appendLine("Masraflar: komisyon %${Fmt.number(costs.commissionRate * 100, 2)} + BSMV %${Fmt.number(costs.bsmvRate * 100, 0)} (komisyon üzerinden) + borsa payı %${Fmt.number(costs.exchangeFeeRate * 100, 4)}; kayma ${costs.slippageTicks} fiyat adımı; gecikme 15 dk.")
        out.appendLine("Bölme: kronolojik %60 eğitim / %20 doğrulama / %20 test. Strateji doğrulamada seçilir, sonuçlar yalnızca TEST dönemine aittir.\n")
        val index = src.bars(Watchlists.INDEX, Timeframe.D1, 0, now)
        val idxV = BarValidator.validate(index, Timeframe.D1, rules, now - 15 * 60_000L, checkTicks = false)
        out.appendLine("XU100: ${idxV.bars.size} günlük mum (${idxV.bars.firstOrNull()?.let { Fmt.date(it.time) }} – ${idxV.bars.lastOrNull()?.let { Fmt.date(it.time) }}). Uyarılar: ${idxV.issues.joinToString().ifEmpty { "yok" }}\n")
        val q = src.quote("THYAO")
        out.appendLine("Örnek anlık fiyat (gecikmeli): THYAO ${Fmt.price(q.price)} ₺, önceki kapanış ${q.previousClose?.let { Fmt.price(it) }}\n")
        out.appendLine("| Hisse | Mum | Seçilen strateji | Test: hedef(%1) gün oranı | Ort. günlük | En kötü gün | Maks. düşüş | Test getirisi | Al-tut hisse | Al-tut XU100 | Al-tut'u geçti mi |")
        out.appendLine("|---|---|---|---|---|---|---|---|---|---|---|")
        val reports = ArrayList<EvaluationReport>()
        val errors = ArrayList<String>()
        for (sym in Watchlists.BIST30) {
            delay(2_000)
            try {
                val raw = src.bars(sym, Timeframe.D1, 0, now)
                val v = BarValidator.validate(raw, Timeframe.D1, rules, now - 15 * 60_000L)
                val cfg = BacktestConfig(Timeframe.D1, costs, rules, delayMinutes = 15, daily = DailyRules(1.0, 1.0, false))
                val rep = Evaluator.evaluate(sym, v.bars, idxV.bars, cfg, src.name, now)
                reports += rep
                val s = rep.selectedEval
                val t = s?.test
                fun p(x: Double?) = x?.let { Fmt.percent(it) } ?: "—"
                out.appendLine("| $sym | ${rep.bars} | ${rep.selected?.title ?: "NAKİT"} | ${t?.let { "%" + Fmt.number(it.targetHitRatePct, 1) } ?: "—"} | ${p(t?.avgDailyReturnPct)} | ${p(t?.worstDayPct)} | ${t?.let { "-" + Fmt.percent(it.maxDrawdownPct).removePrefix("+") } ?: "—"} | ${p(t?.totalReturnPct)} | ${p(rep.buyHoldStock.totalReturnPct)} | ${p(rep.buyHoldIndex?.totalReturnPct)} | ${if (t == null) "—" else if (t.totalReturnPct > rep.buyHoldStock.totalReturnPct) "evet" else "HAYIR"} |")
            } catch (e: Exception) {
                errors += "$sym: ${e.message}"
                out.appendLine("| $sym | hata: ${e.message?.take(60)} |||||||||| ")
            }
        }
        val sel = reports.mapNotNull { r -> r.selectedEval?.let { r to it } }
        out.appendLine()
        if (sel.isNotEmpty()) {
            val allDays = sel.flatMap { it.second.test.days }
            val hit = allDays.count { it.returnPct >= 1.0 - 1e-9 } * 100.0 / allDays.size
            out.appendLine("## Özet (strateji seçilen ${sel.size} hisse, test dönemi)")
            out.appendLine("- Günlük net %1 hedefine ulaşılan gün oranı (tüm hisse-günleri): %${Fmt.number(hit, 1)}")
            out.appendLine("- Ortalama günlük net getiri: ${Fmt.percent(allDays.map { it.returnPct }.average(), 3)}")
            out.appendLine("- En kötü gün: ${Fmt.percent(allDays.minOf { it.returnPct })}")
            out.appendLine("- Al-tut'u (hisse) geçen: ${sel.count { it.second.test.totalReturnPct > it.first.buyHoldStock.totalReturnPct }} / ${sel.size}")
            out.appendLine("- XU100 al-tut'u geçen: ${sel.count { r -> r.first.buyHoldIndex?.let { r.second.test.totalReturnPct > it.totalReturnPct } == true }} / ${sel.size}")
        }
        out.appendLine("- Doğrulamada pozitif strateji bulunamayan (bot nakitte): ${reports.count { it.selected == null }} / ${reports.size}")
        if (errors.isNotEmpty()) out.appendLine("- Hatalar: ${errors.joinToString("; ")}")
        out.appendLine("\nGeçmiş başarı gelecekteki sonucu garanti etmez. Günlük %1 bir hedeftir, vaat değildir.")
        File("build").mkdirs()
        File("build/live-report.md").writeText(out.toString())
        println(out)
        check(reports.isNotEmpty()) { "no symbol could be evaluated" }
    }
}

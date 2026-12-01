package com.bistaitrader.core.market

/**
 * Default full-day closures and half days of Borsa İstanbul.
 *
 * 2023–2026: taken from Borsa İstanbul's "Official Holidays" page
 * (https://www.borsaistanbul.com/en/official-holidays, read on 30.11.2026). Half days are
 * listed there as "Until 13:00".
 * 2027: NOT yet published by the exchange when this list was made; the dates are the
 * official public holidays (religious holidays per the Diyanet calendar) and are marked
 * as estimates in the app. Users can edit the list in Settings.
 */
object Holidays {
    val VERIFIED_THROUGH_YEAR = 2026

    val FULL_DAYS: Set<String> = setOf(
        // 2023
        "2023-04-21", "2023-05-01", "2023-05-19", "2023-06-28", "2023-06-29", "2023-06-30", "2023-08-30",
        // 2024
        "2024-01-01", "2024-04-10", "2024-04-11", "2024-04-12", "2024-04-23", "2024-05-01",
        "2024-06-17", "2024-06-18", "2024-06-19", "2024-07-15", "2024-08-30", "2024-10-29",
        // 2025
        "2025-01-01", "2025-03-31", "2025-04-01", "2025-04-23", "2025-05-01", "2025-05-19",
        "2025-06-06", "2025-06-09", "2025-07-15", "2025-10-29",
        // 2026
        "2026-01-01", "2026-03-20", "2026-04-23", "2026-05-01", "2026-05-19",
        "2026-05-27", "2026-05-28", "2026-05-29", "2026-07-15", "2026-10-29",
        // 2027 (estimate — not yet announced by Borsa İstanbul)
        "2027-01-01", "2027-03-09", "2027-03-10", "2027-03-11", "2027-04-23",
        "2027-05-17", "2027-05-18", "2027-05-19", "2027-07-15", "2027-08-30", "2027-10-29",
    )
    val HALF_DAYS: List<HalfDay> = listOf(
        HalfDay("2023-04-20"), HalfDay("2023-06-27"),
        HalfDay("2024-04-09"), HalfDay("2024-10-28"),
        HalfDay("2025-06-05"), HalfDay("2025-10-28"),
        HalfDay("2026-03-19"), HalfDay("2026-05-26"), HalfDay("2026-10-28"),
        HalfDay("2027-03-08"), HalfDay("2027-10-28"),
    )

    fun calendar() = TradingCalendar(holidays = FULL_DAYS, halfDays = HALF_DAYS)
}

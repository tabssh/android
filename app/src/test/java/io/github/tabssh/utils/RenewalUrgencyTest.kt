package io.github.tabssh.utils

import android.app.Application
import io.github.tabssh.R
import java.util.Calendar
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression coverage for [RenewalUrgency]'s day-boundary tiers — the exact
 * bug class this guards against is two tiers silently overlapping at a
 * boundary (e.g. day 14 counted as both "2 weeks" and "4 weeks").
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RenewalUrgencyTest {

    private val now = 1_700_000_000_000L
    private val dayMillis = 86_400_000L
    private fun daysFromNow(days: Long) = now + days * dayMillis

    @Test
    fun `unknown when no date is tracked`() {
        assertEquals(RenewalUrgency.UNKNOWN, RenewalUrgency.of(null, now))
        assertNull(RenewalUrgency.daysUntil(null, now))
    }

    @Test
    fun `overdue for any date in the past`() {
        assertEquals(RenewalUrgency.OVERDUE, RenewalUrgency.of(daysFromNow(-1), now))
        assertEquals(RenewalUrgency.OVERDUE, RenewalUrgency.of(now - 1, now))
    }

    @Test
    fun `critical covers exactly 0 to 13 days`() {
        assertEquals(RenewalUrgency.CRITICAL, RenewalUrgency.of(daysFromNow(0), now))
        assertEquals(RenewalUrgency.CRITICAL, RenewalUrgency.of(daysFromNow(13), now))
    }

    @Test
    fun `warning covers exactly 14 to 27 days with no overlap at the boundary`() {
        assertEquals(RenewalUrgency.WARNING, RenewalUrgency.of(daysFromNow(14), now))
        assertEquals(RenewalUrgency.WARNING, RenewalUrgency.of(daysFromNow(27), now))
    }

    @Test
    fun `ok covers 28 days and beyond`() {
        assertEquals(RenewalUrgency.OK, RenewalUrgency.of(daysFromNow(28), now))
        assertEquals(RenewalUrgency.OK, RenewalUrgency.of(daysFromNow(365), now))
    }

    @Test
    fun `every tier boundary is covered exactly once`() {
        val seen = (-1L..30L).associateWith { RenewalUrgency.of(daysFromNow(it), now) }
        assertEquals(RenewalUrgency.OVERDUE, seen[-1L])
        assertEquals(RenewalUrgency.CRITICAL, seen[0L])
        assertEquals(RenewalUrgency.CRITICAL, seen[13L])
        assertEquals(RenewalUrgency.WARNING, seen[14L])
        assertEquals(RenewalUrgency.WARNING, seen[27L])
        assertEquals(RenewalUrgency.OK, seen[28L])
        assertEquals(RenewalUrgency.OK, seen[30L])
    }

    @Test
    fun `daysUntil rounds down through midnight rather than truncating toward zero`() {
        // 12 hours before `now` — a naive `/ dayMillis` truncation would
        // report 0 (still today); floorDiv must report -1 (already past).
        assertEquals(-1L, RenewalUrgency.daysUntil(now - dayMillis / 2, now))
    }

    // ── effectiveDate() — recurring-cycle rollover ──────────────────────────

    @Test
    fun `effectiveDate leaves a future date untouched`() {
        val future = daysFromNow(10)
        assertEquals(future, RenewalUrgency.effectiveDate(future, "monthly", now))
    }

    @Test
    fun `effectiveDate passes through null date or unknown cycle unchanged`() {
        assertNull(RenewalUrgency.effectiveDate(null, "monthly", now))
        val past = daysFromNow(-5)
        assertEquals(past, RenewalUrgency.effectiveDate(past, null, now))
        assertEquals(past, RenewalUrgency.effectiveDate(past, "one-time", now))
    }

    @Test
    fun `effectiveDate rolls a stale monthly date forward to the next occurrence`() {
        // Jan 10 2025, billing monthly, "now" is well past that — the
        // projected date must be the next monthly occurrence on/after now,
        // not the stale original.
        val cal = Calendar.getInstance()
        cal.set(2025, Calendar.JANUARY, 10, 0, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val staleDate = cal.timeInMillis

        // Pin "now" relative to the stale date itself (not the fixture `now`,
        // which predates it) so the rollover math stays deterministic.
        // ~2.5 months after Jan 10
        val referenceNow = staleDate + 75L * dayMillis

        val result = RenewalUrgency.effectiveDate(staleDate, "monthly", referenceNow)
        requireNotNull(result)
        assertEquals(true, result >= referenceNow)

        val resultCal = Calendar.getInstance()
        resultCal.timeInMillis = result
        assertEquals(10, resultCal.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun `effectiveDate matches billing cycle case-insensitively`() {
        // VpsHostEditActivity's billing-cycle field is free text, so a
        // manually entered "Monthly" (capitalized, as a user would type it)
        // must roll forward the same as the imported/canonical "monthly".
        val cal = Calendar.getInstance()
        cal.set(2025, Calendar.JANUARY, 10, 0, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val staleDate = cal.timeInMillis
        val referenceNow = staleDate + 75L * dayMillis

        val result = RenewalUrgency.effectiveDate(staleDate, "Monthly", referenceNow)
        requireNotNull(result)
        assertEquals(true, result >= referenceNow)
        val resultCal = Calendar.getInstance()
        resultCal.timeInMillis = result
        assertEquals(10, resultCal.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun `effectiveDate rolls a stale yearly date forward by whole years`() {
        val cal = Calendar.getInstance()
        cal.set(2020, Calendar.MARCH, 1, 0, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val staleDate = cal.timeInMillis
        // a few years later
        val referenceNow = staleDate + 1500L * dayMillis

        val result = RenewalUrgency.effectiveDate(staleDate, "yearly", referenceNow)
        requireNotNull(result)
        val resultCal = Calendar.getInstance()
        resultCal.timeInMillis = result
        assertEquals(Calendar.MARCH, resultCal.get(Calendar.MONTH))
        assertEquals(1, resultCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(true, result >= referenceNow)
    }

    @Test
    fun `effectiveDate treats biannually and triannually as every-2 and every-3 years`() {
        // "biannually"/"triannually" strictly mean twice/three-times a year,
        // but the app treats them as common misspellings of biennially/
        // triennially (every 2/3 years) per user-confirmed terminology.
        val cal = Calendar.getInstance()
        cal.set(2020, Calendar.MARCH, 1, 0, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val staleDate = cal.timeInMillis
        val referenceNow = staleDate + 1500L * dayMillis

        val biannual = RenewalUrgency.effectiveDate(staleDate, "biannually", referenceNow)
        val triannual = RenewalUrgency.effectiveDate(staleDate, "triannually", referenceNow)
        requireNotNull(biannual)
        requireNotNull(triannual)
        assertEquals(true, biannual >= referenceNow)
        assertEquals(true, triannual >= referenceNow)

        val biCal = Calendar.getInstance()
        biCal.timeInMillis = biannual
        assertEquals(Calendar.MARCH, biCal.get(Calendar.MONTH))
        assertEquals(1, biCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(0, (biCal.get(Calendar.YEAR) - 2020) % 2)
    }

    @Test
    fun `effectiveDate rolls an arbitrary N-year cycle forward by N years at a time`() {
        val cal = Calendar.getInstance()
        cal.set(2016, Calendar.JUNE, 9, 0, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val staleDate = cal.timeInMillis
        // Well past one 5-year period but short of two, so the result must
        // land exactly 2 periods (10 years) forward, not drift by 1 year.
        val referenceNow = staleDate + 365L * 7 * dayMillis

        val result = RenewalUrgency.effectiveDate(staleDate, "5 years", referenceNow)
        requireNotNull(result)
        assertEquals(true, result >= referenceNow)

        val resultCal = Calendar.getInstance()
        resultCal.timeInMillis = result
        assertEquals(Calendar.JUNE, resultCal.get(Calendar.MONTH))
        assertEquals(9, resultCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(0, (resultCal.get(Calendar.YEAR) - 2016) % 5)
    }

    @Test
    fun `effectiveDate rolls an arbitrary N-month and N-week cycle forward`() {
        val staleDate = daysFromNow(-400)
        val monthsResult = requireNotNull(RenewalUrgency.effectiveDate(staleDate, "18 months", now))
        assertEquals(true, monthsResult >= now)

        val weeksResult = requireNotNull(RenewalUrgency.effectiveDate(staleDate, "6 weeks", now))
        assertEquals(true, weeksResult >= now)
    }

    @Test
    fun `effectiveDate rolls a times-per cycle by its step`() {
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val staleDate = Calendar.getInstance(utc).apply {
            clear()
            set(2025, Calendar.JANUARY, 10)
        }.timeInMillis
        // Just past March 10: six times a year is every two months, so the next is May 10.
        val referenceNow = Calendar.getInstance(utc).apply {
            clear()
            set(2025, Calendar.MARCH, 11)
        }.timeInMillis

        val result = requireNotNull(RenewalUrgency.effectiveDate(staleDate, "6 times a year", referenceNow))
        val resultCal = Calendar.getInstance(utc).apply { timeInMillis = result }
        assertEquals(Calendar.MAY, resultCal.get(Calendar.MONTH))
        assertEquals(10, resultCal.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun `effectiveDate keeps a month-end anchor instead of drifting`() {
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val jan31 = Calendar.getInstance(utc).apply {
            clear()
            set(2025, Calendar.JANUARY, 31)
        }.timeInMillis
        val referenceNow = Calendar.getInstance(utc).apply {
            clear()
            set(2025, Calendar.MARCH, 2)
        }.timeInMillis

        val result = requireNotNull(RenewalUrgency.effectiveDate(jan31, "1 month", referenceNow))
        val resultCal = Calendar.getInstance(utc).apply { timeInMillis = result }
        assertEquals(Calendar.MARCH, resultCal.get(Calendar.MONTH))
        assertEquals(31, resultCal.get(Calendar.DAY_OF_MONTH))
    }

    // ── pillText() — i18n label text ────────────────────────────────────────

    @Test
    fun `pillText reports unknown when no date is tracked`() {
        val context = RuntimeEnvironment.getApplication()
        assertEquals(context.getString(R.string.renewal_pill_unknown), RenewalUrgency.pillText(context, null, now))
    }

    @Test
    fun `pillText reports overdue days for a past date`() {
        val context = RuntimeEnvironment.getApplication()
        val text = RenewalUrgency.pillText(context, daysFromNow(-3), now)
        assertEquals(true, text.contains("3"))
    }

    @Test
    fun `pillText reports due today at the zero boundary`() {
        val context = RuntimeEnvironment.getApplication()
        assertEquals(context.getString(R.string.renewal_pill_today), RenewalUrgency.pillText(context, daysFromNow(0), now))
    }

    @Test
    fun `pillText reports days left for a future date`() {
        val context = RuntimeEnvironment.getApplication()
        val text = RenewalUrgency.pillText(context, daysFromNow(5), now)
        assertEquals(true, text.contains("5"))
    }

    private fun utc(year: Int, month: Int, day: Int): Long = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(year, month, day)
    }.timeInMillis

    @Test
    fun `renewedDate advances an upcoming monthly date by one cycle`() {
        val nowAt = utc(2026, Calendar.AUGUST, 5)
        assertEquals(utc(2026, Calendar.OCTOBER, 10), RenewalUrgency.renewedDate(utc(2026, Calendar.SEPTEMBER, 10), "1 month", nowAt))
    }

    @Test
    fun `renewedDate rolls a stale recurring date past now plus one cycle`() {
        val nowAt = utc(2026, Calendar.AUGUST, 5)
        assertEquals(utc(2026, Calendar.SEPTEMBER, 10), RenewalUrgency.renewedDate(utc(2026, Calendar.JANUARY, 10), "1 month", nowAt))
    }

    @Test
    fun `renewedDate defaults to one year when there is no cycle`() {
        val nowAt = utc(2026, Calendar.NOVEMBER, 10)
        assertEquals(utc(2027, Calendar.JANUARY, 15), RenewalUrgency.renewedDate(utc(2026, Calendar.JANUARY, 15), null, nowAt))
        assertEquals(utc(2027, Calendar.DECEMBER, 1), RenewalUrgency.renewedDate(utc(2026, Calendar.DECEMBER, 1), null, nowAt))
    }

    @Test
    fun `renewedDate is null when no date is tracked`() {
        assertNull(RenewalUrgency.renewedDate(null, "1 year", now))
    }
}

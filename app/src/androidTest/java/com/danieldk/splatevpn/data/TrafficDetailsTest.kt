package com.danieldk.splatevpn.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class TrafficDetailsTest {
    @Test fun totalsStayExactAcrossMidnightAndReopeningTheDatabase() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "test-" + UUID.randomUUID()
        val context = object : ContextWrapper(app) {
            override fun getDatabasePath(name: String): File = app.getDatabasePath(prefix + name)
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(prefix + name, mode)
        }
        try {
            val today = LocalDate.now()
            val midnight = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val usage = TrafficDetails(context)
            usage.record(midnight + 500, 1000, 301, 101, 40, 1, "A") { it }
            usage.flush()
            usage.record(midnight + 1500, 1000, 5, 6, -1, 1, "A") { it }
            usage.record(midnight + 2500, 1000, 10, 20, 10, 2, "B") { it }
            usage.route(midnight, "test.invalid", "direct")
            usage.flush()
            val reopened = TrafficDetails(context)
            val report = reopened.report(today.minusDays(1), today)
            assertEquals(316L, report.points.sumOf { it.rx })
            assertEquals(127L, report.points.sumOf { it.tx })
            assertEquals(3000L, report.points.sumOf { it.ms })
            assertEquals(25L, report.points.sumOf { it.pingSum } / report.points.sumOf { it.pings })
            assertEquals(2, report.sessions.size)
            assertTrue(report.routes.isEmpty())
            assertEquals(150L, reopened.report(today.minusDays(1), today.minusDays(1)).servers.single().rx)
            reopened.setEnabled(true)
            reopened.route(midnight, "test.invalid", "direct")
            assertEquals("direct", reopened.report(today, today).routes.single().route)
            reopened.setEnabled(false)
            assertTrue(reopened.report(today, today).routes.isEmpty())
            reopened.clear()
            assertTrue(reopened.report(today.minusDays(1), today).points.isEmpty())
        } finally {
            app.deleteDatabase(prefix + "traffic_details.db")
            app.deleteSharedPreferences(prefix + "traffic_history")
        }
    }
}

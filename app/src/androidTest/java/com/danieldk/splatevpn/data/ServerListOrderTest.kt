package com.danieldk.splatevpn.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ServerListOrderTest {
    @Test fun windowReadFailureRecoversAndKeepsObservingChanges() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.serverDao()
            val failing = object : ServerDao by dao {
                override fun getAllServers() = flow<List<ServerNode>> {
                    throw IllegalStateException("Couldn't read row 596, col 0 from CursorWindow.")
                }
            }
            val nodes = List(640) { index ->
                ServerNode(id = index.toString().padStart(4, '0'), name = "Same", protocol = "vless",
                    address = "example.com", port = 443, uuid = "x".repeat(4096))
            }
            dao.insertServers(nodes.reversed())
            val snapshots = withTimeout(15000) {
                failing.observeServerList(db).onEach { rows ->
                    if (rows.none { it.isSelected }) dao.setActiveServer(nodes[596].id)
                }.take(2).toList()
            }
            snapshots.forEach { assertEquals(nodes.map { it.id }, it.map { row -> row.id }) }
            assertEquals(nodes[596].id, snapshots.last().single { it.isSelected }.id)
        } finally {
            db.close()
        }
    }

    @Test fun choosingPersonalOrSubscriptionNodeDoesNotReorderList() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.serverDao()
            val nodes = (0 until 40).map { index ->
                ServerNode(id = "node-%02d".format(index), name = if (index < 20) "Same subscription name" else "My server",
                    protocol = "vless", address = "example.com", port = 443,
                    subId = if (index < 20) "subscription" else "custom", isSelected = index == 0)
            }
            dao.insertServers(nodes.reversed())
            val initialOrder = dao.getAllServers().first().map { it.id }
            assertEquals(initialOrder, dao.getAllServersSync().map { it.id })
            for (index in listOf(12, 35, 8, 27)) {
                dao.setActiveServer(nodes[index].id)
                val emitted = dao.getAllServers().first()
                assertEquals(initialOrder, emitted.map { it.id })
                assertEquals(initialOrder, dao.getAllServersSync().map { it.id })
                assertEquals(nodes[index].id, emitted.single { it.isSelected }.id)
                assertEquals(nodes[index].id, dao.getSelectedServerSync()?.id)
            }
        } finally { db.close() }
    }
}

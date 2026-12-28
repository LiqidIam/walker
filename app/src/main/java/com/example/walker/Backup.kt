package com.example.walker

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter

object Backup {
    suspend fun exportTo(ctx: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val dao = Repo.dao
        val p = dao.profileOnce() ?: Profile()
        val cells = dao.allCells()
        val collected = dao.collectedIds()
        val os = ctx.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")
        os.use {
            JsonWriter(OutputStreamWriter(it, "UTF-8")).use { w ->
                w.beginObject()
                w.name("format").value(1L)
                w.name("grid").value(Grid.N.toLong())
                w.name("xp").value(p.xp.toLong())
                w.name("coins").value(p.coins.toLong())
                w.name("cells").beginArray()
                for (c in cells) { w.beginArray(); w.value(c.x.toLong()); w.value(c.y.toLong()); w.value(c.firstVisit); w.endArray() }
                w.endArray()
                w.name("collected").beginArray()
                for (id in collected) w.value(id)
                w.endArray()
                w.endObject()
            }
        }
    }

    suspend fun importFrom(ctx: Context, uri: Uri, replace: Boolean): Int = withContext(Dispatchers.IO) {
        var grid = -1; var xp = 0; var coins = 0
        val cells = ArrayList<VisitedCell>()
        val col = ArrayList<Collected>()
        val st = ctx.contentResolver.openInputStream(uri) ?: throw IOException("no stream")
        st.use {
            JsonReader(InputStreamReader(it, "UTF-8")).use { r ->
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "grid" -> grid = r.nextInt()
                        "xp" -> xp = r.nextInt()
                        "coins" -> coins = r.nextInt()
                        "cells" -> {
                            r.beginArray()
                            while (r.hasNext()) {
                                r.beginArray()
                                val x = r.nextInt(); val y = r.nextInt(); val t = r.nextLong()
                                r.endArray()
                                cells.add(VisitedCell(x, y, t))
                            }
                            r.endArray()
                        }
                        "collected" -> {
                            r.beginArray()
                            while (r.hasNext()) col.add(Collected(r.nextString()))
                            r.endArray()
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
        }
        if (grid != Grid.N) throw IOException("другая сетка клеток")
        val dao = Repo.dao
        if (replace) {
            dao.clearCells(); dao.clearCollected()
            dao.setProfile(xp, coins)
        } else {
            val cur = dao.profileOnce() ?: Profile()
            dao.setProfile(maxOf(cur.xp, xp), maxOf(cur.coins, coins))
        }
        dao.addCells(cells)
        dao.addCollectedAll(col)
        cells.size
    }
}

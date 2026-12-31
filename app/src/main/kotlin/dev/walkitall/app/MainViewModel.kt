package dev.walkitall.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.walkitall.core.Bounds
import dev.walkitall.core.Cell
import dev.walkitall.core.District
import dev.walkitall.core.LatLon
import dev.walkitall.core.Region
import dev.walkitall.core.Way
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a tap on the map does. */
sealed interface Mode {
    data object Browse : Mode
    data object PickDistrict : Mode
    data class Draw(val points: List<LatLon> = emptyList()) : Mode
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.app
    private val store = app.store

    private fun <T> fromStore(initial: T, read: () -> T): StateFlow<T> =
        store.version.mapLatest { withContext(Dispatchers.IO) { read() } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)

    val walks = fromStore(emptyList()) { store.walks().filter { it.state != Store.RECORDING } }
    val areas = fromStore(emptyList()) { store.areas() }

    /** Walked stretches, as lines. */
    val walked = fromStore(emptyList<List<LatLon>>()) {
        val timer = Diagnostics.Timer()
        store.walkedWays().flatMap { (w, iv) -> buildList { iv.forEach { s, e -> add(w.slice(s, e)) } } }
            .also { Diagnostics.log("walked roads loaded", "lines" to it.size, "ms" to timer.ms) }
    }

    /** Roads in view, whether walked or not: walked stretches are drawn over them. */
    val roads = MutableStateFlow<List<Way>>(emptyList())

    val mode = MutableStateFlow<Mode>(Mode.Browse)
    val message = MutableStateFlow<String?>(null)
    val districts = MutableStateFlow<List<District>?>(null)
    private val busy = MutableStateFlow<String?>(null)
    val status = combine(busy, app.progress) { a, b -> a ?: b }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val selectedId = MutableStateFlow<String?>(null)
    val selected = combine(areas, selectedId) { all, id -> all.find { it.id == id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init { Work.process(app) }

    fun select(id: String?) { selectedId.value = id }

    private var viewJob: Job? = null
    private var shown: Set<Cell> = emptySet()

    /** Loads the roads for the visible part of the map, downloading them when zoomed in to streets. */
    fun onView(b: Bounds, zoom: Double) {
        viewJob?.cancel()
        viewJob = viewModelScope.launch {
            if (Cell.countCovering(b) > MAX_CELLS_SHOWN) {
                shown = emptySet()
                roads.value = emptyList()
                return@launch
            }
            val cells = Cell.covering(b).toSet()
            suspend fun show() {
                val timer = Diagnostics.Timer()
                roads.value = withContext(Dispatchers.IO) { store.ways(cells) }
                shown = cells
                Diagnostics.log("visible roads loaded", "cells" to cells.size, "ways" to roads.value.size, "ms" to timer.ms)
            }
            if (cells != shown) show()
            if (zoom < DOWNLOAD_ZOOM) return@launch
            delay(800) // not while still moving about
            var fetched = false
            try {
                app.roads.ensure(cells) { _, _ -> fetched = true; busy.value = "Downloading roads" }
                if (fetched) show()
            } catch (e: IOException) {
                Diagnostics.warn("Visible roads not downloaded", e)
                message.value = if (e is java.net.UnknownHostException) "Offline: new roads can't be downloaded" else e.message
            } finally {
                if (fetched) busy.value = null
            }
        }
    }

    fun onTap(p: LatLon) {
        when (val m = mode.value) {
            Mode.Browse -> Unit
            is Mode.Draw -> mode.value = Mode.Draw(m.points + p)
            Mode.PickDistrict -> online("Looking up districts") {
                val found = app.roads.districts(p)
                if (found.isEmpty()) message.value = "OpenStreetMap has no district here" else districts.value = found
            }
        }
    }

    fun undoPoint() { (mode.value as? Mode.Draw)?.let { mode.value = Mode.Draw(it.points.dropLast(1)) } }

    fun saveDrawing(name: String) {
        val points = (mode.value as? Mode.Draw)?.points ?: return
        mode.value = Mode.Browse
        save(name, Region(listOf(points)))
    }

    fun pick(d: District) {
        districts.value = null
        mode.value = Mode.Browse
        online("Fetching the outline of ${d.name}") {
            val region = app.roads.outline(d)
            if (region == null) message.value = "The outline of ${d.name} is incomplete in OpenStreetMap" else save(d.name, region)
        }
    }

    private fun save(name: String, region: Region) {
        if (Cell.countCovering(region.bounds) > MAX_AREA_CELLS) {
            message.value = "$name is too large. Choose something up to about the size of a city."
            return
        }
        viewModelScope.launch {
            selectedId.value = withContext(Dispatchers.IO) { store.addArea(name, region) }
            Work.process(app)
        }
    }

    fun deleteArea(a: Area) = change { store.deleteArea(a.id) }
    fun deleteWalk(w: Walk) = change { store.deleteWalk(w.id, remember = true) }

    private fun change(block: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { block() }
            Work.process(app) // measures the areas again, then backs up
        }
    }

    /** Downloads an area's roads again, for when OpenStreetMap has changed. */
    fun refresh(a: Area) = online("Updating roads in ${a.name}") {
        app.roads.ensure(a.region.cells(), refresh = true) { i, n -> busy.value = "Updating roads in ${a.name} ($i of $n)" }
        withContext(Dispatchers.IO) { store.roadsRefreshed(a.region.bounds) }
        shown = emptySet()
        Work.process(app)
    }

    private fun online(what: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            busy.value = what
            try {
                block()
            } catch (e: IOException) {
                Diagnostics.warn("Request failed", e)
                message.value = if (e is java.net.UnknownHostException) "You seem to be offline" else e.message ?: "Connection failed"
            } finally {
                busy.value = null
            }
        }
    }

    private companion object {
        const val DOWNLOAD_ZOOM = 14.0
        const val MAX_CELLS_SHOWN = 40
        const val MAX_AREA_CELLS = 1500
    }
}

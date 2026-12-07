package com.lumi.agentpocket

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** UI calls are confined to Main. File operations run on IO; late edits cannot replace a newer preview. */
internal class PocketPackController(
    private val library: PocketPackLibrary,
    private val io: CoroutineDispatcher = Dispatchers.IO
) : PocketPackStudio {
    override var active by mutableStateOf<PocketPack?>(null)
        private set
    override var candidate by mutableStateOf<PocketPack?>(null)
        private set
    override var choices by mutableStateOf<List<PocketPack>>(emptyList())
        private set
    override var error by mutableStateOf<String?>(null)
        private set
    override var canUndo by mutableStateOf(false)
        private set
    @Volatile
    internal var isCatalogLoaded: Boolean = false
        private set
    private var edit = 0L
    private val mutations = Mutex()
    var beforeReplacement: (PocketPack?) -> Unit = {}

    private fun replaceActive(next: PocketPack?) {
        if (next?.digest != active?.digest) beforeReplacement(next)
        active = next
    }

    internal fun hasActiveCustomPack(): Boolean = when (library) {
        is AndroidPocketPackLibrary -> library.hasActiveCustomPack()
        is FilePocketPackLibrary -> library.hasActiveCustomPack()
        else -> active?.let { it.origin != PackOrigin.Builtin } == true
    }

    /**
     * Lightweight cold-start load: inspects `state.json` (recovering any pending adoption) without
     * unzipping/hashing builtin `.aptheme` archives unless a non-builtin pack is actually active.
     */
    suspend fun load() = mutations.withLock {
        attempt {
            val initial = withContext(io) { readInitialState() }
            replaceActive(initial.active)
            canUndo = initial.canUndo
            if (initial.active != null && initial.active.origin != PackOrigin.Builtin) {
                val installed = withContext(io) { catalog() }
                choices = installed
                isCatalogLoaded = true
            }
        }
    }

    suspend fun loadIfNeeded() = load()

    /**
     * Lazily enumerates builtins + installed packs once (when Theme Studio opens, an `.aptheme`
     * intent arrives, or a caller explicitly requests the catalog).
     */
    suspend fun ensureCatalogLoaded() = mutations.withLock {
        if (isCatalogLoaded) return@withLock
        attempt {
            val installed = withContext(io) { catalog() }
            choices = installed
            isCatalogLoaded = true
            refreshUndoAvailability()
        }
    }

    suspend fun loadCatalog() = mutations.withLock {
        attempt {
            val (installed, selected) = withContext(io) { catalog() to library.current() }
            choices = installed
            isCatalogLoaded = true
            replaceActive(selected)
            refreshUndoAvailability()
        }
    }

    override suspend fun preview(bytes: ByteArray): Boolean {
        val number = ++edit
        val parsed = try {
            withContext(io) { library.inspect(bytes) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (number == edit) error = e.localizedMessage ?: e.javaClass.simpleName
            return false
        }
        if (number != edit) return false
        candidate = parsed
        error = null
        if (!isCatalogLoaded) {
            ensureCatalogLoaded()
        }
        return true
    }

    override fun preview(pack: PocketPack) {
        edit++
        candidate = pack
        error = null
    }

    override fun cancel() {
        edit++
        candidate = null
        error = null
    }

    override suspend fun apply(): Boolean {
        val selected = candidate ?: return false
        val selectedEdit = edit
        return mutations.withLock {
            if (selectedEdit != edit) return@withLock false
            attempt {
                val nextChoices = withContext(io) { (catalog() + selected).distinctBy { it.digest } }
                withContext(io) { library.adopt(selected) }
                replaceActive(selected)
                if (edit == selectedEdit) cancel()
                choices = nextChoices
                isCatalogLoaded = true
                refreshUndoAvailability()
            }
        }
    }

    override suspend fun undo() {
        mutations.withLock {
            attempt {
                replaceActive(withContext(io) { library.restorePrevious() })
                refreshUndoAvailability()
                cancel()
            }
        }
    }

    override suspend fun builtin() {
        mutations.withLock {
            attempt {
                withContext(io) { library.restoreBuiltin() }
                replaceActive(null)
                refreshUndoAvailability()
                cancel()
            }
        }
    }

    suspend fun confirm(digest: String) = mutations.withLock {
        if (active?.digest == digest) attempt {
            withContext(io) { library.confirmDisplayed(digest) }
            refreshUndoAvailability()
        }
    }

    suspend fun recover(failedDigest: String) = mutations.withLock {
        if (active?.digest != failedDigest) return@withLock
        attempt {
            val recovered = withContext(io) {
                if (library.canUndo()) library.restorePrevious()
                else {
                    library.restoreBuiltin()
                    null
                }
            }
            replaceActive(recovered)
            refreshUndoAvailability()
            cancel()
        }
    }

    private suspend fun refreshUndoAvailability() {
        canUndo = withContext(io) { library.canUndo() }
    }

    private fun readInitialState(): PocketPackInitialState = when (library) {
        is AndroidPocketPackLibrary -> library.loadInitialState()
        is FilePocketPackLibrary -> library.loadInitialState()
        else -> {
            val selected = library.current()
            PocketPackInitialState(
                active = selected,
                canUndo = library.canUndo(),
                hasCustomPacks = selected != null && selected.origin != PackOrigin.Builtin
            )
        }
    }

    private fun catalog() = (library.builtins() + library.installed()).distinctBy { it.digest }

    private suspend fun attempt(operation: suspend () -> Unit): Boolean {
        return try {
            operation()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.localizedMessage ?: e.javaClass.simpleName
            false
        }
    }
}

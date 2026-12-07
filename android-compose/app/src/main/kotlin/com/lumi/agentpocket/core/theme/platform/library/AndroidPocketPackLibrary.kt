package com.lumi.agentpocket

import android.content.Context
import android.graphics.BitmapFactory
import com.lumi.agentpocket.core.theme.AppLanguageStore
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal data class PocketPackInitialState(
    val active: PocketPack?,
    val canUndo: Boolean,
    val hasCustomPacks: Boolean
)

internal class AndroidPocketPackLibrary(
    context: Context,
    nativeSkin: (() -> String)? = null
) : PocketPackLibrary {
    private val appContext = context.applicationContext ?: context
    private val files = androidLibrary(appContext, nativeSkin ?: { readNativeSkin(appContext) })

    internal fun hasActiveCustomPack(): Boolean = localized { files.hasActiveCustomPack() }
    internal fun loadInitialState(): PocketPackInitialState = localized { files.loadInitialState() }

    override fun inspect(bytes: ByteArray) = localized { files.inspect(bytes) }
    override fun builtins() = localized { files.builtins() }
    override fun installed() = localized { files.installed() }
    override fun current() = localized { files.current() }
    override fun adopt(pack: PocketPack) = localized { files.adopt(pack) }
    override fun confirmDisplayed(digest: String) = localized { files.confirmDisplayed(digest) }
    override fun canUndo(): Boolean = localized { files.canUndo() }
    override fun restorePrevious() = localized { files.restorePrevious() }
    override fun restoreBuiltin() = localized { files.restoreBuiltin() }

    private inline fun <T> localized(operation: () -> T): T = try {
        operation()
    } catch (failure: PackFailure) {
        throw failure.localizedBy { problem, details ->
            AppLanguageStore.localizedString(appContext, problem.resourceId, *details.toTypedArray())
        }
    }
}

internal val PackProblem.resourceId: Int
    get() = when (this) {
        PackProblem.ArchiveSize -> R.string.pocket_pack_error_archive_size
        PackProblem.ArchiveDirectory -> R.string.pocket_pack_error_archive_directory
        PackProblem.ArchiveRecord -> R.string.pocket_pack_error_archive_record
        PackProblem.UnsupportedPath -> R.string.pocket_pack_error_unsupported_path
        PackProblem.DuplicatePath -> R.string.pocket_pack_error_duplicate_path
        PackProblem.FilePathConflict -> R.string.pocket_pack_error_file_path_conflict
        PackProblem.EntryType -> R.string.pocket_pack_error_entry_type
        PackProblem.EntrySize -> R.string.pocket_pack_error_entry_size
        PackProblem.ArchiveBudget -> R.string.pocket_pack_error_archive_budget
        PackProblem.Compression -> R.string.pocket_pack_error_compression
        PackProblem.EntryIntegrity -> R.string.pocket_pack_error_entry_integrity
        PackProblem.FileMissing -> R.string.pocket_pack_error_file_missing
        PackProblem.JsonInvalid -> R.string.pocket_pack_error_json_invalid
        PackProblem.ExpectedString -> R.string.pocket_pack_error_expected_string
        PackProblem.ExpectedObject -> R.string.pocket_pack_error_expected_object
        PackProblem.ExpectedNumber -> R.string.pocket_pack_error_expected_number
        PackProblem.ExpectedArray -> R.string.pocket_pack_error_expected_array
        PackProblem.FieldValue -> R.string.pocket_pack_error_field_value
        PackProblem.FieldLimit -> R.string.pocket_pack_error_field_limit
        PackProblem.UnsupportedAbi -> R.string.pocket_pack_error_unsupported_abi
        PackProblem.AppUpdateNeeded -> R.string.pocket_pack_error_app_update_needed
        PackProblem.UnsupportedCapability -> R.string.pocket_pack_error_unsupported_capability
        PackProblem.ModulePath -> R.string.pocket_pack_error_module_path
        PackProblem.UnlistedModule -> R.string.pocket_pack_error_unlisted_module
        PackProblem.ModuleCapability -> R.string.pocket_pack_error_module_capability
        PackProblem.ImageInvalid -> R.string.pocket_pack_error_image_invalid
        PackProblem.ImageBudget -> R.string.pocket_pack_error_image_budget
        PackProblem.AssetMissing -> R.string.pocket_pack_error_asset_missing
        PackProblem.RecipeMissing -> R.string.pocket_pack_error_recipe_missing
        PackProblem.BuiltinOrigin -> R.string.pocket_pack_error_builtin_origin
        PackProblem.SignatureCoverage -> R.string.pocket_pack_error_signature_coverage
        PackProblem.SignatureDigest -> R.string.pocket_pack_error_signature_digest
        PackProblem.SignatureEncoding -> R.string.pocket_pack_error_signature_encoding
        PackProblem.SignatureDer -> R.string.pocket_pack_error_signature_der
        PackProblem.SignatureTrust -> R.string.pocket_pack_error_signature_trust
        PackProblem.PreviewChanged -> R.string.pocket_pack_error_preview_changed
        PackProblem.CatalogLimit -> R.string.pocket_pack_error_catalog_limit
        PackProblem.StorageFailed -> R.string.pocket_pack_error_storage_failed
        PackProblem.BuiltinUnavailable -> R.string.pocket_pack_error_builtin_unavailable
        PackProblem.TextureLimit -> R.string.pocket_pack_error_texture_limit
    }

private fun readNativeSkin(context: Context): String {
    val prefs = context.getSharedPreferences(APPEARANCE_MIRROR_PREFS, Context.MODE_PRIVATE)
    return normalizeSkinPreference(prefs.getString("active_skin_id", null), null)
}

private fun androidLibrary(context: Context, nativeSkin: () -> String): FilePocketPackLibrary {
    return FilePocketPackLibrary(
        directory = File(context.filesDir, "pocket-pack-library"),
        readAsset = { path -> context.assets.open(path).use { it.readPackBytes(MAX_PACK_BYTES, path) } },
        inspector = PackInspector(
            roots = {
                context.assets.open("agent-pocket-update-root.txt").bufferedReader().use { it.readText() }
            },
            imageBounds = { bytes ->
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                PackImage(options.outWidth, options.outHeight, options.outMimeType)
            },
            hostVersion = { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }
        ),
        nativeSkin = nativeSkin
    )
}

internal class FilePocketPackLibrary(
    private val directory: File,
    private val readAsset: (String) -> ByteArray,
    private val inspector: PackInspector,
    private val nativeSkin: () -> String = { builtinPaths.first() }
) : PocketPackLibrary {
    private val stateFile = File(directory, "state.json")
    private val apkArchives by lazy {
        builtinPaths.associateWith { skin ->
            val path = "pocket-themes/$skin.aptheme"
            try {
                readAsset(path)
            } catch (e: IOException) {
                failPack(PackProblem.BuiltinUnavailable, path, cause = e)
            }
        }
    }
    private var started = false

    /**
     * Fast state-only check reading `state.json` without enumerating directories or unzipping `.aptheme` archives.
     */
    internal fun hasActiveCustomPack(): Boolean = synchronized(lock) {
        val raw = readState()
        raw.pending != null || (raw.confirmed != null && !raw.confirmed.startsWith("builtin:"))
    }

    /**
     * Lightweight cold-start state loader:
     * - Reads only `state.json`.
     * - When no custom pack is active and no pending adoption needs recovery, skips all `.aptheme`
     *   unzip/SHA-256 work and directory enumeration (zero idle theme-pack tax).
     * - When a pending adoption or custom pack is present, delegates to [current] so full startup
     *   recovery, rollback, and SHA-256 verification execute identically.
     */
    internal fun loadInitialState(): PocketPackInitialState = synchronized(lock) {
        val raw = readState()
        val hasPending = raw.pending != null
        val confirmed = raw.confirmed
        val confirmedIsCustom = confirmed != null && !confirmed.startsWith("builtin:")
        val confirmedBuiltinMatchesNative =
            confirmed != null && confirmed.startsWith("builtin:") &&
                confirmed.removePrefix("builtin:") == nativeSkin()
        val previousIsCustom = raw.previous != null && !raw.previous.startsWith("builtin:")

        if (!hasPending && !confirmedIsCustom && !previousIsCustom &&
            (confirmed == null || confirmedBuiltinMatchesNative)
        ) {
            if (confirmed == null && raw.previous != null) {
                val selected = current()
                return@synchronized PocketPackInitialState(
                    active = selected,
                    canUndo = canUndo(),
                    hasCustomPacks = raw.catalog.isNotEmpty()
                )
            }
            started = true
            return@synchronized PocketPackInitialState(
                active = null,
                canUndo = raw.previous != null,
                hasCustomPacks = raw.catalog.isNotEmpty()
            )
        }

        val selected = current()
        PocketPackInitialState(
            active = selected,
            canUndo = canUndo(),
            hasCustomPacks = raw.catalog.isNotEmpty() || (selected != null && selected.origin != PackOrigin.Builtin)
        )
    }

    override fun inspect(bytes: ByteArray): PocketPack =
        inspector.inspect(bytes) { archive -> apkArchives.values.any(archive::contentEquals) }

    override fun builtins(): List<PocketPack> = builtinPaths.map(::builtin)

    override fun installed(): List<PocketPack> = synchronized(lock) {
        val state = state()
        (listOfNotNull(state.pending, state.confirmed) + state.catalog.toSortedMap().values)
            .distinct().mapNotNull(::resolve).filter { it.origin != PackOrigin.Builtin }
    }

    override fun current(): PocketPack? = synchronized(lock) {
        val state = state()
        resolve(state.pending) ?: resolveConfirmed(state)
    }

    override fun adopt(pack: PocketPack) = synchronized(lock) {
        val verified = inspect(pack.archive)
        val digest = verified.digest
        requirePack(digest == pack.digest, PackProblem.PreviewChanged)
        val state = state()
        val ref = reference(verified)
        if (state.pending == ref && resolve(ref) != null) return@synchronized
        // Capture the native selection before the host mounts an overlay on its own base skin.
        val confirmed = resolveConfirmed(state)?.let(::reference) ?: nativeSkinReference()
        val beforeAdoption = state.copy(
            confirmed = confirmed,
            previous = state.previous.takeUnless { it == confirmed }
        )
        if (confirmed == ref) {
            save(state, beforeAdoption.copy(pending = null))
            return@synchronized
        }
        val next = beforeAdoption.copy(pending = ref)
        if (verified.origin != PackOrigin.Builtin) writeAtomically(blob(digest), verified.archive)
        try {
            save(state, next)
        } catch (e: Exception) {
            if (digest !in state.references()) blob(digest).delete()
            throw e
        }
    }

    override fun confirmDisplayed(digest: String) = synchronized(lock) {
        val state = state()
        val pack = resolve(state.pending) ?: return@synchronized
        if (pack.digest != digest) return@synchronized
        val confirmed = resolveConfirmed(state)
        val catalog = if (pack.origin == PackOrigin.Builtin) state.catalog else
            state.catalog + (pack.identity.id to digest)
        val ref = reference(pack)
        val previous = confirmed?.let(::reference)?.takeUnless { it == ref }
        save(state, LibraryState(ref, previous, catalog = catalog))
    }

    override fun canUndo(): Boolean = synchronized(lock) {
        val state = state()
        state.pending != null || resolve(state.previous) != null
    }

    override fun restorePrevious(): PocketPack? = synchronized(lock) {
        val state = state()
        if (state.pending != null) {
            save(state, state.copy(pending = null))
            return@synchronized resolveConfirmed(state.copy(pending = null))
        }
        val previous = resolve(state.previous) ?: return@synchronized resolve(state.confirmed)
        save(state, state.copy(confirmed = reference(previous), previous = null))
        previous
    }

    override fun restoreBuiltin() = synchronized(lock) {
        val state = state()
        // Null selects the host's currently configured APK skin.
        save(state, LibraryState(catalog = state.catalog))
    }

    private fun state(): LibraryState {
        val state = readState()
        if (started) return state
        val confirmed = resolve(state.confirmed)
        val previous = resolve(state.previous)
        val invalid = listOfNotNull(state.confirmed.takeIf { confirmed == null },
            state.previous.takeIf { previous == null })
        val catalog = state.catalog.filterValues { it !in invalid }.toMutableMap()
        if (confirmed == null && previous != null && previous.origin != PackOrigin.Builtin) {
            catalog.putIfAbsent(previous.identity.id, previous.digest)
        }
        val recovered = if (confirmed == null) {
            LibraryState(confirmed = previous?.let(::reference), catalog = catalog)
        } else {
            LibraryState(state.confirmed, previous?.let(::reference), catalog = catalog)
        }
        save(state, recovered)
        started = true
        return recovered
    }

    private fun resolveConfirmed(state: LibraryState): PocketPack? =
        resolve(state.confirmed) ?: resolve(state.previous)

    private fun reference(pack: PocketPack): String =
        if (pack.origin == PackOrigin.Builtin) "builtin:${pack.identity.baseSkin}" else pack.digest

    private fun nativeSkinReference(): String {
        val skin = nativeSkin().takeIf { it in builtinPaths } ?: builtinPaths.first()
        return "builtin:$skin"
    }

    private fun builtin(skin: String): PocketPack =
        inspector.inspect(apkArchives.getValue(skin)) { true }.also {
            requirePack(it.identity.baseSkin == skin && it.identity.id == skin.replace('_', '-'),
                PackProblem.BuiltinUnavailable, "pocket-themes/$skin.aptheme")
        }

    private fun resolve(ref: String?): PocketPack? {
        if (ref == null) return null
        return try {
            if (ref.startsWith("builtin:")) return builtin(ref.removePrefix("builtin:"))
            val file = blob(ref)
            val bytes = file.inputStream().use { it.readPackBytes(MAX_PACK_BYTES, file.name) }
            if (bytes.packSha256() == ref) inspect(bytes) else null
        } catch (_: Exception) {
            null
        }
    }

    private fun readState(): LibraryState {
        if (!stateFile.isFile) return LibraryState()
        return try {
            val bytes = stateFile.inputStream().use { it.readPackBytes(MAX_PACK_JSON_BYTES, stateFile.name) }
            val json = parsePackJson(bytes, stateFile.name)
            fun ref(name: String) = (json.opt(name) as? String)?.takeIf {
                packDigest.matches(it) || it in builtinRefs
            }
            val entries = json.packObject("catalog", stateFile.name)
            val catalog = linkedMapOf<String, String>()
            for (id in entries.keys()) {
                val digest = entries.opt(id) as? String
                if (packId.matches(id) && digest != null && packDigest.matches(digest)) catalog[id] = digest
            }
            LibraryState(ref("confirmed"), ref("previous"), ref("pending"), catalog)
        } catch (_: Exception) {
            LibraryState()
        }
    }

    private fun save(old: LibraryState, next: LibraryState) {
        if (old == next) return
        val json = JSONObject().apply {
            put("confirmed", next.confirmed)
            put("previous", next.previous)
            put("pending", next.pending)
            put("catalog", JSONObject(next.catalog))
        }
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        requirePack(bytes.size <= MAX_PACK_JSON_BYTES, PackProblem.CatalogLimit)
        writeAtomically(stateFile, bytes)
        for (ref in old.references() - next.references()) if (packDigest.matches(ref)) blob(ref).delete()
    }

    private fun blob(digest: String) = File(directory, "$digest.aptheme")

    private fun writeAtomically(target: File, bytes: ByteArray) {
        requirePack(directory.isDirectory || directory.mkdirs(), PackProblem.StorageFailed, target.name)
        val temp = File(directory, ".write.tmp")
        try {
            FileOutputStream(temp).use {
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (e: IOException) {
            failPack(PackProblem.StorageFailed, target.name, cause = e)
        } finally {
            temp.delete()
        }
    }

    private data class LibraryState(
        val confirmed: String? = null,
        val previous: String? = null,
        val pending: String? = null,
        val catalog: Map<String, String> = emptyMap()
    ) {
        fun references() = listOfNotNull(confirmed, previous, pending).toSet() + catalog.values
    }

    private companion object {
        val lock = Any()
        val builtinPaths = listOf("liquid_glass", "paper_journal")
        val builtinRefs = builtinPaths.map { "builtin:$it" }.toSet()
    }
}

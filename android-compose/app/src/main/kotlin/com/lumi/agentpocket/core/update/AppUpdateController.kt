package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Domain controller for signed in-app OTA APK/delta updates and install permissions
 * on the unified mainline (`GET /api/app/updates/current` & SSE `appUpdate`).
 */
internal class AppUpdateController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit
) {
    @Volatile
    private var installedSignerSha256: String? = null
    @Volatile
    private var currentVersionCode: Long = 0L
    @Volatile
    private var currentVersionName: String = ""
    @Volatile
    private var packageInfoLoaded: Boolean = false
    private var lastAutoUpdateCheckMs: Long = 0L
    private var notifiedUpdateVersionCode: Long = 0L
    private val verifyingReadyApk = AtomicBoolean(false)
    private var activeDownloadJob: Job? = null

    init {
        ensurePackageInfoLoaded()
    }

    @Synchronized
    private fun ensurePackageInfoLoaded() {
        if (packageInfoLoaded) return
        val info = runCatching { AppUpdater.currentAppInfo(appContext) }.getOrNull()
        if (info != null && info.second > 0L) {
            currentVersionName = info.first
            currentVersionCode = info.second
            installedSignerSha256 = info.third
            packageInfoLoaded = true
        }
    }

    internal data class ApkVerificationBinding(
        val versionCode: Long,
        val expectedSha256: String,
        val apkPath: String,
        val fileLength: Long,
        val fileLastModified: Long
    )

    internal companion object {
        private const val KEY_DISMISSED_VC = "dismissed_update_vc"
        private const val KEY_NOTIFIED_VC = "notified_update_vc"
        private const val KEY_CACHED_MANIFEST = "cached_app_update_manifest"
        private const val KEY_HIGHEST_SIGNED_VC = "highest_signed_update_version"
        private const val KEY_REJECTED_DELTA = "rejected_update_delta"

        internal fun matchesVerificationBinding(
            binding: ApkVerificationBinding,
            currentState: AppUpdater.AppUpdateUiState,
            currentFileLength: Long,
            currentFileLastModified: Long
        ): Boolean {
            val rel = currentState.availableRelease ?: return false
            if (rel.versionCode != binding.versionCode) return false
            if (!rel.sha256.equals(binding.expectedSha256, ignoreCase = true)) return false
            if (currentState.downloadedApkPath != binding.apkPath) return false
            if (currentFileLength != binding.fileLength || currentFileLastModified != binding.fileLastModified) return false
            return true
        }

        internal fun applyVerificationFailureIfMatched(
            binding: ApkVerificationBinding,
            currentState: AppUpdater.AppUpdateUiState,
            currentFileLength: Long,
            currentFileLastModified: Long,
            errorMessage: String
        ): Pair<AppUpdater.AppUpdateUiState, Boolean> {
            if (!matchesVerificationBinding(
                    binding = binding,
                    currentState = currentState,
                    currentFileLength = currentFileLength,
                    currentFileLastModified = currentFileLastModified
                )
            ) {
                return currentState to false
            }
            return currentState.copy(
                downloadedApkPath = "",
                downloadedBytes = 0L,
                errorMessage = errorMessage,
                statusMessage = errorMessage
            ) to true
        }
    }

    data class InitialUpdateState(
        val appUpdate: AppUpdater.AppUpdateUiState
    )

    private fun buildCachedAppUpdateState(): AppUpdater.AppUpdateUiState {
        val dismissedVc = store.get(KEY_DISMISSED_VC, "0").toLongOrNull() ?: 0L
        notifiedUpdateVersionCode = store.get(KEY_NOTIFIED_VC, "0").toLongOrNull() ?: 0L
        val cachedRel = runCatching {
            val raw = store.get(KEY_CACHED_MANIFEST, "")
            if (raw.isBlank()) null
            else {
                val json = JSONObject(raw)
                val m = AppUpdater.parseManifest(json)
                val ev = AppUpdater.evaluateRelease(
                    release = m,
                    currentPackageName = appContext.packageName,
                    currentVersionCode = currentVersionCode,
                    installedSignerSha256 = installedSignerSha256,
                    expectedChannel = AppUpdater.MAINLINE_CHANNEL
                )
                if (ev.verdict == AppUpdater.CheckVerdict.UPDATE_AVAILABLE) ev.release else null
            }
        }.getOrNull()
        return AppUpdater.AppUpdateUiState(
            currentVersionName = currentVersionName,
            currentVersionCode = currentVersionCode,
            availableRelease = cachedRel,
            totalBytes = cachedRel?.bytes ?: 0L,
            dismissedVersionCode = dismissedVc
        )
    }

    fun loadInitialState(): InitialUpdateState {
        ensurePackageInfoLoaded()
        return InitialUpdateState(appUpdate = buildCachedAppUpdateState())
    }

    fun checkIfDue(minIntervalMs: Long = 60_000L) {
        if (System.currentTimeMillis() - lastAutoUpdateCheckMs > minIntervalMs) {
            checkAppUpdate(manual = false)
        }
    }

    fun checkAppUpdate(manual: Boolean = false) {
        val cur = state.value.appUpdate
        if (cur.checking || cur.downloading) return
        lastAutoUpdateCheckMs = System.currentTimeMillis()
        val label = AppUpdater.MAINLINE_DISPLAY_LABEL
        state.update {
            it.copy(
                appUpdate = it.appUpdate.copy(
                    checking = true,
                    errorMessage = if (manual) "" else it.appUpdate.errorMessage,
                    statusMessage = if (manual) appContext.localizedString(R.string.app_update_ctrl_checking_channel, label) else it.appUpdate.statusMessage
                )
            )
        }
        scope.launch(Dispatchers.IO) {
            try {
                val res = PocketHttp.request(appContext, store, "GET", AppUpdater.UPDATES_CURRENT_PATH, null)
                applyIncomingReleaseJson(res, manual = manual, fromSse = false)
            } catch (ae: PocketHttp.ApiError) {
                val emptyChannel = ae.status == 404 || ae.code == "APP_RELEASE_NOT_FOUND"
                state.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            checking = false,
                            statusMessage = if (manual && emptyChannel) appContext.localizedString(R.string.app_update_ctrl_empty_channel, label) else it.appUpdate.statusMessage,
                            errorMessage = if (manual && !emptyChannel) (ae.message ?: appContext.localizedString(R.string.app_update_ctrl_check_failed)) else ""
                        )
                    )
                }
                if (manual) showToast(
                    if (emptyChannel) appContext.localizedString(R.string.app_update_ctrl_empty_channel_toast, label)
                    else appContext.localizedString(R.string.app_update_ctrl_check_failed_toast, ae.message.orEmpty())
                )
            } catch (e: Exception) {
                state.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            checking = false,
                            errorMessage = if (manual) (e.message ?: appContext.localizedString(R.string.app_update_ctrl_network_error)) else ""
                        )
                    )
                }
                if (manual) showToast(
                    appContext.localizedString(
                        R.string.app_update_ctrl_check_failed_toast,
                        e.message ?: appContext.localizedString(R.string.app_update_ctrl_network_short)
                    )
                )
            }
        }
    }

    fun applyIncomingReleaseJson(res: JSONObject, manual: Boolean, fromSse: Boolean) {
        val incomingChannel = res.optString("channel", AppUpdater.MAINLINE_CHANNEL)
            .trim()
            .lowercase(Locale.ROOT)
            .ifBlank { AppUpdater.MAINLINE_CHANNEL }
        if (incomingChannel != AppUpdater.MAINLINE_CHANNEL) {
            return
        }
        if (fromSse) {
            scope.launch(Dispatchers.IO) {
                applyIncomingReleaseJsonOnIo(res, manual = false, fromSse = true)
            }
            return
        }
        applyIncomingReleaseJsonOnIo(res, manual = manual, fromSse = false)
    }

    private fun applyIncomingReleaseJsonOnIo(
        res: JSONObject,
        manual: Boolean,
        fromSse: Boolean
    ) {
        ensurePackageInfoLoaded()
        val cur = state.value.appUpdate
        if (cur.downloading) return
        val label = AppUpdater.MAINLINE_DISPLAY_LABEL
        val effectiveVersionCode = currentVersionCode.takeIf { it > 0L } ?: cur.currentVersionCode
        val effectiveVersionName = currentVersionName.ifBlank { cur.currentVersionName }
        val manifest = AppUpdater.parseManifest(res)
        val eval = AppUpdater.evaluateRelease(
            release = manifest,
            currentPackageName = appContext.packageName,
            currentVersionCode = effectiveVersionCode,
            installedSignerSha256 = installedSignerSha256,
            expectedChannel = AppUpdater.MAINLINE_CHANNEL
        )

        when (eval.verdict) {
            AppUpdater.CheckVerdict.UPDATE_AVAILABLE -> {
                val rel = eval.release!!
                val highest = store.get(KEY_HIGHEST_SIGNED_VC, "0").toLongOrNull() ?: 0L
                if (rel.versionCode < highest) {
                    if (!fromSse) state.update {
                        it.copy(
                            appUpdate = it.appUpdate.copy(
                                checking = false,
                                statusMessage = appContext.localizedString(R.string.app_update_ctrl_waiting_latest, label)
                            )
                        )
                    }
                    return
                }
                val offer = UpdateDelta.offer(appContext, res, rel, effectiveVersionCode)
                if (offer != null && rel.versionCode > highest) store.put(KEY_HIGHEST_SIGNED_VC, rel.versionCode.toString())
                val delta = offer?.delta?.takeUnless { it.sha256 == store.get(KEY_REJECTED_DELTA, "") }
                store.put(KEY_CACHED_MANIFEST, res.toString())
                val cachedApk = File(File(appContext.cacheDir, "app-updates"), "${AppUpdater.CACHE_FILE_PREFIX}${rel.versionCode}.apk")
                val alreadyReady = cachedApk.isFile &&
                    cachedApk.length() == rel.bytes &&
                    runCatching { PocketHttp.sha256File(cachedApk) == rel.sha256 }.getOrDefault(false) &&
                    AppUpdater.verifyDownloadedApkArchive(appContext, cachedApk, rel, installedSignerSha256) == null
                state.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            currentVersionName = effectiveVersionName,
                            currentVersionCode = effectiveVersionCode,
                            checking = false,
                            availableRelease = rel,
                            delta = delta,
                            downloadedApkPath = if (alreadyReady) cachedApk.absolutePath else "",
                            downloadedBytes = if (alreadyReady) rel.bytes else 0L,
                            totalBytes = if (alreadyReady) rel.bytes else delta?.bytes ?: rel.bytes,
                            statusMessage = if (alreadyReady) appContext.localizedString(R.string.app_update_ctrl_ready_to_install, rel.versionName) else eval.message,
                            errorMessage = ""
                        )
                    )
                }
                val shouldToastOnce = rel.versionCode > notifiedUpdateVersionCode
                if (shouldToastOnce) {
                    notifiedUpdateVersionCode = rel.versionCode
                    store.put(KEY_NOTIFIED_VC, rel.versionCode.toString())
                    showToast(appContext.localizedString(R.string.app_update_ctrl_found_update_toast, label, rel.versionName))
                } else if (manual) {
                    showToast(appContext.localizedString(R.string.app_update_ctrl_found_update_short, label, rel.versionName))
                }
            }
            AppUpdater.CheckVerdict.UP_TO_DATE -> {
                store.put(KEY_CACHED_MANIFEST, "")
                if (!fromSse) {
                    state.update {
                        it.copy(
                            appUpdate = it.appUpdate.copy(
                                checking = false,
                                availableRelease = null,
                                downloadedApkPath = "",
                                statusMessage = appContext.localizedString(R.string.app_update_ctrl_up_to_date_detail, label, effectiveVersionName),
                                errorMessage = ""
                            )
                        )
                    }
                    if (manual) showToast(appContext.localizedString(R.string.app_update_ctrl_up_to_date_toast))
                }
            }
            AppUpdater.CheckVerdict.SIGNER_MISMATCH, AppUpdater.CheckVerdict.INVALID_MANIFEST -> {
                if (!fromSse) {
                    state.update {
                        it.copy(
                            appUpdate = it.appUpdate.copy(
                                checking = false,
                                availableRelease = null,
                                errorMessage = if (manual) eval.message else "",
                                statusMessage = if (manual) eval.message else it.appUpdate.statusMessage
                            )
                        )
                    }
                    if (manual) showToast(eval.message)
                }
            }
        }
    }

    fun dismissBanner(versionCode: Long) {
        store.put(KEY_DISMISSED_VC, versionCode.toString())
        state.update { it.copy(appUpdate = it.appUpdate.copy(dismissedVersionCode = versionCode)) }
    }

    fun downloadAndInstall() {
        val upd = state.value.appUpdate
        val rel = upd.availableRelease ?: return
        if (upd.downloading) return
        val filePrefix = AppUpdater.CACHE_FILE_PREFIX

        if (upd.readyToInstall) {
            if (!verifyingReadyApk.compareAndSet(false, true)) return
            val apk = File(upd.downloadedApkPath)
            val binding = ApkVerificationBinding(
                versionCode = rel.versionCode,
                expectedSha256 = rel.sha256,
                apkPath = apk.absolutePath,
                fileLength = apk.length(),
                fileLastModified = apk.lastModified()
            )
            state.update {
                if (!matchesVerificationBinding(
                        binding = binding,
                        currentState = it.appUpdate,
                        currentFileLength = binding.fileLength,
                        currentFileLastModified = binding.fileLastModified
                    )
                ) return@update it
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        errorMessage = "",
                        statusMessage = appContext.localizedString(R.string.app_update_ctrl_verifying_apk)
                    )
                )
            }
            scope.launch {
                try {
                    val (err, postLen, postMod) = withContext(Dispatchers.IO) {
                        ensurePackageInfoLoaded()
                        val verifyErr = AppUpdater.verifyDownloadedApkArchive(appContext, apk, rel, installedSignerSha256)
                        Triple(verifyErr, apk.length(), apk.lastModified())
                    }
                    if (err != null) {
                        val shouldDeleteAndApply = matchesVerificationBinding(
                            binding = binding,
                            currentState = state.value.appUpdate,
                            currentFileLength = postLen,
                            currentFileLastModified = postMod
                        )
                        if (shouldDeleteAndApply) {
                            withContext(Dispatchers.IO) { apk.delete() }
                            var committed = false
                            state.update { cur ->
                                val (nextUpd, matched) = applyVerificationFailureIfMatched(
                                    binding = binding,
                                    currentState = cur.appUpdate,
                                    currentFileLength = postLen,
                                    currentFileLastModified = postMod,
                                    errorMessage = err
                                )
                                committed = matched
                                if (matched) cur.copy(appUpdate = nextUpd) else cur
                            }
                            if (committed) showToast(err)
                        }
                        return@launch
                    }
                    val stillMatched = matchesVerificationBinding(
                        binding = binding,
                        currentState = state.value.appUpdate,
                        currentFileLength = postLen,
                        currentFileLastModified = postMod
                    )
                    if (stillMatched) {
                        state.update { cur ->
                            if (!matchesVerificationBinding(
                                    binding = binding,
                                    currentState = cur.appUpdate,
                                    currentFileLength = postLen,
                                    currentFileLastModified = postMod
                                )
                            ) return@update cur
                            cur.copy(
                                appUpdate = cur.appUpdate.copy(
                                    errorMessage = "",
                                    statusMessage = appContext.localizedString(R.string.app_update_ctrl_verified_launching)
                                )
                            )
                        }
                        triggerSystemInstall(apk)
                    }
                } finally {
                    verifyingReadyApk.set(false)
                }
            }
            return
        }

        state.update {
            it.copy(
                appUpdate = it.appUpdate.copy(
                    downloading = true,
                    downloadedBytes = 0L,
                    totalBytes = upd.delta?.bytes ?: rel.bytes,
                    needsInstallPermission = false,
                    errorMessage = "",
                    statusMessage = appContext.localizedString(R.string.app_update_ctrl_downloading_ver, rel.versionName)
                )
            )
        }
        val job = scope.launch(Dispatchers.IO) {
            try {
                fun progress(done: Long, total: Long) {
                    ensureActive()
                    state.update {
                        it.copy(
                            appUpdate = it.appUpdate.copy(
                                downloadedBytes = done,
                                totalBytes = total,
                                statusMessage = appContext.localizedString(
                                    R.string.app_update_ctrl_downloading_bytes,
                                    AppUpdater.formatBytes(done),
                                    AppUpdater.formatBytes(total)
                                )
                            )
                        )
                    }
                }
                val base = File(appContext.applicationInfo.sourceDir)
                val selected = upd.delta?.takeIf {
                    runCatching {
                        base.isFile && base.length() <= 200L * 1024 * 1024 &&
                            PocketHttp.sha256File(base) == it.baseSha256
                    }.getOrDefault(false)
                }
                var rebuilt: File? = null
                if (selected != null) {
                    val dir = File(appContext.cacheDir, "app-updates")
                    val output = File(dir, "$filePrefix${rel.versionCode}.rebuilding.apk")
                    try {
                        val patch = PocketUpdateDownloader.downloadAppUpdate(
                            appContext, store, selected.path, selected.bytes, selected.sha256, rel.versionCode, rel.channel, ::progress
                        )
                        ensureActive()
                        try {
                            state.update {
                                it.copy(appUpdate = it.appUpdate.copy(statusMessage = appContext.localizedString(R.string.app_update_ctrl_rebuilding)))
                            }
                            UpdateDelta.rebuild(base, patch, output, rel.bytes) { ensureActive() }
                            if (output.length() != rel.bytes || PocketHttp.sha256File(output) != rel.sha256 ||
                                AppUpdater.verifyDownloadedApkArchive(appContext, output, rel, installedSignerSha256) != null) {
                                throw PocketUpdateDownloader.UpdateArtifactRejected(appContext.localizedString(R.string.app_update_ctrl_rebuild_verify_failed))
                            }
                            val target = File(dir, "$filePrefix${rel.versionCode}.apk")
                            java.nio.file.Files.move(
                                output.toPath(),
                                target.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                                java.nio.file.StandardCopyOption.ATOMIC_MOVE
                            )
                            rebuilt = target
                            patch.delete()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            patch.delete()
                            throw PocketUpdateDownloader.UpdateArtifactRejected(e.message ?: appContext.localizedString(R.string.app_update_ctrl_delta_failed))
                        }
                    } catch (_: PocketUpdateDownloader.UpdateArtifactRejected) {
                        store.put(KEY_REJECTED_DELTA, selected.sha256)
                        state.update {
                            it.copy(
                                appUpdate = it.appUpdate.copy(
                                    delta = null,
                                    downloadedBytes = 0L,
                                    totalBytes = rel.bytes,
                                    statusMessage = appContext.localizedString(R.string.app_update_ctrl_fallback_full)
                                )
                            )
                        }
                    } finally {
                        output.delete()
                    }
                }
                ensureActive()
                val apkFile = rebuilt ?: PocketUpdateDownloader.downloadAppUpdate(
                    appContext, store, rel.downloadPath, rel.bytes, rel.sha256, rel.versionCode, rel.channel, ::progress
                )
                ensureActive()
                val deliveredBytes = if (rebuilt != null) selected?.bytes ?: rel.bytes else rel.bytes
                val archiveErr = AppUpdater.verifyDownloadedApkArchive(appContext, apkFile, rel, installedSignerSha256)
                if (archiveErr != null) {
                    apkFile.delete()
                    state.update {
                        it.copy(
                            appUpdate = it.appUpdate.copy(
                                downloading = false,
                                downloadedApkPath = "",
                                errorMessage = archiveErr,
                                statusMessage = archiveErr
                            )
                        )
                    }
                    showToast(archiveErr)
                    return@launch
                }
                state.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            downloading = false,
                            downloadedBytes = deliveredBytes,
                            totalBytes = deliveredBytes,
                            downloadedApkPath = apkFile.absolutePath,
                            errorMessage = "",
                            statusMessage = appContext.localizedString(R.string.app_update_ctrl_verified_launching)
                        )
                    )
                }
                withContext(Dispatchers.Main) {
                    triggerSystemInstall(apkFile)
                }
            } catch (e: CancellationException) {
                state.update {
                    it.copy(appUpdate = it.appUpdate.copy(downloading = false))
                }
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: appContext.localizedString(R.string.app_update_ctrl_download_failed)
                state.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            downloading = false,
                            errorMessage = msg,
                            statusMessage = msg
                        )
                    )
                }
                showToast(appContext.localizedString(R.string.app_update_ctrl_download_failed_toast, msg))
            }
        }
        synchronized(this) {
            activeDownloadJob = job
        }
    }

    fun triggerSystemInstall(apkFile: File) {
        if (!AppUpdater.canInstallPackages(appContext)) {
            state.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        needsInstallPermission = true,
                        statusMessage = appContext.localizedString(R.string.app_update_ctrl_perm_guide)
                    )
                )
            }
            showToast(appContext.localizedString(R.string.app_update_ctrl_perm_toast))
            runCatching { AppUpdater.openInstallPermissionSettings(appContext) }
            return
        }
        state.update { it.copy(appUpdate = it.appUpdate.copy(needsInstallPermission = false)) }
        runCatching { AppUpdater.launchApkInstall(appContext, apkFile) }
            .onFailure { err ->
                val msg = appContext.localizedString(R.string.app_update_ctrl_installer_failed, err.message.orEmpty())
                state.update { it.copy(appUpdate = it.appUpdate.copy(errorMessage = msg)) }
                showToast(msg)
            }
    }

    fun openInstallPermissionSettings() {
        runCatching { AppUpdater.openInstallPermissionSettings(appContext) }
    }

    fun clearInstallPermissionFlagIfGranted() {
        if (state.value.appUpdate.needsInstallPermission && AppUpdater.canInstallPackages(appContext)) {
            state.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        needsInstallPermission = false,
                        statusMessage = appContext.localizedString(R.string.app_update_ctrl_perm_granted)
                    )
                )
            }
        }
    }
}

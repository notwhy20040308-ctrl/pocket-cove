package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class ApmRoleEditor(
    private val context: Context,
    private val store: PocketStore,
    private val alias: String,
    initial: ApmRoleDirectory,
) {
    var directory by mutableStateOf(initial)
        private set
    var busy by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var notice by mutableStateOf<Int?>(null)
        private set

    suspend fun reload() {
        busy = true
        ready = false
        try {
            val registry = withContext(Dispatchers.IO) { fetchProjectCoordinators(context, store) }
            directory = directory.refreshed(registry, alias)
            ready = true
            notice = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            notice = R.string.hub_contact_unavailable
        } finally {
            busy = false
        }
    }

    suspend fun save(body: JSONObject): Boolean {
        if (!ready || busy) return false
        busy = true
        notice = null
        try {
            val response = withContext(Dispatchers.IO) {
                PocketHttp.request(context, store, "POST", "/api/workbench/coordinator-roles", body)
            }
            directory = directory.updated(response)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is PocketHttp.ApiError && e.status == 409) {
                reload()
                if (ready) notice = R.string.hub_role_conflict
                return true
            }
            notice = R.string.hub_role_failed
            return false
        } finally {
            busy = false
        }
    }
}

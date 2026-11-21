package com.flectos.data.repository

import android.content.Context
import androidx.core.content.edit
import com.flectos.data.remote.SignedHttpTransport
import com.flectos.domain.model.Nip05Policy
import com.flectos.domain.model.Nip05PolicySource
import com.flectos.domain.model.Nip05PolicyState
import com.google.gson.JsonObject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Nip05PolicyRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val transport: SignedHttpTransport,
) {
    private val preferences = context.getSharedPreferences("nip05_policy_v1", Context.MODE_PRIVATE)
    fun initial(): Nip05PolicyState {
        val cached = preferences.getString("catalog", null)?.let(Nip05Policy::parse)
        return Nip05PolicyState(cached ?: Nip05Policy.EMBEDDED, if (cached == null) Nip05PolicySource.EMBEDDED else Nip05PolicySource.CACHE)
    }
    suspend fun load(): Nip05PolicyState = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url("${Nip05Repository.BASE}/api/nip05/policy").header("Accept", "application/json").get().build()
            val json = transport.execute(request, JsonObject::class.java, ::Nip05Exception).toString()
            val policy = Nip05Policy.parse(json) ?: error("Unsupported NIP-05 policy")
            preferences.edit { putString("catalog", json) }
            Nip05PolicyState(policy, Nip05PolicySource.NETWORK)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { initial() }
    }
}

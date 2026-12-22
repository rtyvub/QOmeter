package com.qometer.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import androidx.datastore.tink.AeadSerializer
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.qometer.domain.CalibrationConfig
import com.qometer.domain.SafetyConfig
import com.qometer.domain.SessionBenchmarkRecord
import com.qometer.domain.TariffConfig
import com.qometer.domain.TariffPresetId
import com.qometer.ui.theme.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

@Serializable
data class SecurePlugState(
    val plugMac: String? = null,
    val plugName: String? = null,
    val plugLabel: String = "QOmeter",
    val securityKey: String? = null,
    val lastKnownModel: String? = null,
    val calibration: CalibrationConfig = CalibrationConfig(),
    val tariff: TariffConfig = TariffConfig.forPreset(TariffPresetId.UPPCL_LMV1_URBAN),
    val safety: SafetyConfig = SafetyConfig(),
    val themeMode: ThemeMode = ThemeMode.DARK,
    val activeSession: SessionBenchmarkRecord? = null,
    val lastCompletedSession: SessionBenchmarkRecord? = null,
) {
    val isConfigured: Boolean
        get() = !plugMac.isNullOrBlank() && !securityKey.isNullOrBlank()
}

private object SecurePlugJsonSerializer : Serializer<SecurePlugState> {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val defaultValue: SecurePlugState = SecurePlugState()

    override suspend fun readFrom(input: InputStream): SecurePlugState {
        val text = input.readBytes().decodeToString()
        if (text.isBlank()) return defaultValue
        return json.decodeFromString(SecurePlugState.serializer(), text)
    }

    override suspend fun writeTo(t: SecurePlugState, output: OutputStream) {
        output.write(json.encodeToString(SecurePlugState.serializer(), t).encodeToByteArray())
    }
}

/**
 * Encrypted local store using Jetpack DataStore 1.3.0 + Tink AeadSerializer
 * backed by an Android Keystore master key (zero plaintext securityKey on disk).
 */
class SecurePlugStore(
    context: Context,
    appScope: CoroutineScope,
) {
    private val appContext = context.applicationContext

    private val aead: Aead by lazy {
        AeadConfig.register()
        val keysetHandle = AndroidKeysetManager.Builder()
            .withSharedPref(appContext, KEYSET_NAME, KEYSET_PREF_FILE)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
        keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private val dataStore: DataStore<SecurePlugState> = DataStore.Builder(
        storage = FileStorage(
            serializer = AeadSerializer(
                aead = aead,
                wrappedSerializer = SecurePlugJsonSerializer,
                associatedData = ASSOCIATED_DATA,
            ),
            produceFile = { appContext.dataStoreFile(DATASTORE_FILE_NAME) },
        ),
        context = appScope.coroutineContext,
    )
        .setCorruptionHandler(ReplaceFileCorruptionHandler { SecurePlugState() })
        .build()

    val state: Flow<SecurePlugState> = dataStore.data

    val isConfigured: Flow<Boolean> = dataStore.data.map { it.isConfigured }

    suspend fun savePlugCredentials(
        mac: String,
        name: String?,
        securityKey: String,
        model: String? = null,
    ) {
        dataStore.updateData { current ->
            current.copy(
                plugMac = mac.uppercase(),
                plugName = name ?: current.plugName,
                securityKey = securityKey,
                lastKnownModel = model ?: current.lastKnownModel,
            )
        }
    }

    suspend fun clearPlugCredentials() {
        dataStore.updateData { current ->
            current.copy(
                plugMac = null,
                plugName = null,
                securityKey = null,
                lastKnownModel = null,
            )
        }
    }

    suspend fun updateTariff(transform: (TariffConfig) -> TariffConfig) {
        dataStore.updateData { it.copy(tariff = transform(it.tariff)) }
    }

    suspend fun updateTariff(tariff: TariffConfig) {
        dataStore.updateData { it.copy(tariff = tariff) }
    }

    suspend fun updateSafety(transform: (SafetyConfig) -> SafetyConfig) {
        dataStore.updateData { it.copy(safety = transform(it.safety)) }
    }

    suspend fun updateSafety(safety: SafetyConfig) {
        dataStore.updateData { it.copy(safety = safety) }
    }

    suspend fun updateCalibration(transform: (CalibrationConfig) -> CalibrationConfig) {
        dataStore.updateData { it.copy(calibration = transform(it.calibration)) }
    }

    suspend fun updateCalibration(calibration: CalibrationConfig) {
        dataStore.updateData { it.copy(calibration = calibration) }
    }

    suspend fun updatePlugLabel(label: String) {
        val cleaned = label.trim().ifEmpty { "QOmeter" }
        dataStore.updateData { it.copy(plugLabel = cleaned) }
    }

    suspend fun updateThemeMode(themeMode: ThemeMode) {
        dataStore.updateData { it.copy(themeMode = themeMode) }
    }

    suspend fun updateSessions(
        transform: (active: SessionBenchmarkRecord?, lastCompleted: SessionBenchmarkRecord?) -> Pair<SessionBenchmarkRecord?, SessionBenchmarkRecord?>,
    ) {
        dataStore.updateData { cur ->
            val (nextActive, nextLast) = transform(cur.activeSession, cur.lastCompletedSession)
            cur.copy(activeSession = nextActive, lastCompletedSession = nextLast)
        }
    }

    private companion object {
        const val KEYSET_NAME = "qometer_tink_keyset"
        const val KEYSET_PREF_FILE = "qometer_tink_prefs"
        const val MASTER_KEY_URI = "android-keystore://qometer_master_key"
        const val DATASTORE_FILE_NAME = "secure_plug_state.pb"
        val ASSOCIATED_DATA = "com.qometer.secure_plug_state.v1".encodeToByteArray()
    }
}

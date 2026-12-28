package de.nulide.findmydevice.devices

import android.content.Context
import com.google.gson.Gson
import de.nulide.findmydevice.crypto.CryptoV2
import de.nulide.findmydevice.crypto.DataBlobType
import de.nulide.findmydevice.crypto.EncryptedDataBlob
import de.nulide.findmydevice.crypto.LongTermKeys
import de.nulide.findmydevice.data.FmdLocation
import de.nulide.findmydevice.data.Settings
import de.nulide.findmydevice.data.SettingsRepository
import de.nulide.findmydevice.net.ACCESS_TOKEN_VALIDITY_SECS
import de.nulide.findmydevice.net.FMD_SERVER_PROTO_V2
import de.nulide.findmydevice.net.FmdServerApiV2Service
import de.nulide.findmydevice.net.interceptor.AuthorizationInterceptor
import de.nulide.findmydevice.net.interceptor.UserAgentInterceptor
import de.nulide.findmydevice.net.model.DataRequestResponse
import de.nulide.findmydevice.net.model.EncryptedItem
import de.nulide.findmydevice.net.model.LoginRequest
import de.nulide.findmydevice.utils.decodeBase64
import de.nulide.findmydevice.utils.encodeBase64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException

class LinkedDeviceException(val statusCode: Int, message: String) : IOException(message)

/**
 * Talks to the server on behalf of a linked phone's account.
 * Everything is encrypted and decrypted here with that account's keys.
 */
class LinkedDeviceClient(context: Context, private val username: String) {

    private val repo = LinkedDeviceRepository.getInstance(context)
    private val baseUrl = serverUrl(context)
    private val gson = Gson()

    suspend fun getLocations(since: Long = 0, limit: Int = 0): List<FmdLocation> =
        getData(DataBlobType.Location, since, limit)
            .mapNotNull { FmdLocation.decodeFromJson(it) }
            .sortedBy { it.timeMillis }

    suspend fun getLatestStatus(): DeviceStatus? =
        getData(DataBlobType.Status, 0, 1).lastOrNull()
            ?.let { runCatching { gson.fromJson(it, DeviceStatus::class.java) }.getOrNull() }

    suspend fun isOnline(): Boolean = request { it.getConnection() }.connected

    suspend fun sendCommand(command: String) {
        val blob = keys().encryptDataBlob(command.toByteArray(), DataBlobType.Command)
        val item = EncryptedItem(
            clientItemIdHex = blob.uniqueId.toHexString(),
            unixMillis = blob.unixMillis,
            ciphertext64 = blob.ciphertext.encodeBase64(),
        )
        request { it.postData(DataBlobType.Command.label, DataRequestResponse(listOf(item))) }
    }

    private fun device() = repo.get(username)
        ?: throw LinkedDeviceException(0, "$username is no longer linked")

    private fun keys() = LongTermKeys.fromMasterKey(username, device().masterKey64.decodeBase64())

    private suspend fun getData(type: DataBlobType, since: Long, limit: Int): List<String> {
        val keys = keys()
        val response = request { it.getData(type.label, since, limit) }
        return withContext(Dispatchers.Default) {
            response.items.mapNotNull { item ->
                val blob = EncryptedDataBlob(
                    uniqueId = item.clientItemIdHex.hexToByteArray(),
                    unixMillis = item.unixMillis,
                    type = type.label,
                    ciphertext = item.ciphertext64.decodeBase64(),
                )
                keys.decryptDataBlob(blob)?.decodeToString()
            }
        }
    }

    private suspend fun <T : Any> request(call: (FmdServerApiV2Service) -> Call<T>): T =
        withContext(Dispatchers.IO) {
            try {
                call(service(baseUrl, device().accessToken)).await()
            } catch (e: LinkedDeviceException) {
                if (e.statusCode != 401) throw e
                refreshToken()
                call(service(baseUrl, device().accessToken)).await()
            }
        }

    private fun refreshToken() {
        val authKey = CryptoV2.deriveAuthKey(username, device().passwordKey64.decodeBase64())
        val login = LoginRequest(username, authKey.encodeBase64(), ACCESS_TOKEN_VALIDITY_SECS)
        val token = service(baseUrl, null).login(login).await().accessToken
        repo.update(username) { it.copy(accessToken = token) }
    }

    companion object {
        /** Signs in to the other phone's account once, and remembers its keys on this phone. */
        suspend fun link(context: Context, username: String, password: String) =
            withContext(Dispatchers.IO) {
                val service = service(serverUrl(context), null)
                val salt = service.getSalt(username).await()
                if (salt.protoVersion != FMD_SERVER_PROTO_V2) {
                    throw LinkedDeviceException(0, "Unsupported account version ${salt.protoVersion}")
                }
                val hash = CryptoV2.hashPassword(username, password, salt.salt64.decodeBase64())
                val login = service.login(
                    LoginRequest(username, hash.authKey.encodeBase64(), ACCESS_TOKEN_VALIDITY_SECS)
                ).await()
                val keys = LongTermKeys.decryptMasterKey(
                    username, hash.preMasterKey, login.encMasterKey64.decodeBase64()
                ) ?: throw LinkedDeviceException(0, "Failed to decrypt the account's key")

                LinkedDeviceRepository.getInstance(context).put(
                    LinkedDevice(
                        username = username,
                        masterKey64 = keys.masterKey.encodeBase64(),
                        passwordKey64 = hash.passwordKey.encodeBase64(),
                        accessToken = login.accessToken,
                    )
                )
            }

        private fun serverUrl(context: Context): String {
            val settings = SettingsRepository.getInstance(context)
            return (settings.get(Settings.SET_FMDSERVER_URL) as String).trimEnd('/')
        }

        private val httpClient by lazy {
            OkHttpClient.Builder().addInterceptor(UserAgentInterceptor()).build()
        }

        private fun service(baseUrl: String, token: String?): FmdServerApiV2Service {
            val client = if (token == null) httpClient else {
                httpClient.newBuilder().addInterceptor(AuthorizationInterceptor(token)).build()
            }
            return Retrofit.Builder()
                .baseUrl("$baseUrl/api/v2/")
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(FmdServerApiV2Service::class.java)
        }

        private fun <T : Any> Call<T>.await(): T {
            val response = execute()
            return response.body() ?: throw LinkedDeviceException(
                response.code(),
                response.errorBody()?.string()?.trim()?.ifBlank { null } ?: "HTTP ${response.code()}"
            )
        }
    }
}

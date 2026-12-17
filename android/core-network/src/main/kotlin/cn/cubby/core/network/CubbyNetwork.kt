package cn.cubby.core.network

import android.content.Context
import cn.cubby.generated.apis.JApi
import cn.cubby.generated.models.AccountsPostRequest
import cn.cubby.generated.models.SessionsPostRequest
import cn.cubby.generated.models.VerificationCodesPostRequest
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

@Serializable
private data class ErrorBody(val code: String, val message: String)

class ApiFailure(val code: String, message: String) : Exception(message)

class CubbyNetwork(context: Context, baseUrl: String) {
    private val preferences = context.getSharedPreferences("cubby_session", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val anonymous = request.method == "POST" &&
            request.url.pathSegments.last() in setOf("verification-codes", "accounts", "sessions", "device-sessions")
        val token = preferences.getString("token", null)
        if (anonymous || token == null) chain.proceed(request)
        else chain.proceed(request.newBuilder().header("Authorization", "Bearer $token").build()).also {
            if (it.code == 401 && token == preferences.getString("token", null)) logout()
        }
    }.build()

    val retrofit: Retrofit = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
    val accounts: JApi = retrofit.create(JApi::class.java)

    fun hasSession() = preferences.contains("token")
    fun logout() = preferences.edit().remove("token").apply()

    suspend fun <T : Any> request(call: suspend () -> Response<T>): T {
        try {
            val response = call()
            if (response.isSuccessful) return response.body() ?: throw ApiFailure("EMPTY", "服务返回空结果")
            val error = response.errorBody()?.string()?.let { json.decodeFromString<ErrorBody>(it) }
            throw ApiFailure(error?.code ?: response.code().toString(), error?.message ?: "请求失败，请重试！")
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: IOException) {
            throw ApiFailure("NETWORK", "无法连接驿站，请检查网络！")
        } catch (ex: IllegalArgumentException) {
            throw ApiFailure("FORMAT", "服务响应异常，请重试！")
        }
    }

    suspend fun sendCode(mobile: String, register: Boolean) {
        val purpose = if (register) "REGISTER" else "LOGIN"
        request { accounts.verificationCodesPost(VerificationCodesPostRequest(mobile, purpose)) }
    }

    suspend fun login(mobile: String, code: String, register: Boolean) {
        val session = request {
            if (register) accounts.accountsPost(AccountsPostRequest(mobile, code))
            else accounts.sessionsPost(SessionsPostRequest(mobile, code))
        }
        val token = session.accessToken ?: throw ApiFailure("UNAUTHORIZED", "请重新登录！")
        preferences.edit().putString("token", token).apply()
    }
}

package com.example.aichallenge

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.aichallenge.ui.theme.AIChallengeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class GigaChatMessage(
    val role: String,
    val content: String
)

data class GigaChatRequest(
    val model: String = "GigaChat",
    val messages: List<GigaChatMessage>,
    val stream: Boolean = false,
    val repetition_penalty: Int = 1
)

val insecureTrustManagers = arrayOf<TrustManager>(object : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {}
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {}
    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
})

val insecureSSLContext = SSLContext.getInstance("TLS").apply {
    init(null, insecureTrustManagers, SecureRandom())
}

fun getUnsafeSSLContext(): Pair<SSLSocketFactory, javax.net.ssl.HostnameVerifier> {
    val sslContext = SSLContext.getInstance("TLS")
    sslContext.init(null, insecureTrustManagers, SecureRandom())
    val verifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
    return Pair(sslContext.socketFactory, verifier)
}

class MainViewModel : androidx.lifecycle.ViewModel() {
    var userMessage by mutableStateOf("")
        private set
    var responseText by mutableStateOf("")
        private set
    var isLoading by mutableStateOf(false)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set
    
    var cachedAccessToken: String? = null
        private set
    var tokenExpiresAt: Long = 0
        private set

    fun onUserMessageChange(message: String) {
        userMessage = message
    }

    suspend fun getAccessToken(authorizationKey: String): String {
        val currentTime = System.currentTimeMillis()
        if (cachedAccessToken != null && tokenExpiresAt > currentTime + 60000) {
            return cachedAccessToken!!
        }
        
        return withContext(Dispatchers.IO) {
            val (socketFactory, hostnameVerifier) = getUnsafeSSLContext()
            val url = URL("https://ngw.devices.sberbank.ru:9443/api/v2/oauth")
            val connection = url.openConnection() as javax.net.ssl.HttpsURLConnection
            connection.sslSocketFactory = socketFactory
            connection.hostnameVerifier = hostnameVerifier
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("RqUID", UUID.randomUUID().toString())
            connection.setRequestProperty("Authorization", "Basic $authorizationKey")
            connection.doOutput = true
            
            val postData = "scope=GIGACHAT_API_PERS"
            connection.outputStream.use { it.write(postData.toByteArray()) }
            
            val responseCode = connection.responseCode
            val responseText = if (responseCode == 200) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                val errorText = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $responseCode - No error body"
                throw Exception("OAuth failed: HTTP $responseCode - $errorText")
            }
            connection.disconnect()
            
            val jsonResponse = org.json.JSONObject(responseText)
            val accessToken = jsonResponse.getString("access_token")
            val expiresAt = jsonResponse.getLong("expires_at")
            
            cachedAccessToken = accessToken
            tokenExpiresAt = expiresAt
            
            accessToken
        }
    }

    suspend fun sendMessage(authorizationKey: String) {
        isLoading = true
        errorMessage = null
        try {
            responseText = ""
            val accessToken = getAccessToken(authorizationKey)
            
            withContext(Dispatchers.IO) {
                val request = GigaChatRequest(
                    messages = listOf(GigaChatMessage(role = "user", content = userMessage))
                )
                
                val (socketFactory, hostnameVerifier) = getUnsafeSSLContext()
                val url = URL("https://gigachat.devices.sberbank.ru/api/v1/chat/completions")
                val connection = url.openConnection() as javax.net.ssl.HttpsURLConnection
                connection.sslSocketFactory = socketFactory
                connection.hostnameVerifier = hostnameVerifier
                connection.requestMethod = "POST"
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("Authorization", "Bearer $accessToken")
                connection.doOutput = true
                
                val jsonRequest = """
                    {
                        "model": "${request.model}",
                        "messages": [{"role": "user", "content": "${request.messages[0].content.replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "")}"}],
                        "stream": ${request.stream},
                        "repetition_penalty": ${request.repetition_penalty}
                    }
                """.trimIndent()
                
                try {
                    connection.outputStream.use { it.write(jsonRequest.toByteArray()) }
                    
                    val responseCode = connection.responseCode
                    if (responseCode == 200) {
                        val response = connection.inputStream.bufferedReader().use { it.readText() }
                        val jsonResponse = org.json.JSONObject(response)
                        val content = jsonResponse.getJSONArray("choices")
                            .getJSONObject(0)
                            .getJSONObject("message")
                            .getString("content")
                        responseText = content
                    } else {
                        val errorText = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: "Unknown error"
                        errorMessage = "HTTP $responseCode: $errorText"
                    }
                } catch (e: Exception) {
                    errorMessage = "Request error: ${e::class.simpleName} - ${e.message}"
                    e.printStackTrace()
                }
                connection.disconnect()
            }
        } catch (e: Exception) {
            val stackTrace = e.stackTraceToString()
            errorMessage = "Error: ${e::class.simpleName}\n${e.message}\n$stackTrace"
            e.printStackTrace()
        }
        isLoading = false
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AIChallengeTheme {
                val viewModel: MainViewModel = viewModel()
                
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    AgentScreen(
                        modifier = Modifier.padding(innerPadding),
                        viewModel = viewModel
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentScreen(
    modifier: Modifier = Modifier,
    viewModel: MainViewModel
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        OutlinedTextField(
            value = viewModel.userMessage,
            onValueChange = { viewModel.onUserMessageChange(it) },
            label = { Text("Ваш запрос") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 5
        )
        
        Spacer(modifier = Modifier.height(16.dp))
        
        Button(
            onClick = {
                scope.launch {
                    viewModel.sendMessage("MDE5YzZmNzQtYWFkNi03NTY1LWIwYTUtOTgxMmUyNjcwZmMxOjRiNjY5NTlmLTA0MTMtNDRmNi05NWQ1LTBlZWEwNGUyMDgxOQ==")
                }
            },
            enabled = viewModel.userMessage.isNotBlank() && !viewModel.isLoading,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (viewModel.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = MaterialTheme.colorScheme.onPrimary
                )
            } else {
                Text("Отправить")
            }
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        viewModel.errorMessage?.let { error ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = error,
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
        
        if (viewModel.responseText.isNotBlank()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = "Ответ:",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = viewModel.responseText,
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
        }
    }
}
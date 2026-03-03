package com.example.aichallenge

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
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

private const val TAG = "GigaChatAPI"

data class GigaChatMessage(
    val role: String,
    val content: String
)

data class GigaChatRequest(
    val model: String = "GigaChat",
    val messages: List<GigaChatMessage>,
    val stream: Boolean = false,
    val repetition_penalty: Float = 1.0f,
    val temperature: Float = 0.87f,
    val top_p: Float = 1.0f,
    val max_tokens: Int = 2048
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

    var model by mutableStateOf("GigaChat")
        private set
    var temperature by mutableStateOf(0.87f)
        private set
    var topP by mutableStateOf(1.0f)
        private set
    var maxTokens by mutableStateOf(2048)
        private set
    var repetitionPenalty by mutableStateOf(1.0f)
        private set

    var showSettingsDialog by mutableStateOf(false)
        private set
    
    var cachedAccessToken: String? = null
        private set
    var tokenExpiresAt: Long = 0
        private set

    fun onUserMessageChange(message: String) {
        userMessage = message
    }

    fun toggleSettingsDialog() {
        showSettingsDialog = !showSettingsDialog
    }

    fun updateModel(newModel: String) {
        model = newModel
    }

    fun updateTemperature(newTemp: Float) {
        temperature = newTemp
    }

    fun updateTopP(newTopP: Float) {
        topP = newTopP
    }

    fun updateMaxTokens(newMax: Int) {
        maxTokens = newMax
    }

    fun updateRepetitionPenalty(newPenalty: Float) {
        repetitionPenalty = newPenalty
    }

    suspend fun getAccessToken(authorizationKey: String): String {
        val currentTime = System.currentTimeMillis()
        if (cachedAccessToken != null && tokenExpiresAt > currentTime + 60000) {
            Log.d(TAG, "Using cached access token")
            return cachedAccessToken!!
        }

        Log.d(TAG, "OAuth Request started")
        val startTime = System.currentTimeMillis()
        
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
            
            val maskedAuthKey = if (authorizationKey.length > 20) {
                authorizationKey.take(10) + "..." + authorizationKey.takeLast(10)
            } else {
                "***"
            }
            Log.d(TAG, "URL: $url")
            Log.d(TAG, "Method: POST")
            Log.d(TAG, "Headers: Content-Type=application/x-www-form-urlencoded, Accept=application/json, Authorization=Basic $maskedAuthKey")
            
            val postData = "scope=GIGACHAT_API_PERS"
            Log.d(TAG, "Request body: $postData")
            connection.outputStream.use { it.write(postData.toByteArray()) }
            
            val responseCode = connection.responseCode
            Log.d(TAG, "Response code: $responseCode")
            
            val responseText = if (responseCode == 200) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                val errorText = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $responseCode - No error body"
                Log.e(TAG, "OAuth failed: HTTP $responseCode - $errorText")
                throw Exception("OAuth failed: HTTP $responseCode - $errorText")
            }
            
            Log.d(TAG, "Response: $responseText")
            connection.disconnect()
            
            val jsonResponse = org.json.JSONObject(responseText)
            val accessToken = jsonResponse.getString("access_token")
            val expiresAt = jsonResponse.getLong("expires_at")
            
            cachedAccessToken = accessToken
            tokenExpiresAt = expiresAt
            
            val duration = System.currentTimeMillis() - startTime
            Log.i(TAG, "OAuth completed in ${duration}ms")
            
            accessToken
        }
    }

    suspend fun sendMessage(authorizationKey: String) {
        isLoading = true
        errorMessage = null
        Log.d(TAG, "Chat Request started")
        Log.d(TAG, "User message: ${userMessage}")
        Log.d(TAG, "Model parameters: model=$model, temperature=$temperature, top_p=$topP, max_tokens=$maxTokens, repetition_penalty=$repetitionPenalty")
        val startTime = System.currentTimeMillis()
        
        try {
            responseText = ""
            val accessToken = getAccessToken(authorizationKey)
            
            withContext(Dispatchers.IO) {
                val request = GigaChatRequest(
                    model = model,
                    messages = listOf(GigaChatMessage(role = "user", content = userMessage)),
                    repetition_penalty = repetitionPenalty,
                    temperature = temperature,
                    top_p = topP,
                    max_tokens = maxTokens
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
                
                val maskedToken = if (accessToken.length > 20) {
                    accessToken.take(10) + "..." + accessToken.takeLast(10)
                } else {
                    "***"
                }
                Log.d(TAG, "URL: $url")
                Log.d(TAG, "Method: POST")
                Log.d(TAG, "Headers: Content-Type=application/json, Accept=application/json, Authorization=Bearer $maskedToken")
                
                val jsonRequest = """
                    {
                        "model": "${request.model}",
                        "messages": [{"role": "user", "content": "${request.messages[0].content.replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "")}"}],
                        "stream": ${request.stream},
                        "repetition_penalty": ${request.repetition_penalty},
                        "temperature": ${request.temperature},
                        "top_p": ${request.top_p},
                        "max_tokens": ${request.max_tokens}
                    }
                """.trimIndent()
                
                Log.d(TAG, "Request JSON: $jsonRequest")
                
                try {
                    connection.outputStream.use { it.write(jsonRequest.toByteArray()) }
                    
                    val responseCode = connection.responseCode
                    Log.d(TAG, "Response code: $responseCode")
                    
                    if (responseCode == 200) {
                        val response = connection.inputStream.bufferedReader().use { it.readText() }
                        Log.d(TAG, "Full response JSON: $response")
                        
                        val jsonResponse = org.json.JSONObject(response)
                        val content = jsonResponse.getJSONArray("choices")
                            .getJSONObject(0)
                            .getJSONObject("message")
                            .getString("content")
                        
                        responseText = content
                        Log.d(TAG, "Extracted content: $content")
                        
                        val duration = System.currentTimeMillis() - startTime
                        Log.i(TAG, "Chat completed in ${duration}ms")
                    } else {
                        val errorText = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: "Unknown error"
                        Log.e(TAG, "HTTP $responseCode: $errorText")
                        errorMessage = "HTTP $responseCode: $errorText"
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Request error: ${e::class.simpleName} - ${e.message}")
                    Log.e(TAG, "Stack trace: ${e.stackTraceToString()}")
                    errorMessage = "Request error: ${e::class.simpleName} - ${e.message}"
                    e.printStackTrace()
                }
                connection.disconnect()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error: ${e::class.simpleName}")
            Log.e(TAG, "Message: ${e.message}")
            Log.e(TAG, "Stack trace: ${e.stackTraceToString()}")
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

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween
        ) {
            OutlinedButton(
                onClick = { viewModel.toggleSettingsDialog() },
                enabled = !viewModel.isLoading
            ) {
                Text("Настройки")
            }

            Spacer(modifier = Modifier.width(8.dp))
        }
        
        Spacer(modifier = Modifier.height(8.dp))
        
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

        if (viewModel.showSettingsDialog) {
            SettingsDialog(
                viewModel = viewModel,
                onDismiss = { viewModel.toggleSettingsDialog() }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val models = listOf("GigaChat", "GigaChat-Pro", "GigaChat-Plus")
    var expanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Настройки модели") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = it }
                ) {
                    OutlinedTextField(
                        value = viewModel.model,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Модель") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        models.forEach { model ->
                            DropdownMenuItem(
                                text = { Text(model) },
                                onClick = {
                                    viewModel.updateModel(model)
                                    expanded = false
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Выберите версию модели ИИ для генерации ответов",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "Temperature: ${viewModel.temperature}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = viewModel.temperature,
                    onValueChange = { viewModel.updateTemperature(it) },
                    valueRange = 0f..2f,
                    steps = 19
                )

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Контроль случайности ответа. Низкие значения делают ответы более предсказуемыми и точными, высокие — более разнообразными и творческими",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "Top P: ${viewModel.topP}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = viewModel.topP,
                    onValueChange = { viewModel.updateTopP(it) },
                    valueRange = 0f..1f,
                    steps = 19
                )

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Усечение словаря. Модель рассматривает только токены с суммарной вероятностью P. Меньше P — более консервативные ответы",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = viewModel.maxTokens.toString(),
                    onValueChange = {
                        it.toIntOrNull()?.let { newTokens ->
                            if (newTokens > 0) viewModel.updateMaxTokens(newTokens)
                        }
                    },
                    label = { Text("Max Tokens") },
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Максимальная длина ответа в токенах (примерно 4 символа = 1 токен)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "Repetition Penalty: ${viewModel.repetitionPenalty}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = viewModel.repetitionPenalty,
                    onValueChange = { viewModel.updateRepetitionPenalty(it) },
                    valueRange = 1f..2f,
                    steps = 9
                )

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Штраф за повторения. Высокие значения уменьшают повтор слов и фраз в ответе",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Готово")
            }
        }
    )
}
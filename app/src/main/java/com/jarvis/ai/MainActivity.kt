package com.jarvis.ai

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { JarvisApp() }
    }
}

private data class ChatMessage(val text: String, val fromUser: Boolean)

private val httpClient = OkHttpClient.Builder()
    .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
    .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
    .build()

@Composable
private fun JarvisApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("jarvis_settings", Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var model by remember { mutableStateOf(prefs.getString("model", "gpt-4.1-mini") ?: "gpt-4.1-mini") }
    var showSettings by remember { mutableStateOf(apiKey.isBlank()) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    val messages = remember {
        mutableStateListOf(
            ChatMessage("مرحباً، أنا جارفس. كيف يمكنني مساعدتك؟", false)
        )
    }
    val scope = rememberCoroutineScope()
    val tts = remember {
        TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                // Voice language is selected when speaking.
            }
        }
    }

    DisposableEffect(Unit) { onDispose { tts.stop(); tts.shutdown() } }

    fun speak(text: String) {
        val ar = tts.setLanguage(Locale("ar"))
        if (ar == TextToSpeech.LANG_MISSING_DATA || ar == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.US)
        }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply")
    }

    val speechLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        listening = false
        val spoken = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
        if (!spoken.isNullOrBlank()) input = spoken
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث إلى جارفس")
            }
            listening = true
            speechLauncher.launch(intent)
        }
    }

    suspend fun askJarvis(question: String) {
        if (apiKey.isBlank()) {
            showSettings = true
            messages.add(ChatMessage("أدخل مفتاح API أولاً من الإعدادات.", false))
            return
        }
        busy = true
        try {
            val answer = withContext(Dispatchers.IO) {
                val payload = JSONObject().apply {
                    put("model", model.ifBlank { "gpt-4.1-mini" })
                    put("instructions", "أنت JARVIS، مساعد شخصي ذكي وودود. أجب باللغة العربية ما لم يطلب المستخدم غير ذلك. كن واضحاً ومختصراً. لا تدّع تنفيذ إجراءات على الهاتف؛ التطبيق لا ينفذ إلا الوظائف المبرمجة صراحة.")
                    put("input", question)
                    put("max_output_tokens", 700)
                }
                val request = Request.Builder()
                    .url("https://api.openai.com/v1/responses")
                    .addHeader("Authorization", "Bearer $apiKey")
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val detail = runCatching {
                            JSONObject(body).optJSONObject("error")?.optString("message")
                        }.getOrNull()
                        throw IllegalStateException(
                            detail?.takeIf { !it.isNullOrBlank() }
                                ?: "تعذر الاتصال بالخدمة (HTTP ${response.code}). تحقق من مفتاح API واسم النموذج والاتصال بالإنترنت."
                        )
                    }
                    val json = JSONObject(body)
                    val output = json.optJSONArray("output") ?: JSONArray()
                    val parts = mutableListOf<String>()
                    for (i in 0 until output.length()) {
                        val item = output.optJSONObject(i) ?: continue
                        if (item.optString("type") == "message") {
                            val content = item.optJSONArray("content") ?: continue
                            for (j in 0 until content.length()) {
                                val part = content.optJSONObject(j) ?: continue
                                if (part.optString("type") == "output_text") {
                                    parts.add(part.optString("text"))
                                }
                            }
                        }
                    }
                    parts.joinToString("\n").ifBlank { "لم يصلني رد نصي. حاول مرة أخرى." }
                }
            }
            messages.add(ChatMessage(answer, false))
            speak(answer)
        } catch (e: Exception) {
            messages.add(ChatMessage("حدث خطأ: ${e.message ?: "تعذر الاتصال"}", false))
        } finally {
            busy = false
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF35D9FF),
            background = Color(0xFF050B14),
            surface = Color(0xFF101D2B),
            onBackground = Color(0xFFEAF7FF),
            onSurface = Color(0xFFEAF7FF)
        )
    ) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color(0xFF071827), Color(0xFF03070D), Color(0xFF071827)))
            )
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("J.A.R.V.I.S", color = Color(0xFF5BE4FF), fontSize = 25.sp, fontWeight = FontWeight.Bold)
                        Text("مساعدك الذكي الشخصي", color = Color(0xFF9AB9C9), fontSize = 12.sp)
                    }
                    TextButton(onClick = { showSettings = true }) { Text("الإعدادات") }
                }

                Spacer(Modifier.height(18.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(132.dp).background(
                            Brush.radialGradient(listOf(Color(0xFF1D9FC2), Color(0xFF10344A), Color.Transparent)),
                            CircleShape
                        ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (busy) "•••" else "J", color = Color(0xFFBDF5FF), fontSize = 58.sp, fontWeight = FontWeight.Light)
                    }
                }
                Text(
                    when { busy -> "جارفس يفكر..."; listening -> "جارفس يستمع..."; else -> "أنا جاهز للمساعدة" },
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    color = Color(0xFF70DDF4), textAlign = TextAlign.Center, fontSize = 14.sp
                )

                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(messages) { message ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start) {
                            Surface(
                                color = if (message.fromUser) Color(0xFF124A63) else Color(0xFF122333),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.widthIn(max = 310.dp)
                            ) {
                                Text(message.text, Modifier.padding(12.dp), color = Color(0xFFEAF7FF), fontSize = 15.sp)
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        Modifier.weight(1f),
                        color = Color(0xFF142536),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        BasicTextField(
                            value = input,
                            onValueChange = { input = it },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                            cursorBrush = Brush.verticalGradient(listOf(Color.Cyan, Color.Cyan)),
                            decorationBox = { inner ->
                                Box {
                                    if (input.isEmpty()) Text("اكتب أمرك إلى جارفس...", color = Color.Gray)
                                    inner()
                                }
                            }
                        )
                    }
                    IconButton(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
                                putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث إلى جارفس")
                            }
                            listening = true
                            speechLauncher.launch(intent)
                        } else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }) {
                        Text("🎙", fontSize = 24.sp)
                    }
                    Button(
                        enabled = input.isNotBlank() && !busy,
                        onClick = {
                            val question = input.trim()
                            input = ""
                            messages.add(ChatMessage(question, true))
                            scope.launch { askJarvis(question) }
                        },
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                    ) { Text("إرسال") }
                }
                Text("يعمل داخل التطبيق فقط • يتطلب الإنترنت ومفتاح API", Modifier.fillMaxWidth().padding(top = 8.dp), color = Color(0xFF718A9B), fontSize = 10.sp, textAlign = TextAlign.Center)
            }

            if (showSettings) {
                AlertDialog(
                    onDismissRequest = { showSettings = false },
                    title = { Text("إعدادات JARVIS") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("مفتاح OpenAI API")
                            OutlinedTextField(
                                value = apiKey,
                                onValueChange = { apiKey = it },
                                placeholder = { Text("الصق المفتاح هنا") },
                                singleLine = true
                            )
                            Text("اسم النموذج")
                            OutlinedTextField(value = model, onValueChange = { model = it }, singleLine = true)
                            Text("تنبيه: هذا نموذج أولي يخزن المفتاح على الهاتف. لا تنشر APK يحتوي على مفتاحك.", fontSize = 12.sp)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            prefs.edit().putString("api_key", apiKey.trim()).putString("model", model.trim()).apply()
                            showSettings = false
                        }) { Text("حفظ") }
                    },
                    dismissButton = { TextButton(onClick = { showSettings = false }) { Text("إغلاق") } }
                )
            }
        }
    }
}
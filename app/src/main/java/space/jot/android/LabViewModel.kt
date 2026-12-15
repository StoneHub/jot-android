package space.jot.android

import android.app.Application
import android.os.*
import android.content.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File

enum class CleanupInputOrigin { NONE, SPEECH_RESULT, MANUAL }

data class ResultCard(val label: String, val text: String, val details: String, val evidence: String)
data class LabState(
    val busy: Boolean = false, val recording: Boolean = false, val status: String = "Load the example or record up to 30 seconds.",
    val sampleLabel: String = "No recording yet", val seconds: Float = 0f, val ready: Set<String> = emptySet(),
    val results: List<ResultCard> = emptyList(), val cleanupInput: String = "",
    val cleanupInputOrigin: CleanupInputOrigin = CleanupInputOrigin.NONE,
    val cleanupResult: ResultCard? = null, val cleanupSource: String? = null,
    val repeat: Boolean = false, val expected: String = "", val environment: String = ""
)

object LabTransitions {
    const val EXAMPLE_EXPECTED = "Please send the blue folder tomorrow morning. The meeting starts at nine thirty. Do not change the number forty two."
    private val reportJson = Json { prettyPrint = true }

    fun exampleLoaded(state: LabState, seconds: Float): LabState = state.copy(
        sampleLabel = "Example recording", seconds = seconds, results = emptyList(),
        cleanupInput = "", cleanupInputOrigin = CleanupInputOrigin.NONE, cleanupResult = null, cleanupSource = null,
        expected = EXAMPLE_EXPECTED, status = "Example loaded. Run a model or compare both."
    )

    fun recordingCaptured(state: LabState, seconds: Float): LabState = state.copy(
        recording = false, sampleLabel = "Your recording", seconds = seconds, expected = "", results = emptyList(),
        cleanupInput = "", cleanupInputOrigin = CleanupInputOrigin.NONE, cleanupResult = null, cleanupSource = null,
        status = "Recording ready. Run a model or compare both."
    )

    fun editCleanup(state: LabState, value: String): LabState = state.copy(
        cleanupInput = value,
        cleanupInputOrigin = if (value.isBlank()) CleanupInputOrigin.NONE else CleanupInputOrigin.MANUAL,
        cleanupResult = null,
        cleanupSource = null
    )

    fun selectCleanup(state: LabState, text: String): LabState = state.copy(
        cleanupInput = text,
        cleanupInputOrigin = if (text.isBlank()) CleanupInputOrigin.NONE else CleanupInputOrigin.SPEECH_RESULT,
        cleanupResult = null,
        cleanupSource = null
    )

    fun speechStarted(state: LabState): LabState {
        val preserveManual = state.cleanupInputOrigin == CleanupInputOrigin.MANUAL && state.cleanupInput.isNotBlank()
        return state.copy(
            results = emptyList(),
            cleanupInput = if (preserveManual) state.cleanupInput else "",
            cleanupInputOrigin = if (preserveManual) CleanupInputOrigin.MANUAL else CleanupInputOrigin.NONE,
            cleanupResult = null,
            cleanupSource = null
        )
    }

    fun speechResult(state: LabState, card: ResultCard): LabState {
        val transcript = card.text
        val autoFill = state.cleanupInput.isBlank() && transcript.isNotBlank()
        return state.copy(
            results = state.results + card,
            cleanupInput = if (autoFill) transcript else state.cleanupInput,
            cleanupInputOrigin = if (autoFill) CleanupInputOrigin.SPEECH_RESULT else state.cleanupInputOrigin
        )
    }

    fun cleanupStarted(state: LabState): LabState = state.copy(
        cleanupResult = null, cleanupSource = null, status = "Running Qwen3 cleanup on HTP…"
    )

    fun cleanupFinished(state: LabState, source: String, card: ResultCard): LabState =
        if (state.cleanupInput != source) state
        else state.copy(cleanupResult = card, cleanupSource = source, status = "Cleanup finished. Review it alongside the original.")

    fun report(state: LabState, device: String): String = reportJson.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("device", device)
            put("sample", state.sampleLabel)
            put("seconds", state.seconds)
            put("environment", state.environment)
            putJsonArray("results") {
                state.results.forEach { r ->
                    addJsonObject {
                        put("model", r.label)
                        put("text", r.text)
                        put("timings", r.details)
                        put("hardware", r.evidence)
                    }
                }
            }
            val cleanup = state.cleanupResult
            val source = state.cleanupSource
            if (cleanup != null && source != null && source == state.cleanupInput) {
                putJsonObject("cleanup") {
                    put("source", source)
                    put("text", cleanup.text)
                    put("timings", cleanup.details)
                    put("hardware", cleanup.evidence)
                }
            }
        }
    )
}

object WordScore {
    fun errorRate(expected: String, actual: String): String {
        fun words(s: String) = Regex("[\\p{L}\\p{N}']+").findAll(s.lowercase()).map { it.value }.toList()
        val a = words(expected); val b = words(actual)
        if (a.isEmpty()) return ""
        var prior = IntArray(b.size + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.size + 1); next[0] = i + 1
            for (j in b.indices) next[j + 1] = minOf(next[j] + 1, prior[j + 1] + 1, prior[j] + if (a[i] == b[j]) 0 else 1)
            prior = next
        }
        return "Word error rate: %.1f%%".format(100.0 * prior.last() / a.size)
    }
}

class LabViewModel(app: Application) : AndroidViewModel(app) {
    private val files = ModelFiles(app)
    private val mutable = MutableStateFlow(LabState())
    val state = mutable.asStateFlow()
    @Volatile private var sample: FloatArray? = null
    private val recorder = SampleRecorder(app)
    private var cleaner: CleanupNpu? = null
    @Volatile private var cleared = false
    init { refreshReady(); environment() }
    private fun update(change: (LabState) -> LabState) = mutable.update(change)
    fun refreshReady() { update { it.copy(ready = (ModelCatalog.speech + ModelCatalog.cleanup).filter(files::ready).map { m -> m.id }.toSet()) } }
    fun editCleanup(value: String) { update { LabTransitions.editCleanup(it, value) } }
    fun selectCleanup(text: String) { update { LabTransitions.selectCleanup(it, text) } }
    fun editExpected(value: String) { update { it.copy(expected = value) } }
    fun repeat(value: Boolean) { update { it.copy(repeat = value) } }
    private fun operation(action: suspend () -> Unit) {
        if (state.value.busy || state.value.recording) return
        update { it.copy(busy = true) }
        viewModelScope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (e: Throwable) { update { it.copy(status = "Could not complete: ${e.message ?: e.javaClass.simpleName}") } }
            finally {
                // Native generation can finish after coroutine cancellation; destroy it
                // only after this operation has returned from the vendor runtime.
                withContext(NonCancellable) {
                    val dispose = if (cleared) cleaner.also { cleaner = null } else null
                    refreshReady(); environment(); update { it.copy(busy = false) }
                    if (dispose != null) withContext(Dispatchers.IO) { dispose.close() }
                }
            }
        }
    }
    fun prepare() = operation {
        require(Build.SOC_MODEL.uppercase().startsWith("SM8850")) { "These compiled models target SM8850; found ${Build.SOC_MODEL}." }
        withContext(Dispatchers.IO) { (ModelCatalog.speech + ModelCatalog.cleanup).forEach { model -> files.download(model) { message -> update { it.copy(status = message) } } } }
        update { it.copy(status = "All three models are ready. Inference works offline.") }
    }
    fun example() = operation {
        val loaded = withContext(Dispatchers.IO) { PcmWave.decode(getApplication<Application>().assets.open("reference.wav").use { it.readBytes() }) }
        sample = loaded
        update { LabTransitions.exampleLoaded(it, loaded.size / 16000f) }
    }
    fun record() {
        if (state.value.recording) { recorder.stop(); return }
        if (state.value.busy) return
        update { it.copy(recording = true, status = "Recording… stops automatically at 30 seconds.") }
        try {
            recorder.start { result ->
                result.fold(onSuccess = { audio ->
                    sample = audio
                    update { LabTransitions.recordingCaptured(it, audio.size / 16000f) }
                }, onFailure = { error -> update { it.copy(recording = false, status = "Recording failed: ${error.message}") } })
            }
        } catch (e: Throwable) { update { it.copy(recording = false, status = "Microphone unavailable: ${e.message}") } }
    }
    fun stopRecording() { if (state.value.recording) recorder.stop() }
    fun speech(models: List<SpeechModel>) = operation {
        val audio = checkNotNull(sample) { "Load the example or make a recording first" }
        val expected = state.value.expected; val repeats = if (state.value.repeat) 3 else 1
        update { LabTransitions.speechStarted(it) }
        withContext(Dispatchers.IO) {
            for (model in models) {
                check(files.ready(model)) { "Prepare models first" }
                update { it.copy(status = "Loading ${model.label}…") }
                WhisperNpu(getApplication(), files.speech(model)).use { engine ->
                    repeat(repeats) { index ->
                        update { it.copy(status = "Running ${model.label} ${index + 1}/$repeats…") }
                        val result = engine.transcribe(audio) { !viewModelScope.isActive }
                        val details = "${result.inferenceMs} ms inference · ${result.featureMs} ms audio prep · ${if (index == 0) result.loadMs else 0} ms load · ${result.tokens} tokens\n${WordScore.errorRate(expected, result.text)}${if (result.truncated) "\nToken limit reached; transcript may be incomplete." else ""}"
                        val card = ResultCard(model.label + if (repeats > 1) " · run ${index + 1}" else "", result.text, details, result.evidence)
                        update { LabTransitions.speechResult(it, card) }
                    }
                }
            }
        }
        update { it.copy(status = "Finished. Compare the words, then choose text for cleanup.") }
    }
    fun system() = operation {
        val audio = checkNotNull(sample) { "Load the example or make a recording first" }
        update { it.copy(status = "Running the on-device system recognizer…") }
        val start = SystemClock.elapsedRealtime(); val text = recognizeSystemSample(getApplication(), audio)
        update { it.copy(results = it.results + ResultCard("System · local baseline", text, "${SystemClock.elapsedRealtime() - start} ms · ${WordScore.errorRate(it.expected, text)}", "On-device API selected. Accelerator use is unverified; no cloud fallback."), status = "System baseline finished.") }
    }
    fun cleanup() = operation {
        val source = state.value.cleanupInput
        update { LabTransitions.cleanupStarted(it) }
        check(files.ready(ModelCatalog.cleanup)) { "Prepare models first" }
        // Vendor initialization/generation owns a native handle. Once started,
        // let its bounded generation return before disposal on activity exit.
        val result = withContext(NonCancellable + Dispatchers.IO) {
            val engine = cleaner ?: CleanupNpu(getApplication(), files.cleanup).also { cleaner = it }
            engine.clean(source)
        }
        val card = ResultCard("Qwen3 0.6B · cleanup", result.text, "${result.inferenceMs} ms inference · ${result.loadMs} ms load · ${result.tokens} tokens${result.warning?.let { w -> "\n$w" }.orEmpty()}", result.evidence)
        update { LabTransitions.cleanupFinished(it, source, card) }
    }
    private fun environment() {
        val app = getApplication<Application>()
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val thermal = (app.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
        update { it.copy(environment = "App PSS: ${Debug.getPss() / 1024} MB · Battery: ${level * 100 / maxOf(1, scale)}% / $temp°C · Thermal status: $thermal\nWhole-phone battery readings; not a measurement of this app's energy use.") }
    }
    fun report(): String = LabTransitions.report(state.value, "${Build.MODEL} / ${Build.SOC_MODEL} / Android ${Build.VERSION.RELEASE}")
    override fun onCleared() {
        cleared = true; recorder.stop()
        if (!state.value.busy) { cleaner?.close(); cleaner = null }
        super.onCleared()
    }
}

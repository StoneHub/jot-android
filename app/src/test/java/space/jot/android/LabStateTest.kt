package space.jot.android

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LabStateTest {
    private fun card(label: String, text: String) = ResultCard(label, text, "10 ms", "HTP")

    @Test fun changingRecordingClearsStaleCleanupInputAndUpdatesNextRunAndExport() {
        var state = LabTransitions.exampleLoaded(LabState(), 5.0f)
        state = LabTransitions.speechStarted(state)
        state = LabTransitions.speechResult(state, card("Whisper Base · NPU", "Example base text"))
        state = LabTransitions.cleanupStarted(state)
        state = LabTransitions.cleanupFinished(state, state.cleanupInput, card("Qwen3 0.6B · cleanup", "Example cleaned."))

        // User records a new sample: prior sample's cleanup input and results must clear.
        state = LabTransitions.recordingCaptured(state, 2.5f)
        assertEquals("Your recording", state.sampleLabel)
        assertEquals("", state.expected)
        assertEquals(emptyList<ResultCard>(), state.results)
        assertEquals("", state.cleanupInput)
        assertNull(state.cleanupResult)
        val afterRecordReport = Json.parseToJsonElement(LabTransitions.report(state, "TestDevice")).jsonObject
        assertEquals("Your recording", afterRecordReport.getValue("sample").jsonPrimitive.content)
        assertEquals(0, afterRecordReport.getValue("results").jsonArray.size)
        assertFalse("cleanup" in afterRecordReport)

        // Running speech on the new recording must seed cleanupInput with the new transcript.
        state = LabTransitions.speechStarted(state)
        state = LabTransitions.speechResult(state, card("Whisper Base · NPU", "New recording text"))
        assertEquals("New recording text", state.cleanupInput)

        state = LabTransitions.cleanupStarted(state)
        state = LabTransitions.cleanupFinished(state, state.cleanupInput, card("Qwen3 0.6B · cleanup", "New recording text."))
        val finalReport = Json.parseToJsonElement(LabTransitions.report(state, "TestDevice")).jsonObject
        val cleanup = finalReport.getValue("cleanup").jsonObject
        assertEquals("New recording text", cleanup.getValue("source").jsonPrimitive.content)
        assertEquals("New recording text.", cleanup.getValue("text").jsonPrimitive.content)
    }

    @Test fun loadingExampleClearsStaleCleanupInputFromPriorRecording() {
        var state = LabTransitions.recordingCaptured(LabState(), 3.0f)
        state = LabTransitions.speechStarted(state)
        state = LabTransitions.speechResult(state, card("Whisper Small · NPU", "Old voice memo"))
        state = LabTransitions.editCleanup(state, "Old voice memo edited")
        state = LabTransitions.cleanupStarted(state)
        state = LabTransitions.cleanupFinished(state, state.cleanupInput, card("Qwen3 0.6B · cleanup", "Old voice memo edited."))

        // Loading example must clear stale cleanupInput even if the prior recording's text was edited.
        state = LabTransitions.exampleLoaded(state, 5.2f)
        assertEquals("Example recording", state.sampleLabel)
        assertEquals(LabTransitions.EXAMPLE_EXPECTED, state.expected)
        assertEquals(emptyList<ResultCard>(), state.results)
        assertEquals("", state.cleanupInput)
        assertNull(state.cleanupResult)

        state = LabTransitions.speechStarted(state)
        state = LabTransitions.speechResult(state, card("Whisper Base · NPU", "Example transcript"))
        assertEquals("Example transcript", state.cleanupInput)
        val report = Json.parseToJsonElement(LabTransitions.report(state, "TestDevice")).jsonObject
        assertEquals("Example recording", report.getValue("sample").jsonPrimitive.content)
        assertFalse("cleanup" in report)
    }

    @Test fun switchingSpeechComparisonDoesNotReuseOldCleanupInputOrResult() {
        var state = LabTransitions.exampleLoaded(LabState(), 5.0f)
        state = LabTransitions.speechStarted(state)
        state = LabTransitions.speechResult(state, card("Whisper Base · NPU", "Base transcript"))
        state = LabTransitions.cleanupStarted(state)
        state = LabTransitions.cleanupFinished(state, state.cleanupInput, card("Qwen3 0.6B · cleanup", "Base cleaned."))

        // User runs Small on the same recording: Base's auto-seeded input and cleanup must not leak.
        state = LabTransitions.speechStarted(state)
        assertEquals("", state.cleanupInput)
        assertNull(state.cleanupResult)
        state = LabTransitions.speechResult(state, card("Whisper Small · NPU", "Small transcript"))
        assertEquals("Small transcript", state.cleanupInput)
        assertNull(state.cleanupResult)

        val smallReport = Json.parseToJsonElement(LabTransitions.report(state, "TestDevice")).jsonObject
        assertEquals(1, smallReport.getValue("results").jsonArray.size)
        assertEquals("Whisper Small · NPU", smallReport.getValue("results").jsonArray[0].jsonObject.getValue("model").jsonPrimitive.content)
        assertFalse("cleanup" in smallReport)

        // Compare both -> pick Small via "Use for cleanup" -> run Base: Small's selection must also clear.
        state = LabTransitions.speechStarted(state)
        state = LabTransitions.speechResult(state, card("Whisper Base · NPU", "Base one"))
        state = LabTransitions.speechResult(state, card("Whisper Small · NPU", "Small two"))
        assertEquals("Base one", state.cleanupInput)
        state = LabTransitions.selectCleanup(state, "Small two")
        assertEquals("Small two", state.cleanupInput)
        state = LabTransitions.cleanupStarted(state)
        state = LabTransitions.cleanupFinished(state, state.cleanupInput, card("Qwen3 0.6B · cleanup", "Small two."))

        state = LabTransitions.speechStarted(state)
        assertEquals("", state.cleanupInput)
        assertNull(state.cleanupResult)
        state = LabTransitions.speechResult(state, card("Whisper Base · NPU", "Base fresh"))
        assertEquals("Base fresh", state.cleanupInput)
        assertFalse("cleanup" in Json.parseToJsonElement(LabTransitions.report(state, "TestDevice")).jsonObject)
    }

    @Test fun manualCleanupWorkflowIsPreservedAndExportable() {
        // Standalone manual cleanup without any recording.
        var state = LabTransitions.editCleanup(LabState(), "Um please send 42")
        state = LabTransitions.cleanupStarted(state)
        state = LabTransitions.cleanupFinished(state, state.cleanupInput, card("Qwen3 0.6B · cleanup", "Please send 42."))

        val standalone = Json.parseToJsonElement(LabTransitions.report(state, "TestDevice")).jsonObject
        assertEquals("No recording yet", standalone.getValue("sample").jsonPrimitive.content)
        assertEquals(0, standalone.getValue("results").jsonArray.size)
        assertEquals("Um please send 42", standalone.getValue("cleanup").jsonObject.getValue("source").jsonPrimitive.content)
        assertEquals("Please send 42.", standalone.getValue("cleanup").jsonObject.getValue("text").jsonPrimitive.content)

        // Editing cleanup input clears the prior cleanup result so export cannot emit stale output.
        state = LabTransitions.editCleanup(state, "Um please send 43")
        assertNull(state.cleanupResult)
        assertFalse("cleanup" in Json.parseToJsonElement(LabTransitions.report(state, "TestDevice")).jsonObject)

        // Running speech on the current sample preserves manually typed cleanupInput, while clearing prior cleanupResult.
        state = LabTransitions.exampleLoaded(state, 4.0f)
        state = LabTransitions.editCleanup(state, "Manual dictation draft")
        state = LabTransitions.cleanupStarted(state)
        state = LabTransitions.cleanupFinished(state, state.cleanupInput, card("Qwen3 0.6B · cleanup", "Manual dictation draft."))
        state = LabTransitions.speechStarted(state)
        assertEquals("Manual dictation draft", state.cleanupInput)
        assertNull(state.cleanupResult)
        state = LabTransitions.speechResult(state, card("Whisper Base · NPU", "Example base"))
        assertEquals("Manual dictation draft", state.cleanupInput)

        // Clearing manual input back to blank allows the next speech run to auto-seed again.
        state = LabTransitions.editCleanup(state, "")
        state = LabTransitions.speechStarted(state)
        state = LabTransitions.speechResult(state, card("Whisper Base · NPU", "Auto seeded"))
        assertEquals("Auto seeded", state.cleanupInput)
    }

    @Test fun failedCleanupBlankTranscriptAndMismatchedSourceCannotLeakIntoReport() {
        var state = LabTransitions.editCleanup(LabState(), "Um first input")
        state = LabTransitions.cleanupStarted(state)
        state = LabTransitions.cleanupFinished(state, "Um first input", card("Qwen3 0.6B · cleanup", "First input."))

        // Starting a second cleanup clears the old result immediately so a failure leaves no stale card.
        state = LabTransitions.cleanupStarted(state)
        assertNull(state.cleanupResult)
        assertFalse("cleanup" in Json.parseToJsonElement(LabTransitions.report(state, "TestDevice")).jsonObject)

        // A cleanup result whose source does not match current cleanupInput is rejected.
        state = LabTransitions.cleanupFinished(state, "Different stale input", card("Qwen3 0.6B · cleanup", "Stale output."))
        assertNull(state.cleanupResult)

        // Even an externally inconsistent state cannot pair mismatched cleanupSource and cleanupInput in report().
        val mismatched = LabState(
            sampleLabel = "Your recording",
            cleanupInput = "Current text",
            cleanupResult = card("Qwen3 0.6B · cleanup", "Old cleaned"),
            cleanupSource = "Old text"
        )
        assertFalse("cleanup" in Json.parseToJsonElement(LabTransitions.report(mismatched, "TestDevice")).jsonObject)

        // Blank speech transcript does not seed cleanupInput; next non-blank model still can.
        var speech = LabTransitions.recordingCaptured(LabState(), 1.5f)
        speech = LabTransitions.speechStarted(speech)
        speech = LabTransitions.speechResult(speech, card("Whisper Base · NPU", "   "))
        assertEquals("", speech.cleanupInput)
        speech = LabTransitions.speechResult(speech, card("Whisper Small · NPU", "Actual words"))
        assertEquals("Actual words", speech.cleanupInput)
    }
}

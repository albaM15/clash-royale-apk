package dev.eddux.clashcapture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantUnitTest {
    @Test
    fun ringBufferRequiresAtLeastFourFrames() {
        val buffer = FrameRingBuffer()
        assertNull(buffer.snapshotFourFrames())
        buffer.push(1000L, "f0")
        buffer.push(2000L, "f1")
        buffer.push(3000L, "f2")
        assertNull(buffer.snapshotFourFrames())

        buffer.push(4000L, "f3")
        val snap = buffer.snapshotFourFrames()
        assertNotNull(snap)
        assertEquals(4000L, snap!!.first)
        assertEquals(listOf("f0", "f0", "f1", "f3"), snap.second)
    }

    @Test
    fun ringBufferSamplesExactTwoSecondIntervalsAtCapacitySeven() {
        val buffer = FrameRingBuffer()
        for (i in 0..6) {
            buffer.push((i + 1) * 1000L, "f$i")
        }
        val snap7 = buffer.snapshotFourFrames()!!
        assertEquals(7000L, snap7.first)
        assertEquals(listOf("f0", "f2", "f4", "f6"), snap7.second)

        buffer.push(8000L, "f7")
        val snap8 = buffer.snapshotFourFrames()!!
        assertEquals(8000L, snap8.first)
        assertEquals(listOf("f1", "f3", "f5", "f7"), snap8.second)

        buffer.clear()
        assertEquals(0, buffer.size())
        assertNull(buffer.snapshotFourFrames())
    }

    @Test
    fun validBaseUrlAcceptsHttpsApiGatewayAndRejectsInvalid() {
        assertTrue(AwsInferenceClient.validBaseUrl("https://ereazb2s3b.execute-api.us-east-1.amazonaws.com/dev"))
        assertTrue(AwsInferenceClient.validBaseUrl("https://ereazb2s3b.execute-api.us-east-1.amazonaws.com/dev/"))
        assertFalse(AwsInferenceClient.validBaseUrl("http://ereazb2s3b.execute-api.us-east-1.amazonaws.com/dev"))
        assertFalse(AwsInferenceClient.validBaseUrl("https://example.com/dev?foo=bar"))
        assertFalse(AwsInferenceClient.validBaseUrl("not a url"))
    }
}

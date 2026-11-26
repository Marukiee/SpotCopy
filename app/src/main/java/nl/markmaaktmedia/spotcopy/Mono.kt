package nl.markmaaktmedia.spotcopy

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Spotify's "Mono audio": left and right play the same sound. A step in the player's audio that averages the two
 * channels of every frame while [on]; it stays in the chain all the time, so switching takes effect at once (after the
 * little audio already prepared), without restarting the song. 16-bit and float sound; anything else passes untouched.
 */
@UnstableApi
class Mono : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val ok = inputAudioFormat.channelCount == 2 && (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT)
        return if (ok) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        if (!on) { out.put(inputBuffer) }
        else {
            val input = inputBuffer.order(ByteOrder.nativeOrder())
            if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
                while (input.remaining() >= 4) {
                    val m = ((input.short.toInt() + input.short.toInt()) / 2).toShort()
                    out.putShort(m); out.putShort(m)
                }
            } else {
                while (input.remaining() >= 8) {
                    val m = (input.float + input.float) / 2f
                    out.putFloat(m); out.putFloat(m)
                }
            }
            while (input.hasRemaining()) out.put(input.get())
        }
        out.flip()
    }

    companion object {
        @Volatile var on = false
    }
}

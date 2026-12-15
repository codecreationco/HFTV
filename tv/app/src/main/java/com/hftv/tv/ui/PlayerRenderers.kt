@file:OptIn(UnstableApi::class)

package com.hftv.tv.ui

import android.content.Context
import android.os.Looper
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer

/** ExoPlayer's own renderers, plus subtitles that can be moved in time and a way to ask for decoded sound. */
class PlayerRenderers(context: Context) : DefaultRenderersFactory(context) {

    /** How much later subtitles show; negative shows them earlier. Read on the playback thread. */
    @Volatile var subtitleDelayUs = 0L

    /** Sound sent to the TV still encoded (Dolby, DTS) cannot change speed; true has the box decode it instead. */
    @Volatile var decodeAudio = false

    override fun buildTextRenderers(
        context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>,
    ) {
        out += DelayedText(TextRenderer(output, outputLooper))
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink? =
        super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)?.let(::DecodedSink)

    private inner class DelayedText(text: TextRenderer) : ForwardingRenderer(text) {
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
            super.render(positionUs - subtitleDelayUs, elapsedRealtimeUs)

        // Delayed lines must not keep a finished episode open.
        override fun isEnded() = super.isEnded() || hasReadStreamToEnd()
    }

    private inner class DecodedSink(sink: AudioSink) : ForwardingAudioSink(sink) {
        private fun refused(f: Format) = decodeAudio && f.sampleMimeType != MimeTypes.AUDIO_RAW
        override fun supportsFormat(format: Format) = !refused(format) && super.supportsFormat(format)
        override fun getFormatSupport(format: Format) =
            if (refused(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)
    }
}

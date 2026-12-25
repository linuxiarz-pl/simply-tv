package io.simplytv.player

import android.net.Uri
import android.util.SparseArray
import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader

/**
 * MPEG-TS parsing that survives reception errors.
 *
 * Over-the-air streams contain damaged and missing packets. Media3's TS parser answers some of
 * them (DVB subtitles, AC-3 headers, H.264/HEVC units, adaptation fields) with a
 * RuntimeException, which ends the whole playback with ERROR_CODE_IO_UNSPECIFIED. Here only the
 * damaged piece is dropped: the elementary stream it belongs to continues with its next unit
 * and the other streams are not touched, like in a set-top box.
 *
 * Two guards: one per elementary stream ([GuardedReader]) and one around the packet parser
 * itself ([GuardedTsExtractor]). Network errors (IOException) are passed on unchanged.
 */
@OptIn(UnstableApi::class)
internal class ResilientExtractorsFactory(
    private val tsFlags: Int,
    private val timestampSearchBytes: Int,
    private val onDamaged: (Throwable) -> Unit = {},
) : ExtractorsFactory {
    // the other formats (a tvheadend profile may send Matroska) stay as they were
    private val others = DefaultExtractorsFactory()
    private var subtitles: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var transcodeText = true

    @Deprecated("Deprecated in Media3")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        transcodeText = textTrackTranscodingEnabled
        others.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        subtitles = subtitleParserFactory
        others.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun createExtractors(): Array<Extractor> = replaceTs(others.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        replaceTs(others.createExtractors(uri, responseHeaders))

    private fun replaceTs(all: Array<Extractor>): Array<Extractor> =
        Array(all.size) { i -> if (all[i].underlyingImplementation is TsExtractor) ts() else all[i] }

    fun ts(): Extractor = GuardedTsExtractor(
        TsExtractor(
            TsExtractor.MODE_SINGLE_PMT,
            if (transcodeText) 0 else TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
            subtitles,
            TimestampAdjuster(0),
            GuardedReaders(DefaultTsPayloadReaderFactory(tsFlags), onDamaged),
            timestampSearchBytes,
        ),
        onDamaged,
    )
}

/** Wraps the reader of every elementary stream in a [GuardedReader]. */
@OptIn(UnstableApi::class)
private class GuardedReaders(
    private val delegate: TsPayloadReader.Factory,
    private val onDamaged: (Throwable) -> Unit,
) : TsPayloadReader.Factory {
    override fun createInitialPayloadReaders(): SparseArray<TsPayloadReader> = delegate.createInitialPayloadReaders()

    override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? =
        delegate.createPayloadReader(streamType, esInfo)?.let { GuardedReader(it, onDamaged) }
}

@OptIn(UnstableApi::class)
private class GuardedReader(
    private val delegate: TsPayloadReader,
    private val onDamaged: (Throwable) -> Unit,
) : TsPayloadReader {
    override fun init(
        timestampAdjuster: TimestampAdjuster,
        extractorOutput: ExtractorOutput,
        idGenerator: TsPayloadReader.TrackIdGenerator,
    ) = delegate.init(timestampAdjuster, extractorOutput, idGenerator)

    override fun seek() = delegate.seek()

    override fun consume(data: ParsableByteArray, flags: Int) {
        try {
            delegate.consume(data, flags)
        } catch (e: RuntimeException) {
            drop(e)
        } catch (e: ParserException) {
            drop(e)
        }
    }

    /** Same as after lost packets: the reader ignores data up to the start of the next unit. */
    private fun drop(e: Exception) {
        onDamaged(e)
        delegate.seek()
    }
}

@OptIn(UnstableApi::class)
private class GuardedTsExtractor(
    private val delegate: TsExtractor,
    private val onDamaged: (Throwable) -> Unit,
) : Extractor {
    private var failures = 0
    private var failedAt = -1L

    override fun sniff(input: ExtractorInput) = delegate.sniff(input)
    override fun init(output: ExtractorOutput) = delegate.init(output)
    override fun seek(position: Long, timeUs: Long) = delegate.seek(position, timeUs)
    override fun release() = delegate.release()
    override fun getUnderlyingImplementation(): Extractor = delegate

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = try {
        delegate.read(input, seekPosition)
    } catch (e: RuntimeException) {
        // The packet header was read already, so the next call looks for the next sync byte.
        // The parser buffers 50 packets: more failures without reading on mean a real bug.
        if (input.position != failedAt) {
            failedAt = input.position
            failures = 0
        }
        if (++failures > MAX_FAILURES_PER_POSITION) throw e
        onDamaged(e)
        Extractor.RESULT_CONTINUE
    }

    private companion object {
        const val MAX_FAILURES_PER_POSITION = 200
    }
}

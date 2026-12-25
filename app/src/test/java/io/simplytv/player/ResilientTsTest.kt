package io.simplytv.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Random

/** Damaged DVB streams (H.264, AC-3, MP2 and DVB subtitles) must not end the playback. */
class ResilientTsTest {
    private val flags = DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
        DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
    private val search = 1_500 * 188

    /** The real DVB subtitle parser; its cues are dropped (encoding them needs Android). */
    private object Subtitles : SubtitleParser.Factory {
        val real = DefaultSubtitleParserFactory()
        override fun supportsFormat(format: Format) = real.supportsFormat(format)
        override fun getCueReplacementBehavior(format: Format) = real.getCueReplacementBehavior(format)
        override fun create(format: Format): SubtitleParser {
            val p = real.create(format)
            return object : SubtitleParser by p {
                override fun parse(
                    data: ByteArray, offset: Int, length: Int,
                    outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>,
                ) = p.parse(data, offset, length, outputOptions) {}
            }
        }
    }

    private class Source(val data: ByteArray, val failAt: Int = -1) : DataReader {
        var pos = 0
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (failAt in 0..pos) throw IOException("network")
            if (pos >= data.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, data.size - pos, 4096)
            System.arraycopy(data, pos, buffer, offset, n)
            pos += n
            return n
        }
    }

    private class Samples : ExtractorOutput {
        val list = ArrayList<String>()
        override fun track(id: Int, type: Int): TrackOutput {
            val d = DiscardingTrackOutput()
            return object : TrackOutput by d {
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                    list.add("$type $timeUs $flags $size $offset")
                }
            }
        }
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) {}
    }

    private class Result(val samples: List<String>, val error: Throwable?)

    private fun play(ex: Extractor, src: Source): Result {
        val out = Samples()
        ex.init(out)
        val input = DefaultExtractorInput(src, 0, C.LENGTH_UNSET.toLong())
        val pos = PositionHolder()
        return try {
            while (ex.read(input, pos) != Extractor.RESULT_END_OF_INPUT) Unit
            Result(out.samples(), null)
        } catch (e: Throwable) {
            Result(out.samples(), e)
        }
    }

    private fun Samples.samples() = list

    private fun plain(): Extractor = TsExtractor(
        TsExtractor.MODE_SINGLE_PMT, 0, Subtitles, TimestampAdjuster(0), DefaultTsPayloadReaderFactory(flags), search,
    )

    private var damaged = 0
    private fun resilient() =
        (ResilientExtractorsFactory(flags, search) { damaged++ }.setSubtitleParserFactory(Subtitles) as ResilientExtractorsFactory).ts()

    private fun stream() = System.getenv("TS_FILE")?.let { File(it).readBytes() } // try a recording of your own
        ?: javaClass.getResource("/dvb.ts")!!.readBytes()

    /** mode 0: wrong bytes, 1: packets missing, 2: whole payloads replaced. */
    private fun damage(src: ByteArray, mode: Int, rate: Int, seed: Int): ByteArray {
        val r = Random(seed.toLong())
        val d = src.copyOf()
        val out = ByteArrayOutputStream()
        for (k in 0 until d.size / 188) {
            val o = k * 188
            val hit = k > 40 && r.nextInt(rate) == 0
            if (hit && mode == 0) repeat(8) { d[o + 4 + r.nextInt(184)] = r.nextInt(256).toByte() }
            if (hit && mode == 2) for (i in 4..187) d[o + i] = r.nextInt(256).toByte()
            if (!(hit && mode == 1)) out.write(d, o, 188)
        }
        return out.toByteArray()
    }

    @Test
    fun cleanStreamIsParsedAsBefore() {
        val a = play(plain(), Source(stream()))
        val b = play(resilient(), Source(stream()))
        assertNull(b.error)
        assertEquals(0, damaged)
        assertTrue(a.samples.size > 100)
        // only the very last unit of a stream may differ (it has no successor that completes it)
        assertTrue(a.samples.containsAll(b.samples))
        assertTrue("${a.samples.size} / ${b.samples.size}", a.samples.size - b.samples.size <= 4)
    }

    @Test
    fun damagedStreamsPlayToTheEnd() {
        val src = stream()
        val clean = play(plain(), Source(src)).samples.size
        for (mode in 0..2) for (rate in intArrayOf(2000, 200, 40)) {
            var before = 0
            var after = 0
            var kept = 0L
            damaged = 0
            for (seed in 0 until RUNS) {
                val d = damage(src, mode, rate, seed)
                if (play(plain(), Source(d)).error != null) before++
                val r = play(resilient(), Source(d))
                if (r.error != null) after++
                kept += r.samples.size
            }
            println("mode $mode, 1 of $rate packets: ended $before → $after of $RUNS, skipped $damaged, samples kept ${100 * kept / RUNS / clean} %")
            assertEquals(0, after)
            assertTrue(kept / RUNS > clean / 3)
        }
    }

    @Test
    fun networkErrorsStillReachThePlayer() {
        val r = play(resilient(), Source(stream(), failAt = 40_000))
        assertTrue(r.error is IOException)
    }

    private companion object {
        const val RUNS = 60
    }
}

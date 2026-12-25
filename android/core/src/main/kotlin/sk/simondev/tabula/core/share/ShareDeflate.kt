package sk.simondev.tabula.core.share

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

object ShareDeflate {
    const val level = 9
    const val inflateChunk = 16_384
    const val maxInputBytes = 1 shl 30

    fun compress(input: ByteArray): ByteArray {
        if (input.size > maxInputBytes) throw ShareError.CompressionFailed
        val deflater = Deflater(level, true)
        try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(input.size / 2 + 64)
            val chunk = ByteArray(inflateChunk)
            while (!deflater.finished()) out.write(chunk, 0, deflater.deflate(chunk))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    /** Throws [ShareError.DecompressedTooLarge] as soon as the output passes [maxOutput] (a zip bomb never expands). */
    fun decompress(input: ByteArray, maxOutput: Int): ByteArray {
        if (input.isEmpty() || input.size > maxInputBytes) throw ShareError.DecompressionFailed
        val inflater = Inflater(true)
        try {
            inflater.setInput(input)
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(inflateChunk)
            while (true) {
                val produced = try {
                    inflater.inflate(chunk)
                } catch (_: DataFormatException) {
                    throw ShareError.DecompressionFailed
                }
                if (out.size() + produced > maxOutput) throw ShareError.DecompressedTooLarge
                out.write(chunk, 0, produced)
                // Strict: nothing may follow the final block.
                if (inflater.finished()) return if (inflater.remaining == 0) out.toByteArray() else throw ShareError.DecompressionFailed
                // The input ended before the stream did, or it needs a dictionary.
                if (produced == 0) throw ShareError.DecompressionFailed
            }
        } finally {
            inflater.end()
        }
    }
}

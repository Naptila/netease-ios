package me.naptila.neteaseios.channel.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Pure-Kotlin QR Code renderer (Byte mode, ECC-L, Versions 1..14, up to 458 UTF-8 bytes)
 * plus Base64 PNG decoder for image-based QR channels.
 */
internal object QrBitmapGenerator {
    private val expTable = IntArray(512)
    private val logTable = IntArray(256)

    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val ecPerBlock: Int,
        val blocksG1: Int,
        val dataG1: Int,
        val blocksG2: Int,
        val dataG2: Int,
        val alignPositions: IntArray,
    )

    private val versions = listOf(
        VersionSpec(1, 26, 7, 1, 19, 0, 0, intArrayOf()),
        VersionSpec(2, 44, 10, 1, 34, 0, 0, intArrayOf(6, 18)),
        VersionSpec(3, 70, 15, 1, 55, 0, 0, intArrayOf(6, 22)),
        VersionSpec(4, 100, 20, 1, 80, 0, 0, intArrayOf(6, 26)),
        VersionSpec(5, 134, 26, 1, 108, 0, 0, intArrayOf(6, 30)),
        VersionSpec(6, 172, 18, 2, 68, 0, 0, intArrayOf(6, 34)),
        VersionSpec(7, 196, 20, 2, 78, 0, 0, intArrayOf(6, 22, 38)),
        VersionSpec(8, 242, 24, 2, 97, 0, 0, intArrayOf(6, 24, 42)),
        VersionSpec(9, 292, 30, 2, 116, 0, 0, intArrayOf(6, 26, 46)),
        VersionSpec(10, 346, 18, 2, 68, 2, 69, intArrayOf(6, 28, 50)),
        VersionSpec(11, 404, 20, 4, 81, 0, 0, intArrayOf(6, 30, 54)),
        VersionSpec(12, 466, 24, 2, 92, 2, 93, intArrayOf(6, 32, 58)),
        VersionSpec(13, 532, 26, 4, 107, 0, 0, intArrayOf(6, 34, 62)),
        VersionSpec(14, 581, 30, 3, 115, 1, 116, intArrayOf(6, 26, 46, 66)),
    )

    init {
        var x = 1
        for (i in 0 until 255) {
            expTable[i] = x
            logTable[x] = i
            x = x shl 1
            if ((x and 256) != 0) x = x xor 285
        }
        for (i in 255 until 512) {
            expTable[i] = expTable[i - 255]
        }
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a != 0 && b != 0) expTable[logTable[a] + logTable[b]] else 0

    private fun rsGenerator(ecLen: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until ecLen) {
            val next = IntArray(poly.size + 1)
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], expTable[i])
            }
            poly = next
        }
        return poly
    }

    private fun rsRemainder(data: IntArray, ecLen: Int): IntArray {
        val gen = rsGenerator(ecLen)
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            if (factor != 0) {
                for (i in 0 until ecLen) {
                    rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
                }
            }
        }
        return rem
    }

    private fun bchFormat(data: Int): Int {
        var r = data shl 10
        for (i in 14 downTo 10) {
            if (((r shr i) and 1) != 0) {
                r = r xor (0x537 shl (i - 10))
            }
        }
        return ((data shl 10) or r) xor 0x5412
    }

    private fun bchVersion(ver: Int): Int {
        var r = ver shl 12
        for (i in 17 downTo 12) {
            if (((r shr i) and 1) != 0) {
                r = r xor (0x1F25 shl (i - 12))
            }
        }
        return (ver shl 12) or r
    }

    fun decodeBase64Image(base64: String): Bitmap? = runCatching {
        val clean = base64.substringAfter("base64,", base64)
        val bytes = Base64.decode(clean, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    fun encodeToBitmap(text: String, targetSizePx: Int = 640): Bitmap? = runCatching {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        val spec = versions.firstOrNull { v ->
            val cap = v.blocksG1 * v.dataG1 + v.blocksG2 * v.dataG2
            val hdrBits = 4 + if (v.version < 10) 8 else 16
            ceil((hdrBits + bytes.size * 8) / 8.0).toInt() <= cap
        } ?: return null

        val ver = spec.version
        val size = ver * 4 + 17
        val cap = spec.blocksG1 * spec.dataG1 + spec.blocksG2 * spec.dataG2

        val bits = ArrayList<Int>(cap * 8)
        fun pushBits(value: Int, len: Int) {
            for (i in len - 1 downTo 0) {
                bits.add((value shr i) and 1)
            }
        }
        pushBits(4, 4) // Byte mode
        pushBits(bytes.size, if (ver < 10) 8 else 16)
        for (b in bytes) pushBits(b.toInt() and 0xFF, 8)
        var term = 0
        while (term < 4 && bits.size < cap * 8) {
            bits.add(0)
            term++
        }
        while (bits.size % 8 != 0) bits.add(0)

        val codewords = ArrayList<Int>(cap)
        var bitIdx = 0
        while (bitIdx < bits.size) {
            var v = 0
            for (j in 0 until 8) {
                v = (v shl 1) or bits[bitIdx + j]
            }
            codewords.add(v)
            bitIdx += 8
        }
        var padIndex = 0
        while (codewords.size < cap) {
            codewords.add(if ((padIndex and 1) == 1) 0x11 else 0xEC)
            padIndex++
        }

        val blocks = ArrayList<IntArray>()
        val ecs = ArrayList<IntArray>()
        var offset = 0
        repeat(spec.blocksG1) {
            val slice = IntArray(spec.dataG1) { codewords[offset + it] }
            offset += spec.dataG1
            blocks.add(slice)
            ecs.add(rsRemainder(slice, spec.ecPerBlock))
        }
        repeat(spec.blocksG2) {
            val slice = IntArray(spec.dataG2) { codewords[offset + it] }
            offset += spec.dataG2
            blocks.add(slice)
            ecs.add(rsRemainder(slice, spec.ecPerBlock))
        }

        val finalData = ArrayList<Int>(spec.totalCodewords)
        val maxData = max(spec.dataG1, spec.dataG2)
        for (i in 0 until maxData) {
            for (b in blocks) {
                if (i < b.size) finalData.add(b[i])
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (e in ecs) {
                finalData.add(e[i])
            }
        }

        val mat = Array(size) { IntArray(size) }
        val reserved = Array(size) { BooleanArray(size) }

        fun setModule(r: Int, c: Int, on: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                mat[r][c] = if (on) 1 else 0
                reserved[r][c] = true
            }
        }

        fun placeFinder(r0: Int, c0: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val inBox = dr in 0..6 && dc in 0..6
                    val on = inBox && (dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4))
                    setModule(r0 + dr, c0 + dc, on)
                }
            }
        }

        placeFinder(0, 0)
        placeFinder(0, size - 7)
        placeFinder(size - 7, 0)

        for (r in spec.alignPositions) {
            for (c in spec.alignPositions) {
                if (reserved[r][c]) continue
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        setModule(r + dr, c + dc, max(abs(dr), abs(dc)) != 1)
                    }
                }
            }
        }

        for (i in 8 until size - 8) {
            setModule(6, i, (i and 1) == 0)
            setModule(i, 6, (i and 1) == 0)
        }
        for (i in 0 until 9) {
            if (!reserved[8][i]) setModule(8, i, false)
            if (!reserved[i][8]) setModule(i, 8, false)
        }
        for (i in 0 until 8) {
            setModule(8, size - 1 - i, false)
            setModule(size - 1 - i, 8, false)
        }
        setModule(size - 8, 8, true)

        if (ver >= 7) {
            val vb = bchVersion(ver)
            for (i in 0 until 18) {
                val bit = ((vb shr i) and 1) == 1
                val r = i / 3
                val c = size - 11 + (i % 3)
                setModule(r, c, bit)
                setModule(c, r, bit)
            }
        }

        var bi = 0
        var upward = true
        var col = size - 1
        while (col >= 1) {
            if (col == 6) col--
            for (step in 0 until size) {
                val r = if (upward) size - 1 - step else step
                for (d in 0..1) {
                    val c = col - d
                    if (reserved[r][c]) continue
                    val bit = if (bi < finalData.size * 8) {
                        (finalData[bi shr 3] shr (7 - (bi and 7))) and 1
                    } else {
                        0
                    }
                    bi++
                    // Mask 0: (r + c) % 2 == 0
                    mat[r][c] = bit xor if (((r + c) and 1) == 0) 1 else 0
                }
            }
            upward = !upward
            col -= 2
        }

        val fmt = bchFormat((1 shl 3) or 0) // ECC-L (01) + Mask 0 (000)
        fun fbit(i: Int): Int = (fmt shr i) and 1
        for (i in 0..5) {
            mat[8][i] = fbit(14 - i)
            mat[size - 1 - i][8] = fbit(14 - i)
        }
        mat[8][7] = fbit(8)
        mat[8][8] = fbit(7)
        mat[7][8] = fbit(6)
        for (i in 0 until 6) mat[5 - i][8] = fbit(5 - i)
        for (i in 0 until 7) mat[8][size - 1 - i] = fbit(i)
        mat[8][size - 8] = fbit(7)
        mat[size - 7][8] = fbit(8)

        val quiet = 4
        val totalModules = size + quiet * 2
        val scale = max(1, targetSizePx / totalModules)
        val outPx = totalModules * scale
        val pixels = IntArray(outPx * outPx) { Color.WHITE }

        for (r in 0 until size) {
            for (c in 0 until size) {
                if (mat[r][c] == 1) {
                    val y0 = (r + quiet) * scale
                    val x0 = (c + quiet) * scale
                    for (dy in 0 until scale) {
                        val rowStart = (y0 + dy) * outPx + x0
                        for (dx in 0 until scale) {
                            pixels[rowStart + dx] = Color.BLACK
                        }
                    }
                }
            }
        }
        Bitmap.createBitmap(pixels, outPx, outPx, Bitmap.Config.ARGB_8888)
    }.getOrNull()
}

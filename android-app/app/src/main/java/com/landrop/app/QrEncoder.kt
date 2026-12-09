package com.landrop.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

object QrEncoder {
    private val dataCap = intArrayOf(0, 19, 34, 55, 80, 108)
    private val ecCount = intArrayOf(0, 7, 10, 15, 20, 26)
    private val alignPos = intArrayOf(0, 0, 18, 22, 26, 30)

    fun renderQr(text: String, pixelSize: Int = 360): Bitmap {
        val modules = encode(text)
        val n = modules.size
        val quiet = 4
        val total = n + quiet * 2
        val scale = maxOf(1, pixelSize / total)
        val imgSize = total * scale

        val bmp = Bitmap.createBitmap(imgSize, imgSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply {
            color = Color.rgb(15, 23, 42)
            style = Paint.Style.FILL
        }
        for (r in 0 until n) {
            for (c in 0 until n) {
                if (modules[r][c]) {
                    val left = ((c + quiet) * scale).toFloat()
                    val top = ((r + quiet) * scale).toFloat()
                    canvas.drawRect(left, top, left + scale, top + scale, paint)
                }
            }
        }
        return bmp
    }

    private fun encode(text: String): Array<BooleanArray> {
        val payload = text.toByteArray(Charsets.UTF_8)
        val version = (1..5).firstOrNull { 2 + payload.size <= dataCap[it] }
            ?: throw IllegalArgumentException("Payload too long for QR V1-V5")

        val dataCw = dataCap[version]
        val ecCw = ecCount[version]

        val bits = ArrayList<Int>(dataCw * 8)
        fun appendBits(v: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((v ushr i) and 1)
        }

        appendBits(0x4, 4)
        appendBits(payload.size, 8)
        for (b in payload) appendBits(b.toInt() and 0xFF, 8)
        val term = minOf(4, dataCw * 8 - bits.size)
        appendBits(0, term)
        while (bits.size % 8 != 0) bits.add(0)

        val dataBytes = ByteArray(dataCw)
        val byteCount = bits.size / 8
        for (i in 0 until byteCount) {
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or bits[i * 8 + b]
            dataBytes[i] = v.toByte()
        }
        for (i in byteCount until dataCw) {
            dataBytes[i] = if ((i - byteCount) % 2 == 0) 0xEC.toByte() else 0x11.toByte()
        }

        val ecBytes = computeReedSolomon(dataBytes, ecCw)
        val allCodewords = dataBytes + ecBytes
        val size = version * 4 + 17

        var bestMat: Array<BooleanArray>? = null
        var bestPenalty = Int.MAX_VALUE

        for (mask in 0 until 8) {
            val isFunc = Array(size) { BooleanArray(size) }
            val mat = buildFunctionPatterns(version, size, isFunc)
            placeDataBits(mat, isFunc, size, allCodewords)
            applyMask(mat, isFunc, size, mask)
            drawFormatBits(mat, size, getFormatBitsL(mask))
            val p = penalty(mat, size)
            if (p < bestPenalty) {
                bestPenalty = p
                bestMat = mat
            }
        }
        return bestMat!!
    }

    private fun getFormatBitsL(mask: Int): Int {
        val data = (1 shl 3) or (mask and 7)
        var rem = data shl 10
        for (i in 4 downTo 0) {
            if ((rem and (1 shl (i + 10))) != 0) rem = rem xor (0x537 shl i)
        }
        return ((data shl 10) or rem) xor 0x5412
    }

    private fun computeReedSolomon(data: ByteArray, ecLen: Int): ByteArray {
        val gen = buildGeneratorPoly(ecLen)
        val rem = ByteArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() xor rem[0].toInt()) and 0xFF
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            for (i in 0 until ecLen) {
                rem[i] = (rem[i].toInt() xor gfMul(gen[i].toInt() and 0xFF, factor)).toByte()
            }
        }
        return rem
    }

    private fun buildGeneratorPoly(degree: Int): ByteArray {
        val poly = ByteArray(degree)
        poly[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                poly[j] = gfMul(poly[j].toInt() and 0xFF, root).toByte()
                if (j + 1 < degree) {
                    poly[j] = (poly[j].toInt() xor (poly[j + 1].toInt() and 0xFF)).toByte()
                }
            }
            root = gfMul(root, 2)
        }
        return poly
    }

    private fun gfMul(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z and 0xFF
    }

    private fun buildFunctionPatterns(version: Int, size: Int, isFunc: Array<BooleanArray>): Array<BooleanArray> {
        val mat = Array(size) { BooleanArray(size) }
        fun setFunc(r: Int, c: Int, dark: Boolean) {
            mat[r][c] = dark
            isFunc[r][c] = true
        }
        fun drawFinder(top: Int, left: Int) {
            for (dr in -1..7) for (dc in -1..7) {
                val r = top + dr
                val c = left + dc
                if (r in 0 until size && c in 0 until size) {
                    val dist = maxOf(kotlin.math.abs(dr - 3), kotlin.math.abs(dc - 3))
                    setFunc(r, c, dist != 2 && dist != 4)
                }
            }
        }
        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        if (version >= 2) {
            val p = alignPos[version]
            for (dr in -2..2) for (dc in -2..2) {
                val dist = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc))
                setFunc(p + dr, p + dc, dist != 1)
            }
        }
        for (i in 8 until size - 8) {
            val dark = (i % 2 == 0)
            setFunc(6, i, dark)
            setFunc(i, 6, dark)
        }
        setFunc(4 * version + 9, 8, true)

        for (i in 0 until 9) if (i != 6) {
            isFunc[8][i] = true
            isFunc[i][8] = true
        }
        for (i in 0 until 8) {
            isFunc[8][size - 1 - i] = true
            if (i < 7) isFunc[size - 1 - i][8] = true
        }
        return mat
    }

    private fun placeDataBits(mat: Array<BooleanArray>, isFunc: Array<BooleanArray>, size: Int, codewords: ByteArray) {
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                val upward = ((right + 1) and 2) == 0
                val r = if (upward) size - 1 - vert else vert
                for (j in 0 until 2) {
                    val c = right - j
                    if (!isFunc[r][c]) {
                        var bit = false
                        if (bitIdx < totalBits) {
                            bit = (((codewords[bitIdx ushr 3].toInt() and 0xFF) ushr (7 - (bitIdx and 7))) and 1) != 0
                            bitIdx++
                        }
                        mat[r][c] = bit
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(mat: Array<BooleanArray>, isFunc: Array<BooleanArray>, size: Int, mask: Int) {
        for (r in 0 until size) for (c in 0 until size) {
            if (isFunc[r][c]) continue
            val inv = when (mask) {
                0 -> (r + c) % 2 == 0
                1 -> r % 2 == 0
                2 -> c % 3 == 0
                3 -> (r + c) % 3 == 0
                4 -> ((r / 2) + (c / 3)) % 2 == 0
                5 -> ((r * c) % 2 + (r * c) % 3) == 0
                6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0
                else -> ((r + c) % 2 + (r * c) % 3) % 2 == 0
            }
            if (inv) mat[r][c] = !mat[r][c]
        }
    }

    private fun drawFormatBits(mat: Array<BooleanArray>, size: Int, bits: Int) {
        for (i in 0..5) mat[8][i] = ((bits ushr (14 - i)) and 1) != 0
        mat[8][7] = ((bits ushr 8) and 1) != 0
        mat[8][8] = ((bits ushr 7) and 1) != 0
        mat[7][8] = ((bits ushr 6) and 1) != 0
        for (i in 0..5) mat[5 - i][8] = ((bits ushr (5 - i)) and 1) != 0

        for (i in 0 until 7) mat[size - 1 - i][8] = ((bits ushr (14 - i)) and 1) != 0
        for (i in 0 until 8) mat[8][size - 8 + i] = ((bits ushr (7 - i)) and 1) != 0
    }

    private fun penalty(mat: Array<BooleanArray>, size: Int): Int {
        var p = 0
        for (r in 0 until size) {
            var run = 1
            for (c in 1 until size) {
                if (mat[r][c] == mat[r][c - 1]) {
                    run++
                    if (run == 5) p += 3 else if (run > 5) p++
                } else run = 1
            }
        }
        for (c in 0 until size) {
            var run = 1
            for (r in 1 until size) {
                if (mat[r][c] == mat[r - 1][c]) {
                    run++
                    if (run == 5) p += 3 else if (run > 5) p++
                } else run = 1
            }
        }
        for (r in 0 until size - 1) for (c in 0 until size - 1) {
            val col = mat[r][c]
            if (mat[r][c + 1] == col && mat[r + 1][c] == col && mat[r + 1][c + 1] == col) p += 3
        }
        return p
    }
}

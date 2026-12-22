package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.abs

data class QrMatrix(
    val size: Int,
    val modules: BooleanArray
) {
    fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

object QrCodeEncoder {

    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val totalCodewords: Int,
        val ecPerBlock: Int,
        val g1Blocks: Int,
        val g1DataCw: Int,
        val g2Blocks: Int,
        val g2DataCw: Int,
        val alignCoords: IntArray
    ) {
        val totalDataCodewords: Int get() = g1Blocks * g1DataCw + g2Blocks * g2DataCw
    }

    // ISO/IEC 18004 ECC Level M specs for Versions 1..12 (up to 287 UTF-8 bytes)
    private val VERSIONS = listOf(
        VersionSpec(1, 21, 26, 10, 1, 16, 0, 0, intArrayOf()),
        VersionSpec(2, 25, 44, 16, 1, 28, 0, 0, intArrayOf(6, 18)),
        VersionSpec(3, 29, 70, 26, 1, 44, 0, 0, intArrayOf(6, 22)),
        VersionSpec(4, 33, 100, 18, 2, 32, 0, 0, intArrayOf(6, 26)),
        VersionSpec(5, 37, 134, 24, 2, 43, 0, 0, intArrayOf(6, 30)),
        VersionSpec(6, 41, 172, 16, 4, 27, 0, 0, intArrayOf(6, 34)),
        VersionSpec(7, 45, 196, 18, 4, 31, 0, 0, intArrayOf(6, 22, 38)),
        VersionSpec(8, 49, 242, 22, 2, 38, 2, 39, intArrayOf(6, 24, 42)),
        VersionSpec(9, 53, 292, 22, 3, 36, 2, 37, intArrayOf(6, 26, 46)),
        VersionSpec(10, 57, 346, 26, 4, 43, 1, 44, intArrayOf(6, 28, 50)),
        VersionSpec(11, 61, 404, 30, 1, 50, 4, 51, intArrayOf(6, 30, 54)),
        VersionSpec(12, 65, 466, 22, 6, 36, 2, 37, intArrayOf(6, 32, 58))
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if ((x and 0x100) != 0) {
                x = x xor 0x11D
            }
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val factor = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], factor)
            }
            poly = next
        }
        return poly
    }

    private fun rsComputeEc(data: IntArray, ecLen: Int): IntArray {
        val gen = rsGeneratorPoly(ecLen)
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            for (j in 0 until ecLen) {
                rem[j] = rem[j] xor gfMul(gen[j + 1], factor)
            }
        }
        return rem
    }

    fun encode(text: String): QrMatrix {
        val rawBytes = text.toByteArray(Charsets.UTF_8)
        val spec = VERSIONS.firstOrNull { v ->
            val countBits = if (v.version <= 9) 8 else 16
            val neededBits = 4 + countBits + rawBytes.size * 8
            neededBits <= v.totalDataCodewords * 8
        } ?: VERSIONS.last()

        val countBits = if (spec.version <= 9) 8 else 16
        val maxBytes = ((spec.totalDataCodewords * 8) - 4 - countBits) / 8
        val payload = if (rawBytes.size > maxBytes) rawBytes.copyOf(maxBytes) else rawBytes

        val bits = ArrayList<Int>(spec.totalDataCodewords * 8)
        fun appendBits(value: Int, len: Int) {
            for (i in len - 1 downTo 0) {
                bits.add((value ushr i) and 1)
            }
        }

        // Byte mode = 0100
        appendBits(0b0100, 4)
        appendBits(payload.size, countBits)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }

        val maxBits = spec.totalDataCodewords * 8
        val terminatorLen = minOf(4, maxBits - bits.size)
        repeat(terminatorLen) { bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)

        val padBytes = intArrayOf(0xEC, 0x11)
        var padIdx = 0
        while (bits.size < maxBits) {
            appendBits(padBytes[padIdx % 2], 8)
            padIdx++
        }

        val dataCodewords = IntArray(spec.totalDataCodewords) { i ->
            var v = 0
            for (b in 0 until 8) {
                v = (v shl 1) or bits[i * 8 + b]
            }
            v
        }

        // Split into blocks & compute Reed-Solomon EC codewords
        val dataBlocks = ArrayList<IntArray>()
        val ecBlocks = ArrayList<IntArray>()
        var offset = 0
        repeat(spec.g1Blocks) {
            val block = dataCodewords.copyOfRange(offset, offset + spec.g1DataCw)
            offset += spec.g1DataCw
            dataBlocks.add(block)
            ecBlocks.add(rsComputeEc(block, spec.ecPerBlock))
        }
        repeat(spec.g2Blocks) {
            val block = dataCodewords.copyOfRange(offset, offset + spec.g2DataCw)
            offset += spec.g2DataCw
            dataBlocks.add(block)
            ecBlocks.add(rsComputeEc(block, spec.ecPerBlock))
        }

        // Interleave data codewords + EC codewords
        val allCodewords = IntArray(spec.totalCodewords)
        var outIdx = 0
        val maxDataBlockLen = maxOf(spec.g1DataCw, spec.g2DataCw)
        for (i in 0 until maxDataBlockLen) {
            for (blk in dataBlocks) {
                if (i < blk.size) {
                    allCodewords[outIdx++] = blk[i]
                }
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (ec in ecBlocks) {
                allCodewords[outIdx++] = ec[i]
            }
        }

        val n = spec.size
        val isFunction = BooleanArray(n * n)
        val baseModules = BooleanArray(n * n)

        fun setFunctionModule(x: Int, y: Int, black: Boolean) {
            baseModules[y * n + x] = black
            isFunction[y * n + x] = true
        }

        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val x = cx + dx
                    val y = cy + dy
                    if (x in 0 until n && y in 0 until n) {
                        val dist = maxOf(abs(dx), abs(dy))
                        val black = dist != 2 && dist != 4
                        setFunctionModule(x, y, black)
                    }
                }
            }
        }

        drawFinder(3, 3)
        drawFinder(n - 4, 3)
        drawFinder(3, n - 4)

        // Timing patterns
        for (i in 8 until n - 8) {
            val black = (i % 2 == 0)
            setFunctionModule(i, 6, black)
            setFunctionModule(6, i, black)
        }

        // Alignment patterns
        val coords = spec.alignCoords
        for (cy in coords) {
            for (cx in coords) {
                val overlapsFinder = (cx == 6 && cy == 6) ||
                    (cx == 6 && cy >= n - 8) ||
                    (cx >= n - 8 && cy == 6)
                if (!overlapsFinder) {
                    for (dy in -2..2) {
                        for (dx in -2..2) {
                            val dist = maxOf(abs(dx), abs(dy))
                            setFunctionModule(cx + dx, cy + dy, dist != 1)
                        }
                    }
                }
            }
        }

        // Dark module
        setFunctionModule(8, 4 * spec.version + 9, true)

        // Reserve format info cells
        for (i in 0..8) {
            if (i != 6) {
                isFunction[8 * n + i] = true
                isFunction[i * n + 8] = true
            }
        }
        for (i in 0 until 8) {
            isFunction[8 * n + (n - 1 - i)] = true
        }
        for (i in 0 until 7) {
            isFunction[(n - 1 - i) * n + 8] = true
        }

        // Version info for Version >= 7 (Golay(18, 6))
        if (spec.version >= 7) {
            var rem = spec.version
            for (i in 0 until 12) {
                rem = (rem shl 1) xor (((rem ushr 11) and 1) * 0x1F25)
            }
            val verBits = (spec.version shl 12) or rem
            for (i in 0 until 18) {
                val bit = ((verBits ushr i) and 1) != 0
                val a = n - 11 + (i % 3)
                val b = i / 3
                setFunctionModule(a, b, bit)
                setFunctionModule(b, a, bit)
            }
        }

        // Place data bits in zig-zag order
        var bitIndex = 0
        val totalDataBits = allCodewords.size * 8
        var right = n - 1
        while (right >= 1) {
            if (right == 6) right--
            for (vert in 0 until n) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) n - 1 - vert else vert
                    if (!isFunction[y * n + x]) {
                        val bit = if (bitIndex < totalDataBits) {
                            val cw = allCodewords[bitIndex / 8]
                            ((cw ushr (7 - (bitIndex % 8))) and 1) != 0
                        } else {
                            false
                        }
                        baseModules[y * n + x] = bit
                        bitIndex++
                    }
                }
            }
            right -= 2
        }

        // Try all 8 mask patterns and select the lowest penalty score
        var bestMask = 0
        var bestScore = Int.MAX_VALUE
        var bestModules = BooleanArray(n * n)

        for (mask in 0 until 8) {
            val candidate = baseModules.copyOf()
            for (y in 0 until n) {
                for (x in 0 until n) {
                    if (!isFunction[y * n + x]) {
                        val invert = when (mask) {
                            0 -> (x + y) % 2 == 0
                            1 -> y % 2 == 0
                            2 -> x % 3 == 0
                            3 -> (x + y) % 3 == 0
                            4 -> (y / 2 + x / 3) % 2 == 0
                            5 -> ((x * y) % 2 + (x * y) % 3) == 0
                            6 -> (((x * y) % 2 + (x * y) % 3) % 2) == 0
                            else -> (((x + y) % 2 + (x * y) % 3) % 2) == 0
                        }
                        if (invert) {
                            candidate[y * n + x] = !candidate[y * n + x]
                        }
                    }
                }
            }
            applyFormatBits(candidate, n, mask)
            val score = penaltyScore(candidate, n)
            if (score < bestScore) {
                bestScore = score
                bestMask = mask
                bestModules = candidate
            }
        }
        applyFormatBits(bestModules, n, bestMask)
        return QrMatrix(n, bestModules)
    }

    private fun applyFormatBits(modules: BooleanArray, n: Int, mask: Int) {
        // ECC Level M = 00
        val data = mask and 0b111 // (0b00 shl 3) or mask
        var rem = data
        for (i in 0 until 10) {
            rem = (rem shl 1) xor (((rem ushr 9) and 1) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        // First copy (around top-left finder: bits 0..5 at (8,0..5), bit 6 at (8,7), bit 7 at (8,8), bit 8 at (7,8), bits 9..14 at (5..0,8))
        for (i in 0..5) modules[i * n + 8] = ((bits ushr i) and 1) != 0
        modules[7 * n + 8] = ((bits ushr 6) and 1) != 0
        modules[8 * n + 8] = ((bits ushr 7) and 1) != 0
        modules[8 * n + 7] = ((bits ushr 8) and 1) != 0
        for (i in 9..14) modules[8 * n + (14 - i)] = ((bits ushr i) and 1) != 0

        // Second copy (bits 0..7 top-right at (n-1..n-8, 8); bits 8..14 bottom-left at (8, n-7..n-1))
        for (i in 0..7) modules[8 * n + (n - 1 - i)] = ((bits ushr i) and 1) != 0
        for (i in 8..14) modules[(n - 15 + i) * n + 8] = ((bits ushr i) and 1) != 0
    }

    private fun penaltyScore(m: BooleanArray, n: Int): Int {
        var score = 0
        // Rule 1: 5+ same-color modules in row/col
        for (y in 0 until n) {
            var runColor = m[y * n]
            var runLen = 1
            for (x in 1 until n) {
                val c = m[y * n + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        for (x in 0 until n) {
            var runColor = m[x]
            var runLen = 1
            for (y in 1 until n) {
                val c = m[y * n + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        // Rule 2: 2x2 blocks
        for (y in 0 until n - 1) {
            for (x in 0 until n - 1) {
                val c = m[y * n + x]
                if (c == m[y * n + x + 1] && c == m[(y + 1) * n + x] && c == m[(y + 1) * n + x + 1]) {
                    score += 3
                }
            }
        }
        // Rule 4: dark ratio
        var darkCount = 0
        for (b in m) if (b) darkCount++
        val total = n * n
        val k = abs(darkCount * 20 - total * 10) / total
        score += k * 10
        return score
    }
}

@Composable
fun QrCodeView(
    content: String,
    modifier: Modifier = Modifier
) {
    val matrix = remember(content) { QrCodeEncoder.encode(content) }
    Surface(
        modifier = modifier.aspectRatio(1f),
        color = Color.White,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
                .padding(14.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val count = matrix.size
                val cellW = size.width / count
                val cellH = size.height / count
                for (y in 0 until count) {
                    for (x in 0 until count) {
                        if (matrix.get(x, y)) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(x * cellW, y * cellH),
                                size = Size(cellW + 0.5f, cellH + 0.5f)
                            )
                        }
                    }
                }
            }
        }
    }
}

data class QrTargetOption(
    val label: String,
    val url: String
)

@Composable
fun QrCodeDialog(
    title: String,
    subtitle: String,
    options: List<QrTargetOption>,
    onCopyUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val strings = LocalAppStrings.current
    var selectedIdx by remember(options) { mutableIntStateOf(0) }
    val activeOption = options.getOrElse(selectedIdx) { options.first() }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.QrCode2,
                contentDescription = null,
                tint = CyanTelemetry
            )
        },
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (options.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        options.forEachIndexed { idx, opt ->
                            FilterChip(
                                selected = idx == selectedIdx,
                                onClick = { selectedIdx = idx },
                                label = { Text(opt.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }

                QrCodeView(
                    content = activeOption.url,
                    modifier = Modifier
                        .size(210.dp)
                        .testTag("qr_code_canvas")
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = activeOption.url,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = CyanTelemetry,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(8.dp)
                    )
                }

                OutlinedButton(
                    onClick = { onCopyUrl(activeOption.url) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.ccQrCopyLink)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.close)
            }
        }
    )
}

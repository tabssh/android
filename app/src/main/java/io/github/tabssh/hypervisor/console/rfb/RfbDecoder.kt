package io.github.tabssh.hypervisor.console.rfb

import android.graphics.BitmapFactory
import io.github.tabssh.utils.logging.Logger
import java.io.DataInputStream
import java.io.EOFException
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Decodes RFB FramebufferUpdate rectangles into ARGB_8888 pixel arrays.
 *
 * Supported encodings (advertised to the server in preference order):
 *   Tight (7)      — TigerVNC default; Fill/Basic/JPEG/PNG sub-types
 *   ZRLE (16)      — zlib-compressed, most efficient, used by Proxmox
 *   ZLIB (6)       — simple zlib-wrapped raw pixels
 *   Hextile (5)    — tile-based, universal server-side fallback
 *   CopyRect (1)   — cheap scroll / blit operations
 *   RRE (2)        — solid-colour region compression
 *   CoRRE (4)      — compact RRE with 1-byte sub-rect coordinates
 *   Raw (0)        — uncompressed baseline, always available
 *
 * Pseudo-encodings decoded inline by RfbClient:
 *   DesktopSize (-223) — framebuffer resize
 *   Cursor (-239)      — software cursor (stored; composited by VncView)
 *   LastRect (-224)    — terminates a FramebufferUpdate early
 *
 * Threading: all decode calls happen on the RfbClient reader thread.
 * Caller is responsible for synchronising access to the framebuffer.
 */
class RfbDecoder(private val fmt: PixelFormat) {

    companion object {
        private const val TAG = "RfbDecoder"

        // ZRLE tile size in pixels
        private const val ZRLE_TILE = 64

        // Initial inflate buffer
        private const val ZRLE_BUF = 512 * 1024

        /**
         * Maximum uncompressed bytes for a single rectangle.
         * A 4K display (3840×2160) at 4 bpp = 33,177,600 bytes; 64 MB covers
         * every real-world framebuffer while guarding against malicious or
         * corrupt servers that send fake dimensions causing Int overflow or
         * multi-GB allocations.
         */
        private const val MAX_RECT_BYTES = 64L * 1024 * 1024

        /**
         * The complete set of encoding values that [decodeRect] can handle.
         * RfbClient uses this to guard calls to [decodeRect] — any encoding
         * not in this set is a pseudo-encoding or vendor extension with zero
         * pixel payload and must NOT be passed to [decodeRect].
         */
        val PIXEL_ENCODINGS: Set<Int> = setOf(
            RfbConstants.ENC_RAW,
            RfbConstants.ENC_COPY_RECT,
            RfbConstants.ENC_RRE,
            RfbConstants.ENC_CORRE,
            RfbConstants.ENC_HEXTILE,
            RfbConstants.ENC_ZLIB,
            RfbConstants.ENC_ZRLE,
            RfbConstants.ENC_TIGHT
        )
    }

    // ── Zlib streams ─────────────────────────────────────────────────────────
    //
    // ZRLE: single continuous stream for the connection lifetime.
    // ZLIB: single continuous stream (separate from ZRLE).
    // Tight: four independent streams (0..3), reset on demand via cc byte.

    private val zrleInflater = Inflater()

    private val zlibInflater = Inflater()

    private val tightInflaters = Array(4) { Inflater() }

    // Framebuffer bounds of the rectangle currently being decoded.  Every
    // sub-rectangle coordinate inside RRE / CoRRE / Hextile comes straight off
    // the wire and is therefore untrusted (IDEA.md § Trust boundaries), so the
    // shared fill helpers clip against these instead of trusting the server.
    private var clipW = 0
    private var clipH = 0

    /**
     * Decode one rectangle from [din] into [fb].
     *
     * The rectangle geometry is server-supplied and therefore untrusted: it is
     * validated against the framebuffer dimensions before any decoder runs, so
     * no decoder below can write outside [fb].
     *
     * @param fb      full-framebuffer ARGB_8888 pixel array (row-major)
     * @param fbW     full framebuffer width
     * @param fbH     full framebuffer height
     * @param x y w h rectangle coordinates
     * @param encoding encoding type integer
     */
    fun decodeRect(
        din: DataInputStream,
        fb: IntArray,
        fbW: Int,
        fbH: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        encoding: Int
    ) {
        validateRect(fb, fbW, fbH, x, y, w, h)
        clipW = fbW
        clipH = fbH
        when (encoding) {
            RfbConstants.ENC_RAW -> decodeRaw(din, fb, fbW, x, y, w, h)

            RfbConstants.ENC_COPY_RECT -> decodeCopyRect(din, fb, fbW, x, y, w, h)

            RfbConstants.ENC_RRE -> decodeRre(din, fb, fbW, x, y, w, h)

            RfbConstants.ENC_CORRE -> decodeCorre(din, fb, fbW, x, y, w, h)

            RfbConstants.ENC_HEXTILE -> decodeHextile(din, fb, fbW, x, y, w, h)

            RfbConstants.ENC_ZLIB -> decodeZlib(din, fb, fbW, x, y, w, h)

            RfbConstants.ENC_ZRLE -> decodeZrle(din, fb, fbW, x, y, w, h)

            RfbConstants.ENC_TIGHT -> decodeTight(din, fb, fbW, x, y, w, h)

            else -> {
                // This branch should never be reached: RfbClient guards all
                // calls to decodeRect with the PIXEL_ENCODINGS set. If it is
                // reached, the alternative — skipping w*h*bpp bytes — is
                // catastrophically wrong for pseudo-encodings that carry fake
                // dimensions (e.g. 0x6000 with 16384×8192 → 512 MB skip that
                // blocks the reader thread forever). Fail fast instead.
                throw java.io.IOException(
                    "decodeRect called with unhandled encoding $encoding " +
                        "at $x,$y $w×$h — stream state unknown, terminating"
                )
            }
        }
    }

    /**
     * Reject a rectangle whose geometry does not fit inside the framebuffer.
     *
     * RFB 3.8 (RFC 6143 §7.6.1) requires every rectangle to lie within the
     * framebuffer; a server that violates that is malicious or broken.  Because
     * the rect payload length depends on the encoding, there is no safe way to
     * skip it — the only correct action is to terminate the session, which the
     * [java.io.IOException] thrown here does.
     */
    private fun validateRect(fb: IntArray, fbW: Int, fbH: Int, x: Int, y: Int, w: Int, h: Int) {
        val fits = fbW > 0 && fbH > 0 &&
            fb.size >= fbW.toLong() * fbH.toLong() &&
            x >= 0 && y >= 0 && w >= 0 && h >= 0 &&
            x.toLong() + w.toLong() <= fbW.toLong() &&
            y.toLong() + h.toLong() <= fbH.toLong()
        if (!fits) {
            throw java.io.IOException(
                "Rect ($x,$y) $w×$h does not fit framebuffer $fbW×$fbH (fb=${fb.size} px) — refusing to decode"
            )
        }
    }

    // ── Raw ─────────────────────────────────────────────────────────────────

    private fun decodeRaw(
        din: DataInputStream,
        fb: IntArray,
        fbW: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int
    ) {
        val pixBuf = ByteArray(w * fmt.bytesPerPixel)
        for (row in 0 until h) {
            din.readFully(pixBuf)
            val base = (y + row) * fbW + x
            for (col in 0 until w) {
                fb[base + col] = fmt.toArgb(pixBuf, col * fmt.bytesPerPixel)
            }
        }
    }

    // ── CopyRect ────────────────────────────────────────────────────────────

    private fun decodeCopyRect(
        din: DataInputStream,
        fb: IntArray,
        fbW: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int
    ) {
        val srcX = din.readUnsignedShort()
        val srcY = din.readUnsignedShort()
        // The source rectangle is server-supplied: a src that runs off the
        // framebuffer would read (and, with the destination clamp, write) out
        // of bounds.  The 4-byte payload has already been consumed, so the
        // stream stays in sync and dropping the blit is safe.
        if (srcX + w > clipW || srcY + h > clipH) {
            Logger.w(TAG, "CopyRect source ($srcX,$srcY) $w×$h outside framebuffer $clipW×$clipH — ignored")
            return
        }
        // Copy row by row; handle overlap by choosing direction
        if (srcY < y || (srcY == y && srcX < x)) {
            for (row in h - 1 downTo 0) {
                val src = (srcY + row) * fbW + srcX
                val dst = (y + row) * fbW + x
                fb.copyInto(fb, dst, src, src + w)
            }
        } else {
            for (row in 0 until h) {
                val src = (srcY + row) * fbW + srcX
                val dst = (y + row) * fbW + x
                fb.copyInto(fb, dst, src, src + w)
            }
        }
    }

    // ── RRE ─────────────────────────────────────────────────────────────────

    private fun decodeRre(
        din: DataInputStream,
        fb: IntArray,
        fbW: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int
    ) {
        val numSubRects = checkedSubRectCount(din.readInt(), "RRE")
        val bgBuf = ByteArray(fmt.bytesPerPixel)
        din.readFully(bgBuf)
        val bg = fmt.toArgb(bgBuf)
        fillRect(fb, fbW, x, y, w, h, bg)

        val fgBuf = ByteArray(fmt.bytesPerPixel)
        repeat(numSubRects) {
            din.readFully(fgBuf)
            val fg = fmt.toArgb(fgBuf)
            val sx = din.readUnsignedShort()
            val sy = din.readUnsignedShort()
            val sw = din.readUnsignedShort()
            val sh = din.readUnsignedShort()
            fillRect(fb, fbW, x + sx, y + sy, sw, sh, fg)
        }
    }

    // ── CoRRE ───────────────────────────────────────────────────────────────
    //
    // Compact RRE: like RRE but sub-rect coordinates and dimensions are each
    // a single byte instead of two, limiting tile size to 255×255 pixels.
    // Pixel values use the full pixel format (not CPixel).

    private fun decodeCorre(
        din: DataInputStream,
        fb: IntArray,
        fbW: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int
    ) {
        val numSubRects = checkedSubRectCount(din.readInt(), "CoRRE")
        val bgBuf = ByteArray(fmt.bytesPerPixel)
        din.readFully(bgBuf)
        fillRect(fb, fbW, x, y, w, h, fmt.toArgb(bgBuf))

        val fgBuf = ByteArray(fmt.bytesPerPixel)
        repeat(numSubRects) {
            din.readFully(fgBuf)
            val fg = fmt.toArgb(fgBuf)
            val sx = din.readUnsignedByte()
            val sy = din.readUnsignedByte()
            val sw = din.readUnsignedByte()
            val sh = din.readUnsignedByte()
            fillRect(fb, fbW, x + sx, y + sy, sw, sh, fg)
        }
    }

    // ── Hextile ─────────────────────────────────────────────────────────────

    private fun decodeHextile(
        din: DataInputStream,
        fb: IntArray,
        fbW: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int
    ) {
        var bg = 0
        var fg = 0
        val fgBuf = ByteArray(fmt.bytesPerPixel)
        val bgBuf = ByteArray(fmt.bytesPerPixel)

        var ty = y
        while (ty < y + h) {
            val tileH = minOf(16, y + h - ty)
            var tx = x
            while (tx < x + w) {
                val tileW = minOf(16, x + w - tx)
                val sub = din.readUnsignedByte()

                if (sub and RfbConstants.HEXTILE_RAW != 0) {
                    decodeRaw(din, fb, fbW, tx, ty, tileW, tileH)
                    tx += tileW
                    continue
                }
                if (sub and RfbConstants.HEXTILE_BG_SPECIFIED != 0) {
                    din.readFully(bgBuf)
                    bg = fmt.toArgb(bgBuf)
                }
                fillRect(fb, fbW, tx, ty, tileW, tileH, bg)

                if (sub and RfbConstants.HEXTILE_FG_SPECIFIED != 0) {
                    din.readFully(fgBuf)
                    fg = fmt.toArgb(fgBuf)
                }
                if (sub and RfbConstants.HEXTILE_ANY_SUBRECTS != 0) {
                    val nSubs = din.readUnsignedByte()
                    repeat(nSubs) {
                        val coloured = sub and RfbConstants.HEXTILE_SUBRECTS_COLOURED != 0
                        if (coloured) {
                            din.readFully(fgBuf)
                            fg = fmt.toArgb(fgBuf)
                        }
                        val xy = din.readUnsignedByte()
                        val wh = din.readUnsignedByte()
                        val sx = tx + (xy shr 4)
                        val sy = ty + (xy and 0x0F)
                        // RFC 6143 §7.7.4 confines every Hextile sub-rectangle
                        // to its own tile; a server that encodes one running
                        // past the tile edge would otherwise paint over the
                        // neighbouring tile (or off the framebuffer entirely).
                        val sw = minOf((wh shr 4) + 1, tx + tileW - sx)
                        val sh = minOf((wh and 0x0F) + 1, ty + tileH - sy)
                        if (sw > 0 && sh > 0) fillRect(fb, fbW, sx, sy, sw, sh, fg)
                    }
                }
                tx += tileW
            }
            ty += tileH
        }
    }

    // ── ZLIB ────────────────────────────────────────────────────────────────
    //
    // Simple continuous zlib stream: 4-byte length + compressed raw pixels.
    // Uses a separate Inflater from ZRLE so the two streams don't interfere.

    private fun decodeZlib(
        din: DataInputStream,
        fb: IntArray,
        fbW: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int
    ) {
        val compLen = din.readInt() and 0x7FFFFFFF
        if (compLen <= 0) return
        if (compLen > MAX_RECT_BYTES) {
            throw java.io.IOException(
                "ZLIB compLen $compLen exceeds ${MAX_RECT_BYTES}-byte safety limit — stream likely misaligned"
            )
        }
        val compData = ByteArray(compLen)
        din.readFully(compData)

        zlibInflater.setInput(compData)
        val expectedSize = safeRectBytes(w, h, fmt.bytesPerPixel)
        val plain = ByteArray(expectedSize)
        var totalOut = 0
        try {
            while (totalOut < expectedSize) {
                val n = zlibInflater.inflate(plain, totalOut, expectedSize - totalOut)
                // Break only when no output was produced AND all input is consumed or
                // the stream ended.  Java's zlib returns inflate()=0 with
                // needsInput()=false on Z_BUF_ERROR (can't make progress) — looping
                // gives it another chance.  When the server sends Z_STREAM_END,
                // finished()=true and needsInput()=false; without the finished() guard
                // the loop never terminates.
                if (n == 0 && (zlibInflater.needsInput() || zlibInflater.finished())) break
                totalOut += n
            }
        } catch (e: DataFormatException) {
            // Continuous ZLIB stream is permanently broken — propagate so the
            // session terminates cleanly rather than rendering garbage pixels.
            throw java.io.IOException("ZLIB decompression error: ${e.message}", e)
        }

        for (row in 0 until h) {
            val base = (y + row) * fbW + x
            for (col in 0 until w) {
                fb[base + col] = fmt.toArgb(plain, (row * w + col) * fmt.bytesPerPixel)
            }
        }
    }

    // ── ZRLE ────────────────────────────────────────────────────────────────
    //
    // The zlib stream is continuous across all ZRLE rectangles for the life
    // of the connection. Each ZRLE rect begins with a 4-byte compressed
    // length; we inflate that many bytes and feed the result tile by tile.

    private fun decodeZrle(
        din: DataInputStream,
        fb: IntArray,
        fbW: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int
    ) {
        val compLen = din.readInt() and 0x7FFFFFFF
        Logger.d(TAG, "ZRLE rect $w×$h at ($x,$y) compLen=$compLen")
        if (compLen <= 0) return
        // Guard against a corrupt or misaligned stream producing a huge compLen that
        // would cause an OutOfMemoryError before we even attempt decompression.
        if (compLen > MAX_RECT_BYTES) {
            throw java.io.IOException(
                "ZRLE compLen $compLen exceeds ${MAX_RECT_BYTES}-byte safety limit — stream likely misaligned"
            )
        }

        val compBuf = ByteArray(compLen)
        din.readFully(compBuf)

        zrleInflater.setInput(compBuf, 0, compLen)
        val plain = try {
            inflateAll(zrleInflater)
        } catch (e: java.util.zip.DataFormatException) {
            // The continuous ZRLE zlib stream is permanently corrupted.
            // Wrap with a clear message so the UI shows "ZRLE decompression
            // error" instead of an opaque DataFormatException detail string.
            throw java.io.IOException("ZRLE decompression error: ${e.message}", e)
        }
        Logger.d(TAG, "ZRLE inflated compLen=$compLen → plainLen=${plain.size} (need ~${w * h * fmt.cpixelBytes})")
        val src = java.io.ByteArrayInputStream(plain)

        val cp = fmt.cpixelBytes
        val cpBuf = ByteArray(cp)

        var ty = y
        while (ty < y + h) {
            val tileH = minOf(ZRLE_TILE, y + h - ty)
            var tx = x
            while (tx < x + w) {
                val tileW = minOf(ZRLE_TILE, x + w - tx)
                val sub = src.read()
                if (sub < 0) throw EOFException("ZRLE stream exhausted")

                when {
                    sub == 0 -> {
                        // Raw tile: CPixel per pixel
                        val rawBuf = ByteArray(tileW * tileH * cp)
                        readFullyFrom(src, rawBuf)
                        var idx = 0
                        for (row in 0 until tileH) {
                            val base = (ty + row) * fbW + tx
                            for (col in 0 until tileW) {
                                fb[base + col] = fmt.cpixelToArgb(rawBuf, idx)
                                idx += cp
                            }
                        }
                    }

                    sub == 1 -> {
                        // Solid tile: single CPixel
                        readFullyFrom(src, cpBuf)
                        fillRect(fb, fbW, tx, ty, tileW, tileH, fmt.cpixelToArgb(cpBuf))
                    }

                    sub in 2..16 -> {
                        // Packed palette
                        val paletteSize = sub
                        val palette = IntArray(paletteSize)
                        val pb = ByteArray(cp)
                        for (i in 0 until paletteSize) {
                            readFullyFrom(src, pb)
                            palette[i] = fmt.cpixelToArgb(pb)
                        }
                        val bitsPerIdx = when {
                            paletteSize <= 2 -> 1
                            paletteSize <= 4 -> 2
                            else -> 4
                        }
                        val mask = (1 shl bitsPerIdx) - 1
                        for (row in 0 until tileH) {
                            val base = (ty + row) * fbW + tx
                            var col = 0
                            while (col < tileW) {
                                val b = src.read()
                                if (b < 0) throw java.io.EOFException("ZRLE packed-palette row byte exhausted")
                                var shift = 8 - bitsPerIdx
                                while (shift >= 0 && col < tileW) {
                                    // Guard against out-of-range indices (undefined per spec).
                                    val pidx = (b ushr shift) and mask
                                    if (pidx < paletteSize) fb[base + col] = palette[pidx]
                                    col++
                                    shift -= bitsPerIdx
                                }
                            }
                        }
                    }

                    sub == 128 -> {
                        // Plain RLE
                        var pixelsLeft = tileW * tileH
                        while (pixelsLeft > 0) {
                            readFullyFrom(src, cpBuf)
                            val argb = fmt.cpixelToArgb(cpBuf)
                            var runLen = 1
                            var rlb: Int
                            do {
                                rlb = src.read()
                                if (rlb < 0) throw java.io.EOFException("ZRLE plain-RLE run-length exhausted")
                                runLen += rlb
                            } while (rlb == 255)
                            val pixels = minOf(runLen, pixelsLeft)
                            writeRunToFb(
                                fb, fbW, tx, ty, tileW, tileH,
                                tileW * tileH - pixelsLeft, argb, pixels
                            )
                            pixelsLeft -= pixels
                        }
                    }

                    sub in 130..255 -> {
                        // Palette RLE
                        val paletteSize = sub - 128
                        val palette = IntArray(paletteSize)
                        val pb = ByteArray(cp)
                        for (i in 0 until paletteSize) {
                            readFullyFrom(src, pb)
                            palette[i] = fmt.cpixelToArgb(pb)
                        }
                        var pixelsLeft = tileW * tileH
                        while (pixelsLeft > 0) {
                            val idxByte = src.read()
                            if (idxByte < 0) throw java.io.EOFException("ZRLE palette-RLE index byte exhausted")
                            val paletteIdx = idxByte and 0x7F
                            if (paletteIdx >= paletteSize) {
                                throw java.io.IOException(
                                    "ZRLE palette-RLE index $paletteIdx out of range (palette size $paletteSize)"
                                )
                            }
                            val argb = palette[paletteIdx]
                            val runLen = if (idxByte and 0x80 != 0) {
                                var r = 1
                                var rlb: Int
                                do {
                                    rlb = src.read()
                                    if (rlb < 0) throw java.io.EOFException("ZRLE palette-RLE run-length exhausted")
                                    r += rlb
                                } while (rlb == 255)
                                r
                            } else {
                                1
                            }
                            val pixels = minOf(runLen, pixelsLeft)
                            writeRunToFb(
                                fb, fbW, tx, ty, tileW, tileH,
                                tileW * tileH - pixelsLeft, argb, pixels
                            )
                            pixelsLeft -= pixels
                        }
                    }

                    // 17..127, 129: undefined — solid black to stay in sync
                    else -> fillRect(fb, fbW, tx, ty, tileW, tileH, 0xFF000000.toInt())
                }
                tx += tileW
            }
            ty += tileH
        }
    }

    // ── Tight ────────────────────────────────────────────────────────────────
    //
    // Tight encoding (original Const / QEMU dialect). Compression-control byte:
    //   bits 3..0 — reset flags for each of the 4 zlib streams
    //   bits 7..4 — compression type (compType = cc >> 4):
    //     0x0..0x3 — BasicCompression, NO filter byte (implicit CopyFilter)
    //                stream index = compType & 3
    //     0x4..0x7 — BasicCompression WITH ExplicitFilter (bit 2 of compType set)
    //                stream index = compType & 3; a FilterID byte follows:
    //                  0x00 (Copy)     — raw TPIXELs (spec-fixed R,G,B when 3-byte)
    //                  0x01 (Palette)  — TigerVNC new-style: nColors byte + palette
    //                  0x02 (Gradient) — delta-prediction per channel
    //                  0x80..0xFF      — old-style palette: nColors = (id & 0x7F) + 1
    //     0x8       — FillCompression (solid colour, no filter byte)
    //     0x9       — JPEG
    //     0xA       — PNG (extended Tight, TigerVNC ≥ 1.3)
    //
    // IMPORTANT: compTypes 0x0..0x3 carry NO FilterID byte. This is the original
    // Tight spec and how QEMU (vnc-enc-tight.c) emits full-colour copy rects
    // (cc = stream_index << 4, ExplicitFilter bit = 0). Always reading a FilterID
    // for these compTypes would consume the first byte of the compressed data,
    // causing stream desync for every QEMU copy rect.

    private fun decodeTight(
        din: DataInputStream,
        fb: IntArray,
        fbW: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int
    ) {
        val cc = din.readUnsignedByte()

        // Reset requested streams (bits 0..3)
        for (i in 0..3) {
            if (cc and (1 shl i) != 0) tightInflaters[i].reset()
        }

        val compType = cc ushr 4
        // Tight uses TPIXEL, not ZRLE's CPIXEL: the 3-byte form is spec-fixed
        // R,G,B regardless of endianness — cpixelBytes/cpixelToArgb here swapped
        // red and blue on every Tight rect with our little-endian format.
        val cp = fmt.tpixelBytes

        when (compType) {
            RfbConstants.TIGHT_FILL -> {
                // Single pixel, fill the whole rect
                val pixBuf = ByteArray(cp)
                din.readFully(pixBuf)
                fillRect(fb, fbW, x, y, w, h, fmt.tpixelToArgb(pixBuf))
            }

            RfbConstants.TIGHT_JPEG, RfbConstants.TIGHT_PNG -> {
                // Entire rect as JPEG or PNG image data
                val dataLen = readCompactLen(din)
                if (dataLen < 0 || dataLen > MAX_RECT_BYTES) {
                    throw java.io.IOException(
                        "Tight JPEG/PNG length $dataLen out of range at $x,$y $w×$h"
                    )
                }
                val imageData = ByteArray(dataLen)
                din.readFully(imageData)
                // The image states its own size; decoding it unchecked would let a server request any allocation
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(imageData, 0, dataLen, size)
                val oversized = size.outWidth > w || size.outHeight > h
                val bmp = if (oversized) null else BitmapFactory.decodeByteArray(imageData, 0, dataLen)
                if (bmp == null) {
                    Logger.w(TAG, "Tight JPEG/PNG dropped for rect $x,$y $w×$h (image ${size.outWidth}×${size.outHeight})")
                } else if (bmp.width < w || bmp.height < h) {
                    // A hostile or corrupt server can embed an image smaller
                    // than the rectangle it claims to cover; getPixels would
                    // throw IllegalArgumentException and kill the reader thread
                    // with an opaque error.  The payload has been fully
                    // consumed, so dropping the rect keeps the stream in sync.
                    Logger.w(TAG, "Tight image ${bmp.width}×${bmp.height} smaller than rect $w×$h — dropped")
                    bmp.recycle()
                } else {
                    val pixels = IntArray(w * h)
                    bmp.getPixels(pixels, 0, w, 0, 0, w, h)
                    bmp.recycle()
                    for (row in 0 until h) {
                        pixels.copyInto(fb, (y + row) * fbW + x, row * w, row * w + w)
                    }
                }
            }

            else -> {
                // Only compTypes 0x0..0x7 are BasicCompression; 0x8/0x9/0xA are
                // handled above and 0xB..0xF are undefined in every Tight
                // variant.  Treating an undefined compType as BasicCompression
                // reads a wrong-length payload and desyncs the zlib stream for
                // the rest of the session, so fail fast instead.
                if (compType > 0x07) {
                    throw java.io.IOException(
                        "Reserved Tight compression type 0x${compType.toString(16)} at $x,$y $w×$h" +
                            " — stream state unknown, terminating"
                    )
                }

                // BasicCompression: stream index = compType & 3
                val streamIdx = compType and 0x3

                if (compType and 0x04 == 0) {
                    // No ExplicitFilter bit (compTypes 0x0..0x3).
                    // Original Tight / QEMU dialect: implicit CopyFilter, no FilterID byte.
                    // QEMU vnc-enc-tight.c emits cc = stream_index << 4 for full-colour
                    // copy rects; reading a FilterID here would consume the first byte of
                    // compressed data, desyncing the stream for every QEMU copy rect.
                    val dataSize = safeRectBytes(w, h, cp)
                    val data = readTightData(din, streamIdx, dataSize)
                    var idx = 0
                    for (row in 0 until h) {
                        val base = (y + row) * fbW + x
                        for (col in 0 until w) {
                            fb[base + col] = fmt.tpixelToArgb(data, idx)
                            idx += cp
                        }
                    }
                } else {
                    // ExplicitFilter bit set (compTypes 0x4..0x7): read FilterID byte.
                    val filterId = din.readUnsignedByte()

                    when (filterId) {
                        RfbConstants.TIGHT_FILTER_COPY -> {
                            val dataSize = safeRectBytes(w, h, cp)
                            val data = readTightData(din, streamIdx, dataSize)
                            var idx = 0
                            for (row in 0 until h) {
                                val base = (y + row) * fbW + x
                                for (col in 0 until w) {
                                    fb[base + col] = fmt.tpixelToArgb(data, idx)
                                    idx += cp
                                }
                            }
                        }

                        RfbConstants.TIGHT_FILTER_PALETTE -> {
                            val numColors = din.readUnsignedByte() + 1
                            val palette = IntArray(numColors)
                            val pbBuf = ByteArray(cp)
                            for (i in 0 until numColors) {
                                din.readFully(pbBuf)
                                palette[i] = fmt.tpixelToArgb(pbBuf)
                            }
                            // 2 colours → 1 bpp packed; >2 colours → 8 bpp indices
                            val dataSize = if (numColors == 2) {
                                safeRectBytes((w + 7) / 8, h, 1)
                            } else {
                                safeRectBytes(w, h, 1)
                            }
                            val data = readTightData(din, streamIdx, dataSize)

                            if (numColors == 2) {
                                var di = 0
                                for (row in 0 until h) {
                                    val base = (y + row) * fbW + x
                                    var col = 0
                                    while (col < w) {
                                        val b = data[di++].toInt() and 0xFF
                                        for (bit in 7 downTo 0) {
                                            if (col >= w) break
                                            fb[base + col++] = palette[(b ushr bit) and 1]
                                        }
                                    }
                                }
                            } else {
                                var di = 0
                                for (row in 0 until h) {
                                    val base = (y + row) * fbW + x
                                    for (col in 0 until w) {
                                        // Palette indices come off the wire; an
                                        // index past the negotiated palette is
                                        // undefined per the Tight spec and would
                                        // throw ArrayIndexOutOfBounds here.
                                        val pidx = data[di++].toInt() and 0xFF
                                        if (pidx < numColors) fb[base + col] = palette[pidx]
                                    }
                                }
                            }
                        }

                        RfbConstants.TIGHT_FILTER_GRADIENT -> {
                            // Gradient (delta) filter: actual = raw + prediction (per channel)
                            // Prediction = left + above − above_left, clamped [0, 255]
                            val dataSize = safeRectBytes(w, h, cp)
                            val data = readTightData(din, streamIdx, dataSize)

                            // Previous decoded row
                            val prevRow = ByteArray(w * cp)
                            // Current row being decoded
                            val currRow = ByteArray(w * cp)

                            for (row in 0 until h) {
                                val srcOff = row * w * cp
                                val dstBase = (y + row) * fbW + x
                                for (col in 0 until w) {
                                    for (c in 0 until cp) {
                                        val raw = data[srcOff + col * cp + c].toInt() and 0xFF
                                        val est = when {
                                            row == 0 && col == 0 -> 0

                                            row == 0 -> currRow[(col - 1) * cp + c].toInt() and 0xFF

                                            col == 0 -> prevRow[c].toInt() and 0xFF

                                            else -> {
                                                val left = currRow[(col - 1) * cp + c].toInt() and 0xFF
                                                val above = prevRow[col * cp + c].toInt() and 0xFF
                                                val aboveLeft = prevRow[(col - 1) * cp + c].toInt() and 0xFF
                                                (left + above - aboveLeft).coerceIn(0, 255)
                                            }
                                        }
                                        currRow[col * cp + c] = ((raw + est) and 0xFF).toByte()
                                    }
                                    fb[dstBase + col] = fmt.tpixelToArgb(currRow, col * cp)
                                }
                                currRow.copyInto(prevRow)
                            }
                        }

                        else -> if (filterId >= 0x80) {
                            // Old-style Tight palette filter used by QEMU vnc-tight.c.
                            // The original Tight protocol (pre-TigerVNC) encodes the palette
                            // filter as a single byte where bit 7 = 1 signals palette mode and
                            // bits 6..0 = nColors - 1 (instead of the TigerVNC convention of
                            // filterId = 0x01 followed by a separate nColors byte).
                            // Example: filterId = 0x82 → palette with 3 colours.
                            // Observed from QEMU 6.x/7.x libvirt VNC (proxmox-test).
                            val numColors = (filterId and 0x7F) + 1
                            val palette = IntArray(numColors)
                            val pbBuf = ByteArray(cp)
                            for (i in 0 until numColors) {
                                din.readFully(pbBuf)
                                palette[i] = fmt.tpixelToArgb(pbBuf)
                            }
                            val dataSize = if (numColors == 2) {
                                safeRectBytes((w + 7) / 8, h, 1)
                            } else {
                                safeRectBytes(w, h, 1)
                            }
                            val data = readTightData(din, streamIdx, dataSize)
                            if (numColors == 2) {
                                var di = 0
                                for (row in 0 until h) {
                                    val base = (y + row) * fbW + x
                                    var col = 0
                                    while (col < w) {
                                        val b = data[di++].toInt() and 0xFF
                                        for (bit in 7 downTo 0) {
                                            if (col >= w) break
                                            fb[base + col++] = palette[(b ushr bit) and 1]
                                        }
                                    }
                                }
                            } else {
                                var di = 0
                                for (row in 0 until h) {
                                    val base = (y + row) * fbW + x
                                    for (col in 0 until w) {
                                        // Palette indices come off the wire; an
                                        // index past the negotiated palette is
                                        // undefined per the Tight spec and would
                                        // throw ArrayIndexOutOfBounds here.
                                        val pidx = data[di++].toInt() and 0xFF
                                        if (pidx < numColors) fb[base + col] = palette[pidx]
                                    }
                                }
                            }
                            Logger.d(
                                TAG,
                                "Old-style Tight palette filterId=0x${filterId.toString(16)} " +
                                    "($numColors colours) for rect $x,$y $w×$h"
                            )
                        } else {
                            // filterId 0x03..0x7F: not defined in any known Tight variant.
                            // Returning without reading would desync the stream (the rect
                            // payload stays in the buffer and poisons subsequent reads).
                            // Throw to close the session cleanly with a meaningful error.
                            throw java.io.IOException(
                                "Unknown Tight filter 0x${filterId.toString(16)} at $x,$y $w×$h" +
                                    " — stream state unknown, terminating"
                            )
                        }
                    }
                }
            }
        }
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    /**
     * Compute w × h × bytesPerPixel, guarding against Int overflow and
     * unreasonably large allocations from malicious or corrupt servers.
     * Throws [java.io.IOException] if the result exceeds [MAX_RECT_BYTES].
     */
    private fun safeRectBytes(w: Int, h: Int, bytesPerPixel: Int): Int {
        val size = w.toLong() * h.toLong() * bytesPerPixel.toLong()
        if (size > MAX_RECT_BYTES) {
            throw java.io.IOException(
                "Rect $w×$h × $bytesPerPixel bpp = $size bytes exceeds ${MAX_RECT_BYTES}-byte safety limit"
            )
        }
        return size.toInt()
    }

    /**
     * Validate an RRE / CoRRE sub-rectangle count.
     *
     * The count is a signed U32 straight off the wire.  A negative value makes
     * `repeat()` a no-op, silently leaving the whole sub-rectangle payload in
     * the stream and desyncing every later read, so it must terminate the
     * session rather than be ignored.
     */
    private fun checkedSubRectCount(n: Int, what: String): Int {
        if (n < 0) {
            throw java.io.IOException(
                "$what sub-rectangle count $n is negative — stream state unknown, terminating"
            )
        }
        return n
    }

    /**
     * Fill a rectangle, clipping to the framebuffer bounds recorded by
     * [decodeRect].  Sub-rectangle geometry inside RRE / CoRRE / Hextile is
     * server-supplied, so clipping here is what keeps an out-of-range
     * sub-rectangle from writing outside [fb].
     */
    private fun fillRect(fb: IntArray, fbW: Int, x: Int, y: Int, w: Int, h: Int, color: Int) {
        val x0 = maxOf(x, 0)
        val y0 = maxOf(y, 0)
        val x1 = minOf(x.toLong() + w, clipW.toLong()).toInt()
        val y1 = minOf(y.toLong() + h, clipH.toLong()).toInt()
        if (x0 >= x1 || y0 >= y1) return
        for (row in y0 until y1) {
            val base = row * fbW + x0
            fb.fill(color, base, base + (x1 - x0))
        }
    }

    /**
     * Write [count] pixels of [argb] into [fb] starting at linear pixel
     * offset [startOff] within the tile (tile-local, not framebuffer-local).
     */
    private fun writeRunToFb(
        fb: IntArray,
        fbW: Int,
        tileX: Int,
        tileY: Int,
        tileW: Int,
        tileH: Int,
        startOff: Int,
        argb: Int,
        count: Int
    ) {
        var off = startOff
        val endOff = minOf(startOff + count, tileW * tileH)
        while (off < endOff) {
            val row = off / tileW
            val col = off % tileW
            if (row >= tileH) break
            // Clip for the same reason as fillRect: the run length that drove
            // this call was decoded from server-supplied RLE data.
            if (tileY + row < clipH && tileX + col < clipW) {
                fb[(tileY + row) * fbW + (tileX + col)] = argb
            }
            off++
        }
    }

    /**
     * Read exactly [buf].size bytes from [src] into [buf].
     * Unlike [java.io.InputStream.read], this is guaranteed to fill the buffer
     * or throw [java.io.EOFException] if the stream is exhausted first.
     * Used for ZRLE decompressed-data reads where a short read means
     * the server sent a malformed compressed payload.
     */
    private fun readFullyFrom(src: java.io.InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = src.read(buf, off, buf.size - off)
            if (n < 0) {
                throw java.io.EOFException(
                    "ZRLE stream exhausted: need ${buf.size} bytes, got $off"
                )
            }
            off += n
        }
    }

    /**
     * Compact-length integer used by the Tight encoding.
     * Reads 1–3 bytes; MSB of each byte signals "more bytes follow".
     */
    private fun readCompactLen(din: DataInputStream): Int {
        var b = din.readUnsignedByte()
        var len = b and 0x7F
        if (b and 0x80 != 0) {
            b = din.readUnsignedByte()
            len = len or ((b and 0x7F) shl 7)
            if (b and 0x80 != 0) {
                b = din.readUnsignedByte()
                len = len or (b shl 14)
            }
        }
        return len
    }

    /**
     * Read Tight BasicCompression data for [streamIdx].
     * Data is raw (inline) when [dataSize] < TIGHT_MIN_COMPRESS_SIZE, otherwise
     * a compact length followed by zlib-compressed bytes.
     */
    private fun readTightData(din: DataInputStream, streamIdx: Int, dataSize: Int): ByteArray {
        if (dataSize < RfbConstants.TIGHT_MIN_COMPRESS_SIZE) {
            val buf = ByteArray(dataSize)
            din.readFully(buf)
            return buf
        }
        val compLen = readCompactLen(din)
        if (compLen < 0 || compLen > MAX_RECT_BYTES) {
            throw java.io.IOException(
                "Tight compact length $compLen out of range for dataSize=$dataSize"
            )
        }
        val compData = ByteArray(compLen)
        din.readFully(compData)
        return try {
            inflateTight(streamIdx, compData, dataSize)
        } catch (e: java.util.zip.DataFormatException) {
            // Tight zlib stream is permanently corrupted — propagate so the
            // session terminates cleanly with a clear error message.
            throw java.io.IOException(
                "Tight stream $streamIdx decompression error: ${e.message}",
                e
            )
        }
    }

    /**
     * Inflate [compData] using Tight stream [streamIdx] into a buffer of exactly
     * [expectedSize] bytes. The stream is persistent (not reset here).
     *
     * Throws [java.util.zip.DataFormatException] on corrupt data. The caller
     * ([readTightData]) wraps this as [java.io.IOException] with a clear message.
     * Tight streams are indexed by stream 0–3; a corrupt stream permanently
     * invalidates the session — do NOT reset and continue silently.
     */
    @Throws(java.util.zip.DataFormatException::class)
    private fun inflateTight(streamIdx: Int, compData: ByteArray, expectedSize: Int): ByteArray {
        val inflater = tightInflaters[streamIdx]
        inflater.setInput(compData)
        val out = ByteArray(expectedSize)
        var totalOut = 0
        while (totalOut < expectedSize) {
            val n = inflater.inflate(out, totalOut, expectedSize - totalOut)
            // Same Z_BUF_ERROR + Z_STREAM_END guard as inflateAll / decodeZlib.
            // finished()=true when the server emits a zlib stream-end marker;
            // without this guard the loop hangs (n=0, finished=true, needsInput=false).
            if (n == 0 && (inflater.needsInput() || inflater.finished())) break
            totalOut += n
        }
        return out
    }

    /**
     * Inflate all pending input from [inflater] into a fresh byte array.
     * Doubles the output buffer as needed.
     *
     * DataFormatException is intentionally NOT caught here.  ZRLE and ZLIB
     * both use a continuous zlib stream across the connection lifetime; once
     * that stream is corrupted the inflater state is permanently invalid and
     * there is no safe recovery.  Catching the exception, resetting the
     * inflater, and returning partial output only causes a confusing
     * downstream "ZRLE stream exhausted" error one call later.  Letting the
     * exception propagate causes runProtocol() to terminate the session
     * immediately with a clear error message and a clean state.
     */
    @Throws(java.util.zip.DataFormatException::class)
    private fun inflateAll(inflater: Inflater): ByteArray {
        var outBuf = ByteArray(ZRLE_BUF)
        var totalOut = 0
        while (true) {
            if (totalOut >= outBuf.size) {
                // A hostile server can send a small compressed payload that
                // inflates without bound (zlib bomb).  Cap the output at the
                // same MAX_RECT_BYTES ceiling every other allocation uses.
                if (outBuf.size.toLong() * 2 > MAX_RECT_BYTES) {
                    throw java.io.IOException(
                        "ZRLE inflate output exceeds ${MAX_RECT_BYTES}-byte safety limit"
                    )
                }
                outBuf = outBuf.copyOf(outBuf.size * 2)
            }
            val n = inflater.inflate(outBuf, totalOut, outBuf.size - totalOut)
            totalOut += n
            // Break only when no output was produced AND all input is consumed or
            // the stream has ended.  Java's zlib returns inflate()=0 with
            // needsInput()=false on Z_BUF_ERROR (no progress, incomplete block);
            // looping gives it another chance to flush pending output.
            // When the server sends Z_STREAM_END, finished()=true and
            // needsInput()=false; without the finished() guard the loop hangs.
            if (n == 0 && (inflater.needsInput() || inflater.finished())) break
        }
        return outBuf.copyOf(totalOut)
    }

    fun reset() {
        zrleInflater.reset()
        zlibInflater.reset()
        for (inflater in tightInflaters) inflater.reset()
    }
}

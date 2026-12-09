package com.lyricssync.app.recap

import android.content.Context
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream

/**
 * A one-page PDF containing a single image.
 *
 * Written by hand because this project has no PDF library and adding one is not an
 * option (no Maven access in the build, and a hand-rolled writer is ~120 lines).
 *
 * The structure is the minimum a reader needs:
 *
 * ```
 * %PDF-1.4
 * 1 0 obj  Catalog   -> /Pages 2 0 R
 * 2 0 obj  Pages     -> one /Kids entry, /MediaBox
 * 3 0 obj  Page      -> /Contents 4, /Resources /XObject 5
 * 4 0 obj  Stream    -> "q W 0 0 H 0 0 cm /Im0 Do Q"
 * 5 0 obj  Image     -> /Filter /FlateDecode, RGB bytes
 * xref + trailer
 * ```
 *
 * Two details that make the difference between "opens" and "opens correctly":
 *  - the image stream must be **deflated RGB, not RGBA** — PDF has no alpha channel,
 *    and feeding it four bytes per pixel makes readers draw garbage;
 *  - the xref table's byte offsets must be exact, so every object is written through
 *    one byte-counting stream rather than assembled as strings and concatenated.
 */
object PdfPage {

    /** Builds a PDF whose single page contains [bitmap], with [context] for metadata. */
    fun write(bitmap: Bitmap, context: Context, recap: Recap): ByteArray {
        val width = bitmap.width
        val height = bitmap.height

        // ARGB -> RGB. Dropping the alpha byte is what PDF expects; the card is
        // fully opaque anyway, so nothing is lost.
        val argb = IntArray(width * height)
        bitmap.getPixels(argb, 0, width, 0, 0, width, height)
        val rgb = ByteArray(width * height * 3)
        var offset = 0
        for (pixel in argb) {
            // getPixels hands back non-premultiplied ARGB.
            rgb[offset++] = ((pixel shr 16) and 0xFF).toByte()
            rgb[offset++] = ((pixel shr 8) and 0xFF).toByte()
            rgb[offset++] = (pixel and 0xFF).toByte()
        }
        val compressed = deflate(rgb)

        // Page size in points, keeping the image's aspect ratio: 5.5in wide.
        val pageWidth = 396f
        val pageHeight = pageWidth * height / width

        val out = CountingStream()
        out.write("%PDF-1.4\n")
        // A binary comment marks the file as binary for tools that sniff the header.
        out.writeBytes(byteArrayOf(0x25, 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), 0x0A))

        val offsets = HashMap<Int, Int>()
        fun startObject(number: Int) {
            offsets[number] = out.size()
            out.write("$number 0 obj\n")
        }

        startObject(1)
        out.write("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        startObject(2)
        out.write("<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")

        startObject(3)
        out.write(
            "<< /Type /Page /Parent 2 0 R " +
                "/MediaBox [0 0 ${fmt(pageWidth)} ${fmt(pageHeight)}] " +
                "/Resources << /XObject << /Im0 5 0 R >> >> " +
                "/Contents 4 0 R >>\nendobj\n"
        )

        // Content stream: place the image to fill the page exactly.
        val content = "q\n${fmt(pageWidth)} 0 0 ${fmt(pageHeight)} 0 0 cm\n/Im0 Do\nQ\n"
        startObject(4)
        out.write("<< /Length ${content.toByteArray(Charsets.US_ASCII).size} >>\nstream\n")
        out.write(content)
        out.write("endstream\nendobj\n")

        startObject(5)
        out.write(
            "<< /Type /XObject /Subtype /Image " +
                "/Width $width /Height $height " +
                "/ColorSpace /DeviceRGB /BitsPerComponent 8 " +
                "/Filter /FlateDecode /Length ${compressed.size} >>\nstream\n"
        )
        out.writeBytes(compressed)
        out.write("\nendstream\nendobj\n")

        // Cross-reference table. Offsets are byte positions from the file start.
        val xrefStart = out.size()
        out.write("xref\n0 6\n")
        out.write("0000000000 65535 f \n")
        for (number in 1..5) {
            // Each entry is exactly 20 bytes: 10-digit offset, 5-digit gen, type, CR/LF.
            out.write(String.format("%010d 00000 n \n", offsets[number] ?: 0))
        }
        out.write("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$xrefStart\n%%EOF\n")

        return out.toByteArray()
    }

    /** PDF numbers are plain decimals; the locale must not insert commas. */
    private fun fmt(value: Float): String = String.format(java.util.Locale.US, "%.2f", value)

    private fun deflate(data: ByteArray): ByteArray {
        val buffer = ByteArrayOutputStream()
        DeflaterOutputStream(buffer).use { it.write(data) }
        return buffer.toByteArray()
    }

    /** A ByteArrayOutputStream that also answers "how many bytes so far?". */
    private class CountingStream {
        private val buffer = ByteArrayOutputStream()
        fun size(): Int = buffer.size()
        fun write(text: String) = buffer.write(text.toByteArray(Charsets.ISO_8859_1))
        fun writeBytes(bytes: ByteArray) = buffer.write(bytes)
        fun toByteArray(): ByteArray = buffer.toByteArray()
    }
}

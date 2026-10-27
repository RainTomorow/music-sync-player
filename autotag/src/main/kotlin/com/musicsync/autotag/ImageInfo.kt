package com.musicsync.autotag

class ImageInfo(val mime: String, val width: Int, val height: Int)

private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)
private fun u32(b: ByteArray, i: Int) = (u16(b, i).toLong() shl 16 or u16(b, i + 2).toLong()).toInt()

/** MIME type and pixel size of a JPEG or PNG from its header; null for anything else. */
fun imageInfo(data: ByteArray): ImageInfo? {
    if (data.size >= 24 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() &&
        data[2] == 'N'.code.toByte() && data[3] == 'G'.code.toByte()
    ) {
        return ImageInfo("image/png", u32(data, 16), u32(data, 20))
    }
    if (data.size < 4 || data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte() || data[2] != 0xFF.toByte()) return null
    var i = 2
    while (i + 9 < data.size) {
        if (data[i] != 0xFF.toByte()) return null
        val marker = data[i + 1].toInt() and 0xff
        if (marker == 0xFF) { i++; continue }
        if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) { i += 2; continue }
        val len = u16(data, i + 2)
        // SOF0..SOF15 except DHT (C4), JPG (C8) and DAC (CC) carry the frame size.
        if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
            return ImageInfo("image/jpeg", u16(data, i + 7), u16(data, i + 5))
        }
        if (marker == 0xD9 || marker == 0xDA) return ImageInfo("image/jpeg", 0, 0)
        i += 2 + len
    }
    return ImageInfo("image/jpeg", 0, 0)
}

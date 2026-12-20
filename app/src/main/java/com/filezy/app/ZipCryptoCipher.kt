package com.filezy.app

import net.lingala.zip4j.model.FileHeader
import java.io.File
import java.io.RandomAccessFile

/**
 * Fast password check for "traditional" (ZipCrypto) encrypted ZIP entries — the classic PKWARE stream cipher used
 * by most zip tools, as opposed to WinZip's newer AES encryption.
 *
 * This is the same quick-reject trick every zip-cracking tool (zip4j, 7-Zip, John the Ripper's "pkzip"/"zip"
 * formats, hashcat's mode 17200/17210...) relies on: the 12-byte "encryption header" written just before an
 * entry's compressed data decrypts, byte by byte, with the stream cipher derived from the candidate password, and
 * the *last* decrypted byte must equal one specific byte already stored unencrypted elsewhere in the entry's local
 * header (either the CRC-32's high byte, or the file time's high byte when a data descriptor is used). A wrong
 * password only has a 1-in-256 chance of passing this check, so it rules out almost everything in a handful of
 * cheap integer operations — no inflate, no stream objects, no zip4j overhead, and not even a full CRC-32 of the
 * file. The 1-in-256 passes that do slip through still get a real confirmation via [PasswordRecovery]'s existing
 * zip4j-based `verify`, so a wrong answer can never be reported as the password.
 *
 * This only applies to classic ZipCrypto entries. WinZip AES entries derive their key via PBKDF2 (1000+ rounds)
 * by design — that cost is the whole point of AES-zip and cannot be shortcut by this or any other tool, including
 * real John the Ripper. [forEntry] returns null for AES entries (and anything else it cannot confidently read), and
 * the caller falls back to the slower-but-always-correct zip4j path.
 *
 * Reads the raw local file header itself (not zip4j's parsed model) so this has exactly one dependency on zip4j:
 * `FileHeader.offsetLocalHeader`, used to seek to the right spot in the archive.
 */
class ZipCryptoCipher private constructor(private val encryptionHeader: ByteArray, private val targetByte: Byte) {

    /**
     * True if [password] could be the real password (passes the 1-in-256 quick check). Thread-safe / stateless.
     *
     * Written as two flat loops with no nested closure. A local `fun update(b: Int)` capturing key0/key1/key2
     * reads neatly, but Kotlin can only do that by boxing each var into a heap-allocated Ref object and
     * allocating a function object to hold them — three-plus allocations on every single call. At brute-force
     * rates (this runs once per candidate password, millions of times a second across all threads) that was
     * real GC pressure for no reason; key0/key1/key2 stay as plain JVM locals here instead.
     */
    fun matches(password: String): Boolean {
        var key0 = 0x12345678
        var key1 = 0x23456789
        var key2 = 0x34567890

        // Classic PKZIP passwords are plain bytes, one per character (same conversion zip4j's own
        // ZipCryptoEngine uses internally) — there is no Unicode normalization in this 40-year-old format.
        for (ch in password) {
            val b = ch.code and 0xFF
            key0 = crc32(key0, b)
            key1 = (key1 + (key0 and 0xFF)) * 134775813 + 1
            key2 = crc32(key2, (key1 ushr 24) and 0xFF)
        }

        var lastPlain = 0
        for (cipherByte in encryptionHeader) {
            val t = (key2 or 2) and 0xFFFF
            val decryptByte = ((t * (t xor 1)) ushr 8) and 0xFF
            val plain = (cipherByte.toInt() and 0xFF) xor decryptByte
            key0 = crc32(key0, plain)
            key1 = (key1 + (key0 and 0xFF)) * 134775813 + 1
            key2 = crc32(key2, (key1 ushr 24) and 0xFF)
            lastPlain = plain
        }
        return lastPlain == (targetByte.toInt() and 0xFF)
    }

    companion object {
        private val CRC_TABLE: IntArray = IntArray(256).also { table ->
            for (n in 0 until 256) {
                var c = n
                repeat(8) { c = if (c and 1 != 0) (0xEDB88320.toInt() xor (c ushr 1)) else (c ushr 1) }
                table[n] = c
            }
        }

        private fun crc32(crc: Int, b: Int): Int = (crc ushr 8) xor CRC_TABLE[(crc xor b) and 0xFF]

        /**
         * Builds a checker for [header] inside [archive], or returns null when the entry is not a plain ZipCrypto
         * entry (unencrypted, WinZip AES, or anything this couldn't parse with confidence) — never throws, so
         * callers can always fall back to the slow path without a try/catch of their own.
         */
        fun forEntry(archive: File, header: FileHeader): ZipCryptoCipher? {
            return try {
                RandomAccessFile(archive, "r").use { raf ->
                    raf.seek(header.offsetLocalHeader)
                    val fixed = ByteArray(30)
                    raf.readFully(fixed)

                    val sigOk = fixed[0] == 0x50.toByte() && fixed[1] == 0x4B.toByte() &&
                        fixed[2] == 0x03.toByte() && fixed[3] == 0x04.toByte()
                    if (!sigOk) return null

                    val gpFlagLo = fixed[6].toInt() and 0xFF
                    val isEncrypted = (gpFlagLo and 0x01) != 0
                    val usesDataDescriptor = (gpFlagLo and 0x08) != 0
                    val compMethod = (fixed[8].toInt() and 0xFF) or ((fixed[9].toInt() and 0xFF) shl 8)

                    // method 99 is WinZip's marker for "actually AES, see the extra field" — not ZipCrypto.
                    //
                    // A data-descriptor entry (bit 3: its CRC/sizes are deferred to a record written AFTER the
                    // compressed data, because the writer didn't know them yet when it wrote this header) is
                    // skipped here too, and for the same reason AES is: this quick check cannot be trusted for it.
                    // Per the ZIP spec, when bit 3 is set the check byte should come from the high byte of the
                    // file's last-modified TIME instead of the CRC. That convention relies on the archiver deriving
                    // the encrypted header's check byte from the exact same time value it separately writes into
                    // the header's own time field — real archivers are not all consistent about that for a
                    // streamed write (the write mode a tool reaches for specifically when it cannot buffer the
                    // whole compressed output first just to learn its final size, i.e. for large files), and
                    // John the Ripper's own zip2john does not blindly trust it either: by default it still checks
                    // against the CRC byte even with bit 3 set, and only switches to the time byte for archives
                    // carrying a specific Info-ZIP Unix extra field. When an archiver's check byte and its stored
                    // time field disagree, this check rejects EVERY candidate — the correct password included —
                    // 100% of the time for that entry, and confirmFull() (the only check that can actually confirm
                    // a password) is never even reached. That is the large-file symptom this was written to fix
                    // ("works for a 100MB archive, the exact right password is rejected for a 1GB one"): bigger
                    // files are exactly the ones more likely to hit a tool's streamed/data-descriptor path in the
                    // first place. Falling back to confirmFull() for every candidate on such an entry is exactly
                    // what already happens for AES, for the same reason: no shortcut here can be fully trusted,
                    // but confirmFull() alone is still completely correct, just slower.
                    if (!isEncrypted || compMethod == 99 || usesDataDescriptor) return null

                    // high byte of the (little-endian) CRC-32 field; see the comment above for why the
                    // data-descriptor branch of this classic check (the file-time byte) is not used at all here.
                    val target = fixed[17]

                    val fileNameLen = (fixed[26].toInt() and 0xFF) or ((fixed[27].toInt() and 0xFF) shl 8)
                    val extraLen = (fixed[28].toInt() and 0xFF) or ((fixed[29].toInt() and 0xFF) shl 8)
                    val dataStart = header.offsetLocalHeader + 30 + fileNameLen + extraLen

                    raf.seek(dataStart)
                    val encHeader = ByteArray(12)
                    raf.readFully(encHeader)

                    ZipCryptoCipher(encHeader, target)
                }
            } catch (e: Exception) {
                null
            }
        }
    }
}

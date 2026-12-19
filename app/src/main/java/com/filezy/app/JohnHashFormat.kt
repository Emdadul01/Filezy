package com.filezy.app

import net.lingala.zip4j.model.FileHeader
import java.io.File
import java.io.RandomAccessFile

/**
 * Builds the `$pkzip$` hash line John the Ripper's "PKZIP" format expects — the exact line `zip2john` itself would
 * print for a classic ZipCrypto entry, reverse-engineered from `src/zip2john.c`'s own doc comment and output code
 * (and checked byte-for-byte against a real `zip2john` run). Filezy never needs to ship or call `zip2john`: it
 * already has everything this needs from the central directory ([FileHeader]) plus one small raw read of the local
 * header, the same read [ZipCryptoCipher] already does.
 *
 * Format written here (one entry, one candidate's worth of data, inline — "DT=2" in zip2john's own terminology):
 *   filename:$pkzip$1*1*2*0*CL*UL*CR*OF*OX*CT*DL*CS*DA*$/pkzip$:filename:archiveName::archivePath
 * CL/UL = compressed/uncompressed size, CR = crc32, OF/OX = offsets, CT = compression method, CS = 1-byte quick
 * check (same byte [ZipCryptoCipher] uses — real zip2john sometimes uses 2 bytes for older archives, but 1 is
 * always valid and John itself does the exact same quick check either way), DA = the full compressed+encrypted
 * blob, hex. John only has to pass its own quick check to call something "cracked"; Filezy still runs its own
 * full-CRC [PasswordRecovery] confirmation on whatever John returns before ever reporting it to the person.
 */
object JohnHashFormat {

    /** Null for anything that isn't eligible (AES, unreadable, etc.) — same contract as [ZipCryptoCipher.forEntry]. */
    fun buildPkzipLine(archive: File, header: FileHeader): String? {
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
                if (!isEncrypted || compMethod == 99) return null // unencrypted, or WinZip AES — not pkzip format

                val modTimeHighByte = fixed[11]
                val crcHighByte = fixed[17]
                val checkByte = (if (usesDataDescriptor) modTimeHighByte else crcHighByte).toInt() and 0xFF

                val fileNameLen = (fixed[26].toInt() and 0xFF) or ((fixed[27].toInt() and 0xFF) shl 8)
                val extraLen = (fixed[28].toInt() and 0xFF) or ((fixed[29].toInt() and 0xFF) shl 8)
                val dataStart = header.offsetLocalHeader + 30 + fileNameLen + extraLen

                val compressedSize = header.compressedSize
                if (compressedSize <= 0L || compressedSize > 64L * 1024 * 1024) return null // sanity cap

                raf.seek(dataStart)
                val blob = ByteArray(compressedSize.toInt())
                raf.readFully(blob)

                val entryName = header.fileName.replace(':', ' ')
                val archiveName = archive.name.replace(':', ' ')

                buildString {
                    append(entryName).append(":\$pkzip\$1*1*2*0*")
                    append(compressedSize.toString(16)).append('*')
                    append(header.uncompressedSize.toString(16)).append('*')
                    append((header.crc and 0xFFFFFFFFL).toString(16)).append('*')
                    append(header.offsetLocalHeader.toString(16)).append('*')
                    append(dataStart.toString(16)).append('*')
                    append(compMethod.toString(16)).append('*')
                    append(compressedSize.toString(16)).append('*')
                    append("%02x".format(checkByte)).append('*')
                    for (b in blob) append("%02x".format(b.toInt() and 0xFF))
                    append("*\$/pkzip\$:").append(entryName).append(':').append(archiveName)
                    append("::").append(archive.absolutePath)
                }
            }
        } catch (e: Exception) {
            null
        }
    }
}

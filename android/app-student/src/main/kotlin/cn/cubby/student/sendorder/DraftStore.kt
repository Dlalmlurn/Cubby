package cn.cubby.student.sendorder

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class SendDraft(
    val carrierName: String = "",
    val itemType: String = "",
    val region: String = "",
    val estimatedWeight: String = "",
    val senderName: String = "",
    val senderMobile: String = "",
    val receiverName: String = "",
    val receiverMobile: String = "",
    val detailAddress: String = "",
)

/**
 * 按账户分文件保存寄件草稿。字段允许缺省，先写临时文件再原子替换，
 * 写入失败时保留旧稿，其他账户读不到本账户草稿。
 */
class DraftStore(
    private val directory: File,
    private val writer: (File, ByteArray) -> Unit = { file, bytes -> file.writeBytes(bytes) },
) {
    fun fileFor(userId: String): File {
        val safe = userId.replace(Regex("[^0-9A-Za-z_-]"), "_")
        return File(directory, "send-draft-$safe.txt")
    }

    fun hasDraft(userId: String): Boolean = fileFor(userId).isFile

    fun save(userId: String, draft: SendDraft): Boolean {
        var temp: File? = null
        return try {
            if (!directory.exists() && !directory.mkdirs()) return false
            val target = fileFor(userId)
            val pending = Files.createTempFile(directory.toPath(), target.name + ".", ".tmp").toFile()
            temp = pending
            writer(pending, encode(draft).toByteArray(StandardCharsets.UTF_8))
            try {
                Files.move(pending.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (ignored: AtomicMoveNotSupportedException) {
                Files.move(pending.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (ignored: IOException) {
            false
        } catch (ignored: SecurityException) {
            false
        } finally {
            temp?.let { if (it.exists()) it.delete() }
        }
    }

    fun load(userId: String): SendDraft? {
        val file = fileFor(userId)
        if (!file.isFile) return null
        return try {
            decode(file.readText(StandardCharsets.UTF_8))
        } catch (ignored: IOException) {
            null
        } catch (ignored: IllegalArgumentException) {
            null
        }
    }

    private fun encode(draft: SendDraft): String {
        val fields = listOf(
            draft.carrierName, draft.itemType, draft.region, draft.estimatedWeight,
            draft.senderName, draft.senderMobile, draft.receiverName, draft.receiverMobile, draft.detailAddress,
        )
        return fields.joinToString("\n") { URLEncoder.encode(it, "UTF-8") }
    }

    private fun decode(text: String): SendDraft? {
        val parts = text.split("\n")
        if (parts.size != 9) return null
        val values = parts.map { decodeField(it) ?: return null }
        return SendDraft(
            carrierName = values[0], itemType = values[1], region = values[2], estimatedWeight = values[3],
            senderName = values[4], senderMobile = values[5], receiverName = values[6],
            receiverMobile = values[7], detailAddress = values[8],
        )
    }

    private fun decodeField(part: String): String? {
        val bytes = ByteArrayOutputStream()
        var i = 0
        while (i < part.length) {
            val c = part[i]
            when {
                c == '+' -> {
                    bytes.write(' '.code)
                    i++
                }
                c == '%' -> {
                    if (i + 2 >= part.length) return null
                    val hi = hex(part[i + 1])
                    val lo = hex(part[i + 2])
                    if (hi < 0 || lo < 0) return null
                    bytes.write((hi shl 4) or lo)
                    i += 3
                }
                c.code > 127 -> return null
                else -> {
                    bytes.write(c.code)
                    i++
                }
            }
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (ignored: CharacterCodingException) {
            null
        }
    }

    private fun hex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}

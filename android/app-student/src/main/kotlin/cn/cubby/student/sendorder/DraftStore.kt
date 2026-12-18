package cn.cubby.student.sendorder

import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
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
        if (parts.size < 9) return null
        val values = parts.take(9).map { URLDecoder.decode(it, "UTF-8") }
        return SendDraft(
            carrierName = values[0], itemType = values[1], region = values[2], estimatedWeight = values[3],
            senderName = values[4], senderMobile = values[5], receiverName = values[6],
            receiverMobile = values[7], detailAddress = values[8],
        )
    }
}

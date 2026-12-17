package cn.cubby.student.exception

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.generated.apis.FApi
import cn.cubby.generated.models.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

@Composable
internal fun FeedbackScreen(net: CubbyNetwork, logout: () -> Unit) {
    val api = remember(net) { net.retrofit.create(FApi::class.java) }
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf("READY") }
    var page by remember { mutableIntStateOf(1) }
    var total by remember { mutableIntStateOf(0) }
    var parcels by remember { mutableStateOf(emptyList<MyParcel>()) }
    var history by remember { mutableStateOf(emptyList<MyFeedback>()) }
    var selected by remember { mutableStateOf<MyParcel?>(null) }
    var type by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("") }
    var photo by remember { mutableStateOf<Uri?>(null) }
    var evidence by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) { photo = uri; evidence = null }
    }
    fun fail(e: ApiFailure) {
        if (!net.hasSession()) logout() else message = e.message.orEmpty()
    }
    LaunchedEffect(tab, page) {
        history = emptyList()
        parcels = emptyList()
        total = 0
        try {
            if (tab == "MINE") {
                val result = net.request { net.accounts.meFeedbacksGet(page, 10) }
                total = result.total
                history = result.items
            } else {
                val result = net.request { net.accounts.meParcelsGet(page, 10, tab) }
                total = result.total
                parcels = result.items
            }
        } catch (e: ApiFailure) { fail(e) }
    }
    suspend fun upload(id: String, uri: Uri): String {
        val file = withContext(Dispatchers.IO) {
            val bytes = ByteArrayOutputStream()
            resolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > 10485760) throw ApiFailure("SIZE", "照片请控制在 10 MB 以内")
                    bytes.write(buffer, 0, count)
                }
            } ?: throw IOException()
            val mime = resolver.getType(uri)
            if (mime != "image/jpeg" && mime != "image/png") throw ApiFailure("TYPE", "请选择 JPEG 或 PNG 图片")
            MultipartBody.Part.createFormData("file", "feedback", bytes.toByteArray().toRequestBody(mime.toMediaType()))
        }
        return net.request { api.parcelsParcelIdExceptionsPhotosPost(id, file) }.evidenceRef
    }
    fun submit(parcel: MyParcel) {
        val description = text.trim()
        if (description.codePointCount(0, description.length) !in 1..200) {
            message = "请填写 1 至 200 字的问题描述"
            return
        }
        submitting = true
        scope.launch {
            try {
                if (evidence == null) evidence = photo?.let { upload(parcel.parcelId, it) }
                val input = Feedback(type, description, listOfNotNull(evidence))
                val result = net.request { api.parcelsParcelIdExceptionsPost(parcel.parcelId, input) }
                message = when (result.result.value) {
                    "PENDING_REVIEW" -> "材料已提交，等待工作人员复核"
                    "PENDING_CLASSIFY" -> "材料已提交，等待工作人员分类"
                    "APPENDED" -> "材料已追加至原调查记录"
                    else -> "异常反馈已提交，我们将尽快核实处理"
                }
                text = ""
                photo = null
                evidence = null
                selected = null
                page = 1
                tab = "MINE"
            } catch (e: ApiFailure) {
                if (e.code == "EVIDENCE_INVALID") evidence = null
                fail(e)
            } catch (e: IOException) { message = "照片读取失败，请重新选择" }
            catch (e: SecurityException) { message = "照片权限已失效，请重新选择" }
            finally { submitting = false }
        }
    }
    Text("异常反馈", style = MaterialTheme.typography.headlineSmall)
    if (message.isNotEmpty()) Text(message, Modifier.padding(vertical = 8.dp))
    val current = selected
    if (current != null) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(current.carrierName.orEmpty() + "　" + current.waybillNo.orEmpty())
                Text(current.pickupCode ?: current.parcelId)
                Row {
                    listOf(0 to "丢失", 1 to "错拿", 2 to "破损", 4 to "其他").forEach { (id, label) ->
                        TextButton({ type = id }, enabled = !submitting && type != id) {
                            Text(if (type == id) "✓$label" else label)
                        }
                    }
                }
                OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth(), enabled = !submitting,
                    minLines = 4, label = { Text("问题描述（1 至 200 字）") })
                TextButton({ picker.launch("image/*") }, enabled = !submitting) {
                    Text(if (photo == null) "添加照片（选填）" else "已选照片 · 重新选择")
                }
                if (photo != null) TextButton({ photo = null; evidence = null }, enabled = !submitting) { Text("移除照片") }
                Row {
                    Button({ submit(current) }, enabled = !submitting) { Text(if (submitting) "正在提交" else "提交反馈") }
                    TextButton({ selected = null; text = ""; photo = null; evidence = null; message = "" },
                        enabled = !submitting) { Text("取消") }
                }
            }
        }
        return
    }
    Row {
        listOf("READY" to "待取", "OUT" to "已出库", "RETURNED" to "退回", "MINE" to "我的反馈").forEach { (id,label) ->
            TextButton({ tab = id; page = 1; message = "" }, enabled = tab != id) { Text(label) }
        }
    }
    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (total == 0) item { Text("暂无记录") }
        items(parcels) { p ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(p.carrierName.orEmpty() + "　" + p.waybillNo.orEmpty())
                    Text(p.pickupCode ?: p.parcelId)
                    TextButton({ selected = p; message = ""; type = 0 }) { Text("反馈问题") }
                }
            }
        }
        items(history) { record ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    val state = when (record.pending.value) {
                        "CLASSIFY" -> "待分类"
                        "REVIEW" -> "待复核"
                        else -> listOf("待调查", "处理中", "已找回", "已结案").getOrNull(record.exceptionStatus ?: -1).orEmpty()
                    }
                    Text(state + " · " + record.eventTime.take(16).replace('T', ' '))
                    Text(record.parcelId)
                    Text(record.text)
                    if (record.evidenceRefs.isNotEmpty()) Text("已附照片 ${record.evidenceRefs.size} 张")
                    record.publicConclusion?.let { Text("处理结论　$it") }
                }
            }
        }
        item {
            Row {
                TextButton({ page-- }, enabled = page > 1) { Text("上一页") }
                TextButton({ page++ }, enabled = page * 10 < total) { Text("下一页") }
            }
        }
    }
}

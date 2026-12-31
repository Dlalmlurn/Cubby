package cn.cubby.student.exception

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.core.ui.*
import cn.cubby.generated.apis.FApi
import cn.cubby.generated.models.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

@Composable
internal fun FeedbackScreen(net: CubbyNetwork, parcelId: String?, logout: () -> Unit, back: () -> Unit) {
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
    var opening by remember { mutableStateOf(parcelId != null) }
    LaunchedEffect(parcelId) {
        if (parcelId != null) {
            try {
                selected = net.request { net.accounts.meParcelsParcelIdGet(parcelId) }
            } catch (e: ApiFailure) { fail(e) }
            finally { opening = false }
        }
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
    Column(Modifier.fillMaxSize()) {
        PageHeader("异常反馈", back)
        if (message.isNotEmpty()) Caption(message, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), DeepCoral)
        val current = selected
        fun clearSelection() {
            selected = null
            text = ""
            photo = null
            evidence = null
            message = ""
        }
        if (opening) {
            CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            return@Column
        }
        if (current != null) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                item {
                    Caption("包裹", Modifier.padding(start = 4.dp, bottom = 9.dp))
                    ParcelChoice(current) { if (!submitting) clearSelection() }
                    Label("问题类型")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "丢失", 1 to "错拿", 2 to "破损", 4 to "其他").forEach { (id, label) ->
                            Choice(label, type == id, !submitting) { type = id }
                        }
                    }
                    Label("描述")
                    Panel(padding = 0.dp) {
                        OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth(), enabled = !submitting,
                            minLines = 4, placeholder = { Caption("请描述遇到的问题（1 至 200 字）", color = Hint) },
                            shape = RoundedCornerShape(18.dp), colors = OutlinedTextFieldDefaults.colors(
                                unfocusedBorderColor = Color.Transparent, focusedBorderColor = SoftCoral))
                        val count = text.trim().let { it.codePointCount(0, it.length) }
                        Caption("$count/200", Modifier.align(Alignment.End).padding(end = 14.dp, bottom = 12.dp),
                            if (count > 200) Tone.Rose.text else Hint)
                    }
                    Label("照片（选填）")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(104.dp).clip(RoundedCornerShape(14.dp)).background(Color.White)
                            .clickable(enabled = !submitting) { picker.launch("image/*") }, contentAlignment = Alignment.Center) {
                            val uri = photo
                            if (uri == null) Glyph(Mark.Plus, Hint, 28.dp)
                            else {
                                val image by produceState<android.graphics.Bitmap?>(null, uri) {
                                    value = withContext(Dispatchers.IO) {
                                        try {
                                            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                                            options.inJustDecodeBounds = false
                                            options.inSampleSize = (maxOf(options.outHeight, options.outWidth) / 400).coerceAtLeast(1)
                                            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                                        } catch (_: IOException) { null }
                                        catch (_: SecurityException) { null }
                                    }
                                }
                                image?.let { Image(it.asImageBitmap(), "照片预览", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                                    ?: Caption("已选照片")
                            }
                        }
                        Column(Modifier.padding(start = 12.dp)) {
                            TextButton({ picker.launch("image/*") }, enabled = !submitting) {
                                Text(if (photo == null) "添加照片" else "重新选择")
                            }
                            if (photo != null) TextButton({ photo = null; evidence = null }, enabled = !submitting) { Text("移除照片") }
                            else Caption("JPEG / PNG，10 MB 以内")
                        }
                    }
                }
            }
            Footer {
                Action("取消", enabled = !submitting, color = Paper) { clearSelection() }
                Action(if (submitting) "正在提交" else "提交反馈", Modifier.weight(1f), !submitting) { submit(current) }
            }
            return@Column
        }
        FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("READY" to "待取", "OUT" to "已出库", "RETURNED" to "退回", "MINE" to "我的反馈").forEach { (id,label) ->
                Choice(label, tab == id) { tab = id; page = 1; message = "" }
            }
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (total == 0) item { Caption("暂无记录") }
            items(parcels) { p ->
                ParcelChoice(p) { selected = p; message = ""; type = 0 }
            }
            items(history) { record ->
                Panel(padding = 4.dp) {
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
            if (total > 10) item {
                Row {
                    TextButton({ page-- }, enabled = page > 1) { Text("上一页") }
                    TextButton({ page++ }, enabled = page * 10 < total) { Text("下一页") }
                }
            }
        }
    }
}

@Composable
private fun ParcelChoice(parcel: MyParcel, select: () -> Unit) {
    Panel(onClick = select) {
        Row(Modifier.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CarrierLogo(parcel.carrierName.orEmpty(), small = true)
            Column(Modifier.weight(1f)) {
                cn.cubby.student.PickupNumber(parcel.pickupCode ?: parcel.parcelId, 20)
                Caption(parcel.carrierName.orEmpty() + " · " + parcel.waybillNo.orEmpty())
            }
            Glyph(Mark.Down, Hint, 18.dp)
        }
    }
}

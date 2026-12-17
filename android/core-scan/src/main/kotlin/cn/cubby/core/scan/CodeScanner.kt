package cn.cubby.core.scan

/** 扫码入口。后续用 CameraX 预览帧和 ML Kit 实现识别。 */
interface CodeScanner {
    fun start(onCode: (String) -> Unit)
    fun stop()
}

package com.example.textureoverlay

/** Общие настройки между экраном приложения и службой оверлея. */
object Shared {
    const val EXTRA_CODE = "code"
    const val EXTRA_DATA = "data"
    const val ACTION_STOP = "com.example.textureoverlay.STOP"

    val MODEL_URLS = arrayOf(
        "https://huggingface.co/Xenova/segformer-b0-finetuned-ade-512-512/resolve/main/onnx/model.onnx",
        "https://huggingface.co/Xenova/segformer-b0-finetuned-ade-512-512/resolve/main/onnx/model_quantized.onnx"
    )

    /** Минимальная площадь области в долях кадра: мелко, средне, крупно. */
    val MIN_FRAC = floatArrayOf(0.0015f, 0.004f, 0.012f)
    val DETAIL_NAMES = arrayOf("мелко", "средне", "крупно")

    @Volatile
    var detail = 1
}

package com.example.textureoverlay

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/** Область одного класса на карте: координаты в клетках карты классов. */
class Det(val cls: Int, val left: Float, val top: Float, val right: Float, val bottom: Float)

class ClassMap(val classes: IntArray, val w: Int, val h: Int)

class Segmenter(modelFile: File, private val longSide: Int = 640) {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private var fixedW = -1
    private var fixedH = -1

    @Volatile
    private var inW = longSide

    @Volatile
    private var inH = longSide

    init {
        val opts = OrtSession.SessionOptions()
        opts.setIntraOpNumThreads(4)
        session = env.createSession(modelFile.absolutePath, opts)
        inputName = session.inputNames.iterator().next()
        val info = session.inputInfo[inputName]!!.info as TensorInfo
        val shape = info.shape
        if (shape.size == 4 && shape[2] > 0 && shape[3] > 0) {
            fixedH = shape[2].toInt()
            fixedW = shape[3].toInt()
        }
        setAspect(16f / 9f)
    }

    /** Подбирает размер входа под пропорции экрана (если модель принимает любой размер). */
    fun setAspect(aspect: Float) {
        if (fixedW > 0) {
            inW = fixedW
            inH = fixedH
            return
        }
        val w: Float
        val h: Float
        if (aspect >= 1f) {
            w = longSide.toFloat()
            h = longSide / aspect
        } else {
            h = longSide.toFloat()
            w = longSide * aspect
        }
        inW = max(32, (w / 32f).roundToInt() * 32)
        inH = max(32, (h / 32f).roundToInt() * 32)
    }

    /** Кадр экрана -> карта классов. */
    fun predict(src: Bitmap): ClassMap {
        val w = inW
        val h = inH
        val n = w * h
        val scaled = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(n)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        if (scaled !== src) scaled.recycle()

        val buf = ByteBuffer.allocateDirect(4 * 3 * n).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until n) {
            val p = px[i]
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            buf.put(i, (r - 0.485f) / 0.229f)
            buf.put(n + i, (g - 0.456f) / 0.224f)
            buf.put(2 * n + i, (b - 0.406f) / 0.225f)
        }
        buf.rewind()

        val tensor = OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, h.toLong(), w.toLong()))
        try {
            session.run(mapOf(inputName to tensor)).use { result ->
                val out = result.get(0) as OnnxTensor
                val shape = out.info.shape
                val channels = shape[1].toInt()
                val oh = shape[2].toInt()
                val ow = shape[3].toInt()
                val on = oh * ow
                val data = FloatArray(channels * on)
                val fb = out.floatBuffer
                fb.rewind()
                fb.get(data)

                val classes = IntArray(on)
                for (p in 0 until on) {
                    var best = 0
                    var bestValue = data[p]
                    for (c in 1 until channels) {
                        val v = data[c * on + p]
                        if (v > bestValue) {
                            bestValue = v
                            best = c
                        }
                    }
                    classes[p] = best
                }
                return ClassMap(classes, ow, oh)
            }
        } finally {
            tensor.close()
        }
    }

    /** Связные области одного класса -> рамки, крупные первыми. */
    fun findDets(map: ClassMap, minFrac: Float): List<Det> {
        val w = map.w
        val h = map.h
        val total = w * h
        val classes = map.classes
        val minArea = max(2, (minFrac * total).toInt())
        val visited = BooleanArray(total)
        val stack = IntArray(total)
        val out = ArrayList<Det>()

        for (start in 0 until total) {
            if (visited[start]) continue
            val cls = classes[start]
            var sp = 0
            stack[sp++] = start
            visited[start] = true
            var minX = w
            var maxX = 0
            var minY = h
            var maxY = 0
            var count = 0
            while (sp > 0) {
                val idx = stack[--sp]
                val x = idx % w
                val y = idx / w
                count++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (x > 0 && !visited[idx - 1] && classes[idx - 1] == cls) {
                    visited[idx - 1] = true
                    stack[sp++] = idx - 1
                }
                if (x < w - 1 && !visited[idx + 1] && classes[idx + 1] == cls) {
                    visited[idx + 1] = true
                    stack[sp++] = idx + 1
                }
                if (y > 0 && !visited[idx - w] && classes[idx - w] == cls) {
                    visited[idx - w] = true
                    stack[sp++] = idx - w
                }
                if (y < h - 1 && !visited[idx + w] && classes[idx + w] == cls) {
                    visited[idx + w] = true
                    stack[sp++] = idx + w
                }
            }
            if (count >= minArea) {
                out.add(Det(cls, minX.toFloat(), minY.toFloat(), (maxX + 1).toFloat(), (maxY + 1).toFloat()))
            }
        }
        out.sortByDescending { (it.right - it.left) * (it.bottom - it.top) }
        return out
    }

    fun close() {
        try {
            session.close()
        } catch (_: Throwable) {
        }
    }
}

package dev.yuuge7.gallery.data.faces

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceLandmark
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max

/**
 * MobileFaceNet (Qualcomm AI Hub export, Apache-2.0 upstream: foamliu/MobileFaceNet).
 * Two inputs per run, img1 and img2: float32 NCHW [1,3,112,112], RGB in 0..1 (normalized inside
 * the graph). Output [2,128]: one embedding per input, flip-augmented, not normalized.
 */
class FaceEmbedder(context: Context) : Closeable {
    private val interpreter: Interpreter
    private val input1 = ByteBuffer.allocateDirect(4 * 3 * SIZE * SIZE).order(ByteOrder.nativeOrder())
    private val input2 = ByteBuffer.allocateDirect(4 * 3 * SIZE * SIZE).order(ByteOrder.nativeOrder())
    private val output = Array(2) { FloatArray(DIM) }
    private val pixels = IntArray(SIZE * SIZE)

    init {
        val fd = context.assets.openFd(MODEL)
        val model = FileInputStream(fd.fileDescriptor).channel.use {
            it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
        fd.close()
        interpreter = Interpreter(model, Interpreter.Options().setNumThreads(4))
    }

    /** Embeds one or two aligned 112×112 crops; results are L2-normalized. */
    fun embed(first: Bitmap, second: Bitmap?): List<FloatArray> {
        fill(input1, first)
        fill(input2, second ?: first)
        interpreter.runForMultipleInputsOutputs(arrayOf<Any>(input1, input2), mapOf<Int, Any>(0 to output))
        val a = Embeddings.normalize(output[0])
        return if (second == null) listOf(a) else listOf(a, Embeddings.normalize(output[1]))
    }

    private fun fill(buffer: ByteBuffer, bitmap: Bitmap) {
        bitmap.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        val plane = SIZE * SIZE
        for (i in 0 until plane) {
            val p = pixels[i]
            buffer.putFloat(i * 4, ((p shr 16) and 0xFF) / 255f)
            buffer.putFloat((plane + i) * 4, ((p shr 8) and 0xFF) / 255f)
            buffer.putFloat((2 * plane + i) * 4, (p and 0xFF) / 255f)
        }
        buffer.rewind()
    }

    override fun close() = interpreter.close()

    companion object {
        const val SIZE = 112
        const val DIM = 128
        private const val MODEL = "models/face_recognizer.tflite"

        /**
         * The template's five points in order: image-left eye, image-right eye, nose,
         * image-left mouth corner, image-right mouth corner. ML Kit's left/right naming does not
         * reliably say which side of the image a point is on (on device, LEFT_EYE is the image-left
         * eye), and a mirrored order makes the similarity fit collapse, so pairs are ordered by x.
         */
        private fun templatePoints(face: Face): List<Pair<Float, Float>>? {
            fun p(type: Int) = face.getLandmark(type)?.position?.let { it.x to it.y }
            val eyes = listOf(p(FaceLandmark.LEFT_EYE) ?: return null, p(FaceLandmark.RIGHT_EYE) ?: return null)
                .sortedBy { it.first }
            val nose = p(FaceLandmark.NOSE_BASE) ?: return null
            val mouth = listOf(p(FaceLandmark.MOUTH_LEFT) ?: return null, p(FaceLandmark.MOUTH_RIGHT) ?: return null)
                .sortedBy { it.first }
            return listOf(eyes[0], eyes[1], nose, mouth[0], mouth[1])
        }

        /** [FaceQuality.sharpness] of an aligned crop. */
        fun sharpness(crop: Bitmap): Float {
            val px = IntArray(crop.width * crop.height)
            crop.getPixels(px, 0, crop.width, 0, 0, crop.width, crop.height)
            return FaceQuality.sharpness(px, crop.width, crop.height)
        }

        /** Warps the face onto the recognizer's 112×112 landmark template (box crop as fallback). */
        fun alignedCrop(source: Bitmap, face: Face): Bitmap {
            val out = createBitmap(SIZE, SIZE)
            val matrix = Matrix()
            val points = templatePoints(face)
            if (points != null) {
                val s = FaceAlign.fit(points, FaceAlign.TEMPLATE_112)
                matrix.setValues(floatArrayOf(s.a, -s.b, s.tx, s.b, s.a, s.ty, 0f, 0f, 1f))
            } else {
                val box = face.boundingBox
                val side = max(box.width(), box.height()) * 1.1f
                val left = box.exactCenterX() - side / 2
                val top = box.exactCenterY() - side / 2
                matrix.setTranslate(-left, -top)
                matrix.postScale(SIZE / side, SIZE / side)
            }
            Canvas(out).drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            return out
        }
    }
}

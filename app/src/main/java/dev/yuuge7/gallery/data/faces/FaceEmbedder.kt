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
 * AdaFace IR-18 (Kim et al., "AdaFace: Quality Adaptive Margin for Face Recognition", 2022),
 * trained on WebFace4M; weights from CVLFace (huggingface.co/minchul/cvlface_adaface_ir18_webface4m),
 * converted to LiteRT with int8 weights. On the hard IJB-C benchmark it verifies about 96% of
 * same-person pairs at a one-in-10,000 false match rate, where MobileFaceNet-class models manage
 * roughly 89%; that gap is the difference between look-alikes kept apart or merged.
 * Input float32 NHWC [1,112,112,3], RGB in 0..1 (normalized inside the graph). Output [1,512]: the
 * crop's embedding plus its mirror image's (also inside the graph), not normalized.
 */
class FaceEmbedder(context: Context) : Closeable {
    private val interpreter: Interpreter
    private val input = ByteBuffer.allocateDirect(4 * 3 * SIZE * SIZE).order(ByteOrder.nativeOrder())
    private val output = Array(1) { FloatArray(DIM) }
    private val pixels = IntArray(SIZE * SIZE)

    init {
        val fd = context.assets.openFd(MODEL)
        val model = FileInputStream(fd.fileDescriptor).channel.use {
            it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
        fd.close()
        interpreter = Interpreter(model, Interpreter.Options().setNumThreads(4))
    }

    /** Embeds one aligned 112×112 crop; the result is L2-normalized. Not thread-safe. */
    fun embed(crop: Bitmap): FloatArray {
        crop.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        for (i in 0 until SIZE * SIZE) {
            val p = pixels[i]
            input.putFloat(i * 12, ((p shr 16) and 0xFF) / 255f)
            input.putFloat(i * 12 + 4, ((p shr 8) and 0xFF) / 255f)
            input.putFloat(i * 12 + 8, (p and 0xFF) / 255f)
        }
        input.rewind()
        interpreter.run(input, output)
        return Embeddings.normalize(output[0].copyOf())
    }

    override fun close() = interpreter.close()

    companion object {
        const val SIZE = 112
        const val DIM = 512

        /** Bytes of a stored embedding from this model; older ones (another model) are skipped. */
        const val BYTES = DIM * 4
        private const val MODEL = "models/face_embedder.tflite"

        /**
         * Four template points in order: image-left eye, image-right eye, image-left mouth
         * corner, image-right mouth corner. The template's nose point is the nose tip, but ML Kit
         * only gives the nose base, which would pull every face up; eyes and mouth alone align as
         * well (measured: same accuracy as five points with a true nose tip).
         * ML Kit's left/right naming does not reliably say which side of the image a point is on
         * (on device, LEFT_EYE is the image-left eye), and a mirrored order makes the similarity
         * fit collapse, so pairs are ordered by x.
         */
        private fun templatePoints(face: Face): List<Pair<Float, Float>>? {
            fun p(type: Int) = face.getLandmark(type)?.position?.let { it.x to it.y }
            val eyes = listOf(p(FaceLandmark.LEFT_EYE) ?: return null, p(FaceLandmark.RIGHT_EYE) ?: return null)
                .sortedBy { it.first }
            val mouth = listOf(p(FaceLandmark.MOUTH_LEFT) ?: return null, p(FaceLandmark.MOUTH_RIGHT) ?: return null)
                .sortedBy { it.first }
            return listOf(eyes[0], eyes[1], mouth[0], mouth[1])
        }

        private val TEMPLATE_4 = FaceAlign.TEMPLATE_112.let { listOf(it[0], it[1], it[3], it[4]) }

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
                val s = FaceAlign.fit(points, TEMPLATE_4)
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

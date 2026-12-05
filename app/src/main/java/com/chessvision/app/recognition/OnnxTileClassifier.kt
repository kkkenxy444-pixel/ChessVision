package com.chessvision.app.recognition

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.content.Context
import com.chessvision.app.core.SquareContent
import java.io.IOException
import java.nio.FloatBuffer

/**
 * Thrown when the offline ONNX model or native runtime fails to load or initialize.
 */
class ModelLoadException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Offline ONNX Runtime inference wrapper for Fenshot's `chess-tiles-v2.onnx` model.
 *
 * Model contract verified from `tools/tile-classifier/train.py` and `chess-tiles-v2.onnx`:
 * - Input tensor `"tiles"`: `float32`, shape `[64, 1024]`, values normalized to `[0, 1]`.
 * - Output tensor `"probs"`: `float32`, shape `[64, 13]`, softmax probabilities for `"1KQRBNPkqrbnp"`.
 *
 * Reuses a single [OrtSession] across frames and only recreates it if [configureThreads] changes
 * the requested intra-op thread count.
 */
class OnnxTileClassifier(
    private val modelBytesProvider: () -> ByteArray,
    intraOpThreads: Int = DEFAULT_INTRA_OP_THREADS
) : TileClassifier {

    private val lock = Any()

    @Volatile
    private var env: OrtEnvironment? = null

    @Volatile
    private var session: OrtSession? = null

    @Volatile
    private var sessionOptions: OrtSession.SessionOptions? = null

    @Volatile
    private var currentIntraOpThreads: Int = intraOpThreads.coerceIn(1, 4)

    @Volatile
    private var closed: Boolean = false

    fun warmUp() {
        ensureSession()
    }

    fun configureThreads(threads: Int) {
        val clamped = threads.coerceIn(1, 4)
        synchronized(lock) {
            if (clamped == currentIntraOpThreads) return
            currentIntraOpThreads = clamped
            if (session != null) {
                runCatching { session?.close() }
                runCatching { sessionOptions?.close() }
                session = null
                sessionOptions = null
            }
        }
    }

    override fun isReady(): Boolean = synchronized(lock) {
        !closed && session != null
    }

    override fun classifyTiles(tilesInput: FloatArray): FloatArray {
        require(tilesInput.size == TileExtractor.MODEL_INPUT_FLOATS) {
            "Expected ${TileExtractor.MODEL_INPUT_FLOATS} float inputs ([64, 1024]), got ${tilesInput.size}."
        }
        val activeSession = ensureSession()
        val activeEnv = env ?: throw ModelLoadException("ONNX Runtime environment is unavailable.")
        val inputShape = longArrayOf(
            SquareContent.BOARD_SQUARES.toLong(),
            TileExtractor.TILE_INPUT_SIZE.toLong()
        )

        return synchronized(lock) {
            check(!closed) { "OnnxTileClassifier has already been closed." }
            try {
                OnnxTensor.createTensor(activeEnv, FloatBuffer.wrap(tilesInput), inputShape).use { inputTensor ->
                    activeSession.run(mapOf(INPUT_NAME to inputTensor)).use { result ->
                        val outputValue = result.get(OUTPUT_NAME).orElse(null)
                            ?: throw IllegalStateException("Model output '$OUTPUT_NAME' is missing.")
                        val outputTensor = outputValue as? OnnxTensor
                            ?: throw IllegalStateException("Model output '$OUTPUT_NAME' is not an OnnxTensor.")
                        val floatBuffer = outputTensor.floatBuffer
                        val expectedSize = SquareContent.BOARD_SQUARES * SquareContent.CLASS_COUNT
                        check(floatBuffer.remaining() == expectedSize) {
                            "Expected $expectedSize output floats ([64, 13]), got ${floatBuffer.remaining()}."
                        }
                        val probs = FloatArray(expectedSize)
                        floatBuffer.get(probs)
                        probs
                    }
                }
            } catch (e: UnsatisfiedLinkError) {
                throw ModelLoadException(
                    "ONNX Runtime native library is unavailable on this device ABI.",
                    e
                )
            } catch (e: OrtException) {
                throw ModelLoadException("ONNX inference failed: ${e.message}", e)
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { session?.close() }
            runCatching { sessionOptions?.close() }
            session = null
            sessionOptions = null
            env = null
        }
    }

    private fun ensureSession(): OrtSession {
        session?.let { existing ->
            if (!closed) return existing
        }
        return synchronized(lock) {
            check(!closed) { "OnnxTileClassifier has already been closed." }
            session?.let { return@synchronized it }

            try {
                val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
                val options = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(currentIntraOpThreads)
                }
                val modelBytes = modelBytesProvider()
                val created = ortEnv.createSession(modelBytes, options)
                sessionOptions = options
                session = created
                created
            } catch (e: UnsatisfiedLinkError) {
                throw ModelLoadException(
                    "ONNX Runtime native library is unavailable on this device ABI.",
                    e
                )
            } catch (e: IOException) {
                throw ModelLoadException(
                    "Failed to load offline chess recognition model from assets.",
                    e
                )
            } catch (e: OrtException) {
                throw ModelLoadException(
                    "Failed to initialize ONNX Runtime session: ${e.message}",
                    e
                )
            }
        }
    }

    companion object {
        const val DEFAULT_MODEL_ASSET = "chess-tiles-v2.onnx"
        const val INPUT_NAME = "tiles"
        const val OUTPUT_NAME = "probs"
        const val DEFAULT_INTRA_OP_THREADS = 2

        fun fromAssets(
            context: Context,
            assetName: String = DEFAULT_MODEL_ASSET,
            intraOpThreads: Int = DEFAULT_INTRA_OP_THREADS
        ): OnnxTileClassifier {
            val appContext = context.applicationContext
            return OnnxTileClassifier(
                modelBytesProvider = {
                    appContext.assets.open(assetName).use { it.readBytes() }
                },
                intraOpThreads = intraOpThreads
            )
        }
    }
}

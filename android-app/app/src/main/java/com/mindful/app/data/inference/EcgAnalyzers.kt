package com.mindful.app.data.inference

import android.content.Context
import com.mindful.app.domain.model.StressModelInfo
import com.mindful.app.inference.CnnBiLstmEcgModel
import com.mindful.app.inference.EcgHeartRate
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What the analysers need from the models: one 60 s window of raw ECG in, a
 * stress-condition probability and a heart rate out. An interface, so the
 * stream and recording logic can be tested without the real weights.
 */
interface EcgAnalyzers {
    val info: StressModelInfo
    val rateHz: Double
    val windowSamples: Int
    val strideSamples: Int

    /** Probability, or null when the window is flat. */
    fun stressProbability(raw: DoubleArray): Double?

    /** Heart rate in bpm when the window passes the RR-interval rule, else the reason it did not. */
    fun heartRate(raw: DoubleArray): Pair<Double?, String?>
}

/** Loads the models from the app assets once, off the main thread. */
interface EcgAnalyzerProvider {
    suspend fun get(): EcgAnalyzers
}

class ModelEcgAnalyzers(private val model: CnnBiLstmEcgModel, private val hr: EcgHeartRate) : EcgAnalyzers {
    override val info = StressModelInfo(
        modelId = model.spec.modelId,
        threshold = model.spec.threshold,
        notValidated = model.spec.notValidated,
        weightsSha256 = model.spec.weightsSha256
    )
    override val rateHz = model.spec.rateHz
    override val windowSamples = model.spec.samples
    override val strideSamples = (model.spec.strideSeconds * model.spec.rateHz).toInt()

    init {
        require(hr.rateHz == model.spec.rateHz) { "R-peak detector and model rates differ" }
    }

    override fun stressProbability(raw: DoubleArray): Double? = model.predictRaw(raw)

    override fun heartRate(raw: DoubleArray): Pair<Double?, String?> {
        val r = hr.analyse(raw)
        return r.heartRateBpm to r.rejection
    }
}

@Singleton
class AssetEcgAnalyzerProvider @Inject constructor(
    @ApplicationContext private val context: Context
) : EcgAnalyzerProvider {
    private val lock = Mutex()
    private var loaded: EcgAnalyzers? = null

    override suspend fun get(): EcgAnalyzers = lock.withLock {
        loaded ?: withContext(Dispatchers.IO) {
            val assets = context.assets
            val model = CnnBiLstmEcgModel.load(
                assets.open(MODEL_SPEC).bufferedReader().use { it.readText() },
                assets.open(MODEL_WEIGHTS).use { it.readBytes() }
            )
            val hr = EcgHeartRate.load(assets.open(RPEAK_SPEC).bufferedReader().use { it.readText() })
            ModelEcgAnalyzers(model, hr)
        }.also { loaded = it }
    }

    private companion object {
        const val MODEL_SPEC = "models/aimh_cnn_bilstm_ecg.json"
        const val MODEL_WEIGHTS = "models/aimh_cnn_bilstm_ecg.bin"
        const val RPEAK_SPEC = "models/aimh_rpeak_125hz.json"
    }
}

package it.mariodelucia.podsmanager

/**
 * Stato delle AirPods letto dal pacchetto Bluetooth LE "proximity pairing"
 * che le cuffie trasmettono di continuo (Apple, company id 0x004C, tipo 0x07).
 * Le percentuali arrivano a scatti del 10%.
 */
data class PodsStatus(
    val modelId: Int,
    val modelName: String,
    val left: Int?,
    val right: Int?,
    val caseBattery: Int?,
    val leftCharging: Boolean,
    val rightCharging: Boolean,
    val caseCharging: Boolean,
    val leftInEar: Boolean,
    val rightInEar: Boolean,
    val rssi: Int,
    val timestamp: Long,
    val rawHex: String,
    /** Coperchio aperto (affidabile solo se trasmette una cuffia nella custodia). */
    val lidOpen: Boolean? = null
) {
    val podsInEar: Int
        get() = (if (leftInEar) 1 else 0) + (if (rightInEar) 1 else 0)
}

object AirPodsParser {
    const val APPLE_COMPANY_ID = 0x004C

    /** Filtro di scansione: primo byte = 0x07 (proximity pairing). */
    val FILTER_DATA = byteArrayOf(0x07, 0x00)
    val FILTER_MASK = byteArrayOf(0xFF.toByte(), 0x00)

    private val MODELS = mapOf(
        0x0220 to "AirPods (1ª gen.)",
        0x0F20 to "AirPods (2ª gen.)",
        0x1320 to "AirPods (3ª gen.)",
        0x1920 to "AirPods 4",
        0x1B20 to "AirPods 4 ANC",
        0x0E20 to "AirPods Pro",
        0x1420 to "AirPods Pro 2",
        0x2420 to "AirPods Pro 2 (USB-C)",
        0x0A20 to "AirPods Max",
        0x1F20 to "AirPods Max (USB-C)"
    )

    fun parse(data: ByteArray?, rssi: Int, now: Long): PodsStatus? {
        if (data == null || data.size < 9) return null
        if (data[0].toInt() != 0x07) return null

        fun u(i: Int) = data[i].toInt() and 0xFF

        val modelId = (u(3) shl 8) or u(4)
        val status = u(5)
        val pods = u(6)
        val flags = u(7)

        // Bit 5 dello stato: la cuffia "principale" che trasmette è la sinistra
        val leftIsPrimary = (status and 0x20) != 0

        val primaryLevel = level(pods and 0x0F)
        val secondaryLevel = level((pods shr 4) and 0x0F)
        val caseLevel = level(flags and 0x0F)

        val charge = (flags shr 4) and 0x0F
        val primaryCharging = (charge and 0x01) != 0
        val secondaryCharging = (charge and 0x02) != 0
        val caseCharging = (charge and 0x04) != 0

        // In-ear: bit 1 / bit 3, scambiati quando la principale è la destra ("flipped"),
        // e di nuovo quando la cuffia che trasmette è nella custodia (bit 6)
        val thisInCase = (status and 0x40) != 0
        val flipped = !leftIsPrimary
        val xorFactor = flipped xor thisInCase
        val bit1 = (status and 0x02) != 0
        val bit3 = (status and 0x08) != 0
        val leftCh = if (leftIsPrimary) primaryCharging else secondaryCharging
        val rightCh = if (leftIsPrimary) secondaryCharging else primaryCharging
        // Una cuffia in carica è nella custodia, quindi non nell'orecchio
        val leftEar = (if (xorFactor) bit3 else bit1) && !leftCh
        val rightEar = (if (xorFactor) bit1 else bit3) && !rightCh

        return PodsStatus(
            modelId = modelId,
            modelName = MODELS[modelId] ?: "AirPods",
            left = if (leftIsPrimary) primaryLevel else secondaryLevel,
            right = if (leftIsPrimary) secondaryLevel else primaryLevel,
            // La batteria della custodia è affidabile solo se la cuffia che trasmette
            // è nella custodia (bit 6) o se lo sono entrambe (bit 2)
            caseBattery = if ((status and 0x44) != 0) caseLevel else null,
            leftCharging = leftCh,
            rightCharging = rightCh,
            caseCharging = caseCharging,
            leftInEar = leftEar,
            rightInEar = rightEar,
            rssi = rssi,
            timestamp = now,
            rawHex = data.take(11).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) },
            lidOpen = if ((status and 0x44) != 0) (u(8) and 0x08) == 0 else null
        )
    }

    /** 0..10 = percentuale/10, 15 = non disponibile. */
    private fun level(n: Int): Int? = if (n in 0..10) n * 10 else null
}

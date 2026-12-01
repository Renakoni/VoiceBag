package dev.renakoni.voicebox.studio

import java.math.BigDecimal
import java.math.RoundingMode

internal fun formatStorageSize(bytes: Long): String {
    val gigabytes = bytes > 900_000_000L
    val value = BigDecimal.valueOf(bytes, if (gigabytes) 9 else 6).setScale(2, RoundingMode.HALF_UP)
    return value.toPlainString() + if (gigabytes) " GB" else " MB"
}

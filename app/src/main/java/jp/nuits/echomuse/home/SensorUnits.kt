package jp.nuits.echomuse.home

import java.math.BigDecimal
import java.math.RoundingMode

internal val Slot.unitChoices: List<String>
    get() = when (this) {
        Slot.TEMPERATURE -> listOf("°C", "°F", "K")
        Slot.HUMIDITY -> listOf("%", "‰")
        Slot.CO2 -> listOf("ppm", "ppb", "%")
        else -> emptyList()
    }

private val ratios = mapOf("%" to 0.01, "‰" to 0.001, "ppm" to 1e-6, "ppb" to 1e-9)

internal fun sensorReading(slot: Slot, entity: Entity, requested: String?): Pair<String, String> {
    val source = entity.unit?.ifBlank { null } ?: slot.unit
    val target = requested ?: source
    val raw = entity.state
    if (target.isEmpty() || target == source || target !in slot.unitChoices) return raw to target
    val value = raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return raw to source
    val celsius = when (source) {
        "°C", "℃" -> value
        "°F", "℉" -> (value - 32) / 1.8
        "K" -> value - 273.15
        else -> null
    }
    val converted = when {
        celsius != null && target == "°F" -> celsius * 1.8 + 32
        celsius != null && target == "°C" -> celsius
        celsius != null && target == "K" -> celsius + 273.15
        source in ratios && target in ratios -> value * ratios.getValue(source) / ratios.getValue(target)
        // Do not relabel unrelated quantities with a preset conversion unit.
        else -> return raw to source
    }
    if (!converted.isFinite()) return raw to source
    val precision = if (target == "%" && slot == Slot.CO2) 7 else 2
    return BigDecimal.valueOf(converted).setScale(precision, RoundingMode.HALF_UP)
        .stripTrailingZeros().toPlainString() to target
}

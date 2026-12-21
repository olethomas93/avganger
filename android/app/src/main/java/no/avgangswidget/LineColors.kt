package no.avgangswidget

import android.graphics.Color

/** Linjefarger: Enturs egne farger når de finnes, ellers en farge per transportmiddel. */
object LineColors {
    fun fallbackHex(mode: String) = when (mode) {
        "tram" -> "1976D2"
        "metro" -> "EF6C00"
        "rail" -> "2E7D32"
        "water" -> "00838F"
        "coach" -> "7B1FA2"
        else -> "D32F2F"
    }

    fun background(hex: String?, mode: String): Int = Color.parseColor("#" + (hex ?: fallbackHex(mode)))
    fun text(hex: String?): Int = Color.parseColor("#" + (hex ?: "FFFFFF"))

    /**
     * Teksten i linjemerket. Ferger og hurtigbåter får et båtikon; de har ofte tomt eller langt
     * internt rutenummer (f.eks. «1018»), og da vises bare ikonet.
     */
    fun label(code: String?, mode: String): String {
        val c = code?.trim().orEmpty()
        return when {
            mode == "water" && (c.isEmpty() || c.length > 3) -> "⛴"
            mode == "water" -> "⛴ $c"
            c.isEmpty() -> when (mode) { "rail" -> "🚆"; "tram" -> "🚋"; "metro" -> "🚇"; else -> "🚌" }
            else -> c
        }
    }

    /** «Kai» for båt, ellers «Plattform». */
    fun quayLabel(mode: String) = if (mode == "water") "Kai" else "Plattform"
}

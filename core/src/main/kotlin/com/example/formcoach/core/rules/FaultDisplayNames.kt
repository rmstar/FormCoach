package com.example.formcoach.core.rules

/**
 * Maps internal biomechanical rule & event IDs (DL-*, SQ-*, BP-*, OP-*) to clear,
 * plain-English consumer titles and visual explanations so internal catalog codes
 * never leak into user-facing screens.
 */
object FaultDisplayNames {

    private val TITLES: Map<String, String> = mapOf(
        // Deadlift
        "DL-1" to "Bar Forward of Mid-Foot",
        "DL-2" to "Shoulders Out of Position at Setup",
        "DL-3" to "Hips Too High at Setup",
        "DL-4" to "Hips Too Low at Setup",
        "DL-5" to "Flat Back Setup Check",
        "DL-6" to "Bent Elbows During Pull",
        "DL-7" to "Hips Shot Up Early",
        "DL-8" to "Bar Drifted Away From Legs",
        "DL-9" to "Soft Hip or Knee Lockout",
        "DL-10" to "Leaning Back at Lockout",
        "DL-11" to "Knees Bent Too Early on Descent",
        "DL-12" to "Lower Back Rounding",
        "DL-13" to "Uneven Bar Pull",

        // Back Squat
        "SQ-1" to "Above Target Squat Depth",
        "SQ-2" to "Hips Rose Faster Than Chest",
        "SQ-3" to "Bar Drifted Forward",
        "SQ-4" to "Heels Lifted Off Floor",
        "SQ-5" to "Short Pause at Bottom",
        "SQ-6" to "Incomplete Lockout at Top",
        "SQ-7" to "Bounced Out of Bottom",
        "SQ-8" to "Knees Caving Inward",
        "SQ-9" to "Pelvic Wink at Bottom",
        "SQ-10" to "Uneven Squat Ascent",

        // Bench Press
        "BP-1" to "Touch Point Too High or Low",
        "BP-2" to "Forearms Not Vertical at Chest",
        "BP-3" to "Straight-Up Press Path",
        "BP-4" to "Hips Lifted Off Bench",
        "BP-5" to "Uneven Lockout Speed",
        "BP-6" to "Unstable Foot Position",
        "BP-7" to "Soft Elbow Lockout",
        "BP-8" to "Elbows Flaring Wide",
        "BP-9" to "Wrists Bent Back",

        // Overhead Press
        "OP-1" to "Excessive Lean Back",
        "OP-2" to "Bar Looped Forward Around Face",
        "OP-3" to "Bar Forward at Overhead Lockout",
        "OP-4" to "Elbows Behind Bar at Rack",
        "OP-5" to "Used Leg Drive (Push Press)",
        "OP-6" to "Wrists or Forearms Unstacked",

        // Live coaching events
        "FRAMING_READY" to "Camera Framed",
        "POSITIVE_BETTER" to "Improved Rep",
        "POSITIVE_GOOD" to "Clean Rep"
    )

    fun titleFor(faultIdOrTitle: String, fallbackTitle: String? = null): String {
        val cleanFallback = fallbackTitle?.let(::stripInternalCodes)?.takeIf { it.isNotBlank() }
        val mapped = TITLES[faultIdOrTitle.trim().uppercase()]
        return cleanFallback ?: mapped ?: stripInternalCodes(faultIdOrTitle).ifBlank { "Technique Note" }
    }

    fun shortLabelForFaultId(faultId: String): String {
        return TITLES[faultId.trim().uppercase()] ?: stripInternalCodes(faultId).ifBlank { "Form Check" }
    }

    /**
     * Strips trailing/inline internal codes like "(DL-7)", "[OVL-7]", "(DEV-6)" from display text.
     */
    fun stripInternalCodes(raw: String): String {
        return raw
            .replace(Regex("""\s*\((?:DL|SQ|BP|OP|DEV|OVL|GEM|SEG|CUE|CAM|FRM|POSE|PRIV|SAFE)-\d+[A-Za-z0-9_.\-]*\)"""), "")
            .replace(Regex("""^(?:DL|SQ|BP|OP)-\d+\s*[:\-–—]\s*"""), "")
            .trim()
    }
}

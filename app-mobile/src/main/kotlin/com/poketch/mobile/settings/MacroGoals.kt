package com.poketch.mobile.settings

/**
 * User-configurable macro split, stored as percentages of the daily calorie ceiling.
 * Percentages are normalized before use so a partially edited form can never
 * produce a nonsensical target.
 */
data class MacroGoals(
    val proteinPercent: Int = 30,
    val carbsPercent: Int = 40,
    val fatPercent: Int = 30
) {
    fun normalized(): MacroGoals {
        val p = proteinPercent.coerceAtLeast(0)
        val c = carbsPercent.coerceAtLeast(0)
        val f = fatPercent.coerceAtLeast(0)
        val total = p + c + f
        if (total <= 0) return DEFAULT

        val protein = (p * 100) / total
        val carbs = (c * 100) / total
        val fat = 100 - protein - carbs
        return MacroGoals(protein, carbs, fat)
    }

    companion object {
        val DEFAULT = MacroGoals(proteinPercent = 30, carbsPercent = 40, fatPercent = 30)

        /** Macro splits commonly recommended by fitness trackers. */
        val PRESETS = listOf(
            MacroGoals(30, 40, 30),
            MacroGoals(40, 30, 30),
            MacroGoals(35, 35, 30),
            MacroGoals(25, 45, 30)
        )
    }
}

data class MacroGoalGrams(
    val proteinG: Int,
    val carbsG: Int,
    val fatG: Int
)

/**
 * Converts a macro percentage split into gram targets for a calorie ceiling.
 * Protein and carbs are 4 kcal/g, fat is 9 kcal/g.
 */
object MacroGoalCalculator {

    fun gramsFor(caloriesKcal: Int, goals: MacroGoals): MacroGoalGrams {
        val normalized = goals.normalized()
        val kcal = caloriesKcal.coerceAtLeast(0)
        val protein = ((kcal * normalized.proteinPercent / 100.0) / 4.0).toInt()
        val carbs = ((kcal * normalized.carbsPercent / 100.0) / 4.0).toInt()
        val fat = ((kcal * normalized.fatPercent / 100.0) / 9.0).toInt()
        return MacroGoalGrams(proteinG = protein, carbsG = carbs, fatG = fat)
    }
}

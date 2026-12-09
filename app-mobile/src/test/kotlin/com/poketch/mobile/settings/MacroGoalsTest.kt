package com.poketch.mobile.settings

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MacroGoalsTest {

    @Test
    fun defaultSplitIsNormalized() {
        val normalized = MacroGoals.DEFAULT.normalized()

        assertThat(normalized.proteinPercent + normalized.carbsPercent + normalized.fatPercent)
            .isEqualTo(100)
    }

    @Test
    fun normalizationScalesToHundred() {
        val normalized = MacroGoals(30, 30, 30).normalized()

        assertThat(normalized.proteinPercent).isEqualTo(33)
        assertThat(normalized.carbsPercent).isEqualTo(33)
        assertThat(normalized.fatPercent).isEqualTo(34)
    }

    @Test
    fun negativeValuesAreClampedBeforeNormalizing() {
        val normalized = MacroGoals(-10, 50, 50).normalized()

        assertThat(normalized.proteinPercent + normalized.carbsPercent + normalized.fatPercent)
            .isEqualTo(100)
        assertThat(normalized.proteinPercent).isAtLeast(0)
    }

    @Test
    fun allZeroFallsBackToDefault() {
        val normalized = MacroGoals(0, 0, 0).normalized()

        assertThat(normalized).isEqualTo(MacroGoals.DEFAULT)
    }

    @Test
    fun gramsUseFourFourNineCalorieFactors() {
        val grams = MacroGoalCalculator.gramsFor(
            caloriesKcal = 2000,
            goals = MacroGoals(30, 40, 30)
        )

        // 2000 kcal * 30% / 4 = 150g, * 40% / 4 = 200g, * 30% / 9 = 66g
        assertThat(grams.proteinG).isEqualTo(150)
        assertThat(grams.carbsG).isEqualTo(200)
        assertThat(grams.fatG).isEqualTo(66)
    }

    @Test
    fun zeroCaloriesYieldZeroGrams() {
        val grams = MacroGoalCalculator.gramsFor(caloriesKcal = 0, goals = MacroGoals.DEFAULT)

        assertThat(grams.proteinG).isEqualTo(0)
        assertThat(grams.carbsG).isEqualTo(0)
        assertThat(grams.fatG).isEqualTo(0)
    }
}

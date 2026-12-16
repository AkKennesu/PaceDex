package com.poketch.core.domain.repository

import com.poketch.core.domain.model.ActivityLevel
import com.poketch.core.domain.model.BiologicalSex
import com.poketch.core.domain.model.DeficitTier
import com.poketch.core.domain.model.UserProfile
import kotlinx.coroutines.flow.Flow

interface UserRepository {
    fun observeUserProfile(): Flow<UserProfile?>
    suspend fun getUserProfile(): UserProfile?
    suspend fun saveUserProfile(
        ageYears: Int,
        sex: BiologicalSex,
        heightCm: Double,
        weightKg: Double,
        activityLevel: ActivityLevel,
        deficitTier: DeficitTier,
        dailyWaterGoalMl: Int = 2500,
        activeBuddyPokemonId: Int = 1
    ) {
        saveUserProfile(
            ageYears = ageYears,
            sex = sex,
            heightCm = heightCm,
            weightKg = weightKg,
            activityLevel = activityLevel,
            deficitTier = deficitTier,
            dailyDeficitKcal = deficitTier.dailyDeficitKcal,
            dailyWaterGoalMl = dailyWaterGoalMl,
            activeBuddyPokemonId = activeBuddyPokemonId
        )
    }

    suspend fun saveUserProfile(
        ageYears: Int,
        sex: BiologicalSex,
        heightCm: Double,
        weightKg: Double,
        activityLevel: ActivityLevel,
        deficitTier: DeficitTier,
        dailyDeficitKcal: Int,
        dailyWaterGoalMl: Int = 2500,
        activeBuddyPokemonId: Int = 1
    ) {
        saveUserProfile(
            ageYears = ageYears,
            sex = sex,
            heightCm = heightCm,
            weightKg = weightKg,
            activityLevel = activityLevel,
            deficitTier = deficitTier,
            dailyWaterGoalMl = dailyWaterGoalMl,
            activeBuddyPokemonId = activeBuddyPokemonId
        )
    }
    suspend fun upsertUserProfile(profile: UserProfile)
    suspend fun updateActiveBuddy(pokemonId: Int)

    /**
     * Persists a normalized macro split (percent of daily calories). The default
     * implementation reuses [getUserProfile]/[upsertUserProfile] so lightweight
     * test fakes only need to implement the core CRUD methods.
     */
    suspend fun updateMacroGoals(
        proteinGoalPercent: Int,
        carbsGoalPercent: Int,
        fatGoalPercent: Int
    ) {
        val existing = getUserProfile() ?: return
        val p = proteinGoalPercent.coerceIn(0, 100)
        val c = carbsGoalPercent.coerceIn(0, 100)
        val f = fatGoalPercent.coerceIn(0, 100)
        val total = p + c + f
        val normalizedProtein: Int
        val normalizedCarbs: Int
        val normalizedFat: Int
        if (total <= 0) {
            normalizedProtein = 30
            normalizedCarbs = 40
            normalizedFat = 30
        } else {
            normalizedProtein = (p * 100) / total
            normalizedCarbs = (c * 100) / total
            normalizedFat = 100 - normalizedProtein - normalizedCarbs
        }
        upsertUserProfile(
            existing.copy(
                proteinGoalPercent = normalizedProtein,
                carbsGoalPercent = normalizedCarbs,
                fatGoalPercent = normalizedFat,
                updatedAtEpochMillis = System.currentTimeMillis()
            )
        )
    }
}

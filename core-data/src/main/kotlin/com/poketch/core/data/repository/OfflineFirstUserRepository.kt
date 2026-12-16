package com.poketch.core.data.repository

import com.poketch.core.data.local.dao.UserDao
import com.poketch.core.data.local.entity.toDomain
import com.poketch.core.data.local.entity.toEntity
import com.poketch.core.domain.calculator.CalorieDeficitCalculator
import com.poketch.core.domain.model.ActivityLevel
import com.poketch.core.domain.model.BiologicalSex
import com.poketch.core.domain.model.DeficitTier
import com.poketch.core.domain.model.UserProfile
import com.poketch.core.domain.repository.UserRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OfflineFirstUserRepository @Inject constructor(
    private val userDao: UserDao
) : UserRepository {

    override fun observeUserProfile(): Flow<UserProfile?> {
        return userDao.observeUserProfile().map { it?.toDomain() }
    }

    override suspend fun getUserProfile(): UserProfile? {
        return userDao.getUserProfileOnce()?.toDomain()
    }

    override suspend fun saveUserProfile(
        ageYears: Int,
        sex: BiologicalSex,
        heightCm: Double,
        weightKg: Double,
        activityLevel: ActivityLevel,
        deficitTier: DeficitTier,
        dailyDeficitKcal: Int,
        dailyWaterGoalMl: Int,
        activeBuddyPokemonId: Int
    ) {
        val summary = CalorieDeficitCalculator.calculateTargetCeiling(
            ageYears = ageYears,
            sex = sex,
            heightCm = heightCm,
            weightKg = weightKg,
            activityLevel = activityLevel,
            dailyDeficitKcal = dailyDeficitKcal
        )

        val resolvedTier = when (dailyDeficitKcal) {
            250 -> DeficitTier.MILD
            500 -> DeficitTier.STANDARD
            750 -> DeficitTier.AGGRESSIVE
            else -> DeficitTier.CUSTOM
        }

        // Preserve the trainer's macro split across biometric edits.
        val existing = userDao.getUserProfileOnce()

        val updatedProfile = UserProfile(
            id = 1,
            ageYears = ageYears,
            sex = sex,
            heightCm = heightCm,
            weightKg = weightKg,
            activityLevel = activityLevel,
            deficitTier = if (deficitTier != DeficitTier.CUSTOM) deficitTier else resolvedTier,
            dailyDeficitGoalKcal = dailyDeficitKcal,
            bmrKcal = summary.bmrKcal,
            tdeeKcal = summary.tdeeKcal,
            targetCalorieCeiling = summary.targetCalorieCeiling,
            dailyWaterGoalMl = dailyWaterGoalMl,
            activeBuddyPokemonId = activeBuddyPokemonId,
            updatedAtEpochMillis = System.currentTimeMillis(),
            proteinGoalPercent = existing?.proteinGoalPercent ?: 30,
            carbsGoalPercent = existing?.carbsGoalPercent ?: 40,
            fatGoalPercent = existing?.fatGoalPercent ?: 30
        )

        userDao.upsertUserProfile(updatedProfile.toEntity())
    }

    override suspend fun saveUserProfile(
        ageYears: Int,
        sex: BiologicalSex,
        heightCm: Double,
        weightKg: Double,
        activityLevel: ActivityLevel,
        deficitTier: DeficitTier,
        dailyWaterGoalMl: Int,
        activeBuddyPokemonId: Int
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

    override suspend fun upsertUserProfile(profile: UserProfile) {
        userDao.upsertUserProfile(profile.toEntity())
    }

    override suspend fun updateActiveBuddy(pokemonId: Int) {
        require(pokemonId in 1..151) { "Buddy Pokemon must be between 1 and 151, got: $pokemonId" }
        val existing = userDao.getUserProfileOnce()
        if (existing != null) {
            userDao.updateActiveBuddy(pokemonId, System.currentTimeMillis())
        } else {
            val defaultProfile = UserProfile(
                id = 1,
                ageYears = 25,
                sex = BiologicalSex.MALE,
                heightCm = 175.0,
                weightKg = 70.0,
                activityLevel = ActivityLevel.MODERATELY_ACTIVE,
                deficitTier = DeficitTier.STANDARD,
                bmrKcal = 1650,
                tdeeKcal = 2300,
                targetCalorieCeiling = 1800,
                dailyWaterGoalMl = 2500,
                activeBuddyPokemonId = pokemonId,
                updatedAtEpochMillis = System.currentTimeMillis()
            )
            userDao.upsertUserProfile(defaultProfile.toEntity())
        }
    }

    override suspend fun updateMacroGoals(
        proteinGoalPercent: Int,
        carbsGoalPercent: Int,
        fatGoalPercent: Int
    ) {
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

        val now = System.currentTimeMillis()
        val existing = userDao.getUserProfileOnce()
        if (existing != null) {
            userDao.updateMacroGoals(normalizedProtein, normalizedCarbs, normalizedFat, now)
        } else {
            val defaultProfile = UserProfile(
                id = 1,
                ageYears = 25,
                sex = BiologicalSex.MALE,
                heightCm = 175.0,
                weightKg = 70.0,
                activityLevel = ActivityLevel.MODERATELY_ACTIVE,
                deficitTier = DeficitTier.STANDARD,
                bmrKcal = 1650,
                tdeeKcal = 2300,
                targetCalorieCeiling = 1800,
                dailyWaterGoalMl = 2500,
                activeBuddyPokemonId = 1,
                updatedAtEpochMillis = now,
                proteinGoalPercent = normalizedProtein,
                carbsGoalPercent = normalizedCarbs,
                fatGoalPercent = normalizedFat
            )
            userDao.upsertUserProfile(defaultProfile.toEntity())
        }
    }
}

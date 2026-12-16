package com.poketch.core.sync

import android.content.Context
import com.google.android.gms.wearable.DataMap
import com.poketch.core.data.gamification.EvaluateAchievementsUseCase
import com.poketch.core.data.gamification.UnlockEventDispatcher
import com.poketch.core.data.local.dao.RecoveryQuestDao
import com.poketch.core.data.local.entity.RecoveryQuestEntity
import com.poketch.core.domain.model.CalorieLog
import com.poketch.core.domain.model.HabitLog
import com.poketch.core.domain.model.RecoveryQuest
import com.poketch.core.domain.repository.CalorieRepository
import com.poketch.core.domain.repository.HabitRepository
import com.poketch.core.domain.repository.PokemonRepository
import com.poketch.core.domain.repository.UserRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PoketchSyncManager @Inject constructor(
    @ApplicationContext private val context: Context,
    val transport: WearableTransport,
    private val userRepository: UserRepository,
    private val calorieRepository: CalorieRepository,
    private val habitRepository: HabitRepository,
    private val pokemonRepository: PokemonRepository,
    private val unlockEventDispatcher: UnlockEventDispatcher,
    private val recoveryQuestDao: RecoveryQuestDao? = null,
    private val evaluateAchievementsUseCase: EvaluateAchievementsUseCase? = null,
) {

    private val _overCalorieAlerts = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    val overCalorieAlerts: SharedFlow<Int> = _overCalorieAlerts.asSharedFlow()

    private val _recoveryQuestCompletedEvents = MutableSharedFlow<RecoveryQuest>(extraBufferCapacity = 16)
    val recoveryQuestCompletedEvents: SharedFlow<RecoveryQuest> = _recoveryQuestCompletedEvents.asSharedFlow()

    private val _recoveryQuestFlow = MutableStateFlow<RecoveryQuest?>(null)
    val recoveryQuestFlow: StateFlow<RecoveryQuest?> = _recoveryQuestFlow.asStateFlow()

    var syncDispatcher: CoroutineDispatcher = Dispatchers.IO
        set(value) {
            field = value
            syncScope = CoroutineScope(SupervisorJob() + value)
        }
    private var syncScope = CoroutineScope(SupervisorJob() + syncDispatcher)

    private val _connectedNodesFlow = MutableStateFlow<List<ConnectedNodeInfo>>(emptyList())
    val connectedNodesFlow: StateFlow<List<ConnectedNodeInfo>> = _connectedNodesFlow.asStateFlow()

    init {
        syncScope.launch {
            refreshConnectedNodes()
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val savedQuest = recoveryQuestDao?.getQuestByDate(today)?.toDomain()
            if (savedQuest != null) {
                _recoveryQuestFlow.value = savedQuest
            }
        }
    }

    suspend fun refreshConnectedNodes(): List<ConnectedNodeInfo> {
        val nodes = runCatching { transport.getConnectedNodes() }.getOrElse { emptyList() }
        _connectedNodesFlow.value = nodes
        return nodes
    }

    suspend fun getLocalNode(): ConnectedNodeInfo? = transport.getLocalNode()

    /**
     * Cancels all background sync work owned by this manager. Useful when the
     * owning screen/process goes away or when tests finish with a database.
     */
    fun shutdown() {
        syncScope.cancel()
    }

    suspend fun sendHandshake(nodeId: String? = null): Boolean {
        val payload = "handshake_init".toByteArray(Charsets.UTF_8)
        return runCatching {
            if (!nodeId.isNullOrBlank()) {
                transport.sendMessageToNode(nodeId, PoketchSyncConstants.PATH_HANDSHAKE, payload)
            } else {
                transport.sendMessage(PoketchSyncConstants.PATH_HANDSHAKE, payload)
            }
            flushOfflineQueue()
            refreshConnectedNodes()
            true
        }.getOrDefault(false)
    }

    fun onPeerStatusChanged(peerId: String, isConnected: Boolean) {
        syncScope.launch {
            refreshConnectedNodes()
            if (isConnected) {
                flushOfflineQueue()
            }
        }
    }

    // Debounce coalescing for rapid habit taps (e.g., +250 ml water tapped 3 times)
    private val habitCoalesceMutex = Mutex()
    private val pendingHabitBurst = mutableListOf<HabitLog>()
    private var habitCoalesceJob: Job? = null

    // Debounce coalescing for rapid calorie entries
    private val calorieCoalesceMutex = Mutex()
    private val pendingCalorieBurst = mutableListOf<CalorieLog>()
    private var calorieCoalesceJob: Job? = null

    suspend fun emitOverCalorieAlert(surplusKcal: Int) {
        _overCalorieAlerts.emit(surplusKcal)
    }

    suspend fun sendOverCalorieAlert(surplusKcal: Int) {
        val payload = surplusKcal.toString().toByteArray(Charsets.UTF_8)
        runCatching {
            transport.sendMessage(PoketchSyncConstants.PATH_ALERT_OVER_CALORIE, payload)
        }
    }

    fun emitRecoveryQuest(quest: RecoveryQuest?) {
        val previous = _recoveryQuestFlow.value
        val merged = if (quest != null && previous != null && previous.dateIso == quest.dateIso) {
            val bestStartingSteps = maxOf(previous.startingStepsSnapshot, quest.startingStepsSnapshot)
            val bestOffset = maxOf(previous.currentOffsetSteps, quest.currentOffsetSteps)
            val isCompleted = previous.isCompleted || quest.isCompleted || (bestOffset >= quest.targetOffsetSteps)
            quest.copy(
                startingStepsSnapshot = bestStartingSteps,
                currentOffsetSteps = bestOffset,
                isCompleted = isCompleted
            )
        } else {
            quest
        }
        _recoveryQuestFlow.value = merged
        if (merged != null) {
            syncScope.launch {
                recoveryQuestDao?.upsertQuest(RecoveryQuestEntity.fromDomain(merged))
                if (merged.isCompleted && previous?.isCompleted != true) {
                    evaluateAchievementsUseCase?.evaluate(merged.dateIso)
                    _recoveryQuestCompletedEvents.emit(merged)
                }
            }
        }
    }

    suspend fun sendRecoveryQuest(quest: RecoveryQuest) {
        val current = _recoveryQuestFlow.value
        val merged = if (current != null && current.dateIso == quest.dateIso) {
            val bestStartingSteps = maxOf(current.startingStepsSnapshot, quest.startingStepsSnapshot)
            val bestOffset = maxOf(current.currentOffsetSteps, quest.currentOffsetSteps)
            val isCompleted = current.isCompleted || quest.isCompleted || (bestOffset >= quest.targetOffsetSteps)
            quest.copy(
                startingStepsSnapshot = bestStartingSteps,
                currentOffsetSteps = bestOffset,
                isCompleted = isCompleted
            )
        } else {
            quest
        }
        _recoveryQuestFlow.value = merged
        recoveryQuestDao?.upsertQuest(RecoveryQuestEntity.fromDomain(merged))
        val dataMap = DataMap().apply {
            putString("dateIso", merged.dateIso)
            putInt("surplusKcal", merged.surplusKcal)
            putInt("targetOffsetSteps", merged.targetOffsetSteps)
            putInt("startingStepsSnapshot", merged.startingStepsSnapshot)
            putInt("currentOffsetSteps", merged.currentOffsetSteps)
            putBoolean("isCompleted", merged.isCompleted)
            putLong("timestamp", System.currentTimeMillis())
        }
        runCatching {
            transport.putDataMap(PoketchSyncConstants.PATH_RECOVERY_QUEST, dataMap)
        }
    }

    suspend fun updateRecoveryQuestProgress(currentTotalSteps: Int, dateIso: String? = null): RecoveryQuest? {
        val targetDate = dateIso ?: _recoveryQuestFlow.value?.dateIso ?: SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val quest = _recoveryQuestFlow.value ?: recoveryQuestDao?.getQuestByDate(targetDate)?.toDomain() ?: return null
        if (quest.dateIso != targetDate) return null
        val offset = maxOf(0, currentTotalSteps - quest.startingStepsSnapshot)
        val isCompleted = offset >= quest.targetOffsetSteps
        val wasAlreadyCompleted = quest.isCompleted
        val updated = quest.copy(
            currentOffsetSteps = offset,
            isCompleted = isCompleted
        )
        sendRecoveryQuest(updated)
        if (isCompleted && !wasAlreadyCompleted) {
            evaluateAchievementsUseCase?.evaluate(targetDate)
            _recoveryQuestCompletedEvents.emit(updated)
        }
        return updated
    }

    suspend fun sendPokemonUnlocked(pokemonNumber: Int, triggerReason: String) {
        val payload = "$pokemonNumber|$triggerReason".toByteArray(Charsets.UTF_8)
        runCatching {
            transport.sendMessage(PoketchSyncConstants.PATH_EVENT_NEW_POKEMON, payload)
        }
    }

    suspend fun reEvaluateDailyCalorieCeiling(dateIso: String? = null): Int {
        val profile = userRepository.getUserProfile() ?: return 0
        val ceiling = profile.targetCalorieCeiling
        if (ceiling <= 0) return 0
        val targetDate = dateIso ?: SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val totalCalories = calorieRepository.observeTotalCaloriesByDate(targetDate).firstOrNull() ?: 0
        if (totalCalories > ceiling) {
            val surplus = totalCalories - ceiling
            val currentSteps = habitRepository.observeDailySteps(targetDate).firstOrNull()?.toInt() ?: 0
            val existingQuest = _recoveryQuestFlow.value ?: recoveryQuestDao?.getQuestByDate(targetDate)?.toDomain()
            val quest = if (existingQuest != null && existingQuest.dateIso == targetDate) {
                val offset = maxOf(0, currentSteps - existingQuest.startingStepsSnapshot)
                val target = RecoveryQuest.calculateTargetOffsetSteps(surplus)
                val bestOffset = maxOf(existingQuest.currentOffsetSteps, offset)
                existingQuest.copy(
                    surplusKcal = surplus,
                    targetOffsetSteps = target,
                    currentOffsetSteps = bestOffset,
                    isCompleted = bestOffset >= target
                )
            } else {
                RecoveryQuest.create(
                    dateIso = targetDate,
                    surplusKcal = surplus,
                    startingStepsSnapshot = currentSteps,
                    currentTotalSteps = currentSteps
                )
            }
            sendRecoveryQuest(quest)
            if (!quest.isCompleted) {
                sendOverCalorieAlert(surplus)
                emitOverCalorieAlert(surplus)
            }
            return surplus
        }
        return 0
    }

    suspend fun syncUserProfile() {
        val profile = userRepository.getUserProfile() ?: return
        val dataMap = DataMap().apply {
            putInt("id", profile.id)
            putInt("ageYears", profile.ageYears)
            putString("sex", profile.sex.name)
            putDouble("heightCm", profile.heightCm)
            putDouble("weightKg", profile.weightKg)
            putString("activityLevel", profile.activityLevel.name)
            putString("deficitTier", profile.deficitTier.name)
            putInt("dailyDeficitGoalKcal", profile.dailyDeficitGoalKcal)
            putInt("bmrKcal", profile.bmrKcal)
            putInt("tdeeKcal", profile.tdeeKcal)
            putInt("targetCalorieCeiling", profile.targetCalorieCeiling)
            putInt("dailyWaterGoalMl", profile.dailyWaterGoalMl)
            putInt("activeBuddyPokemonId", profile.activeBuddyPokemonId)
            putInt("proteinGoalPercent", profile.proteinGoalPercent)
            putInt("carbsGoalPercent", profile.carbsGoalPercent)
            putInt("fatGoalPercent", profile.fatGoalPercent)
            putLong("updatedAtEpochMillis", profile.updatedAtEpochMillis)
            putLong("syncTimestamp", System.currentTimeMillis())
        }
        transport.putDataMap(PoketchSyncConstants.PATH_PROFILE_SETTINGS, dataMap)
        reEvaluateDailyCalorieCeiling()
    }

    suspend fun syncPokedexCatalog() {
        val catalog = pokemonRepository.observeAllPokemon().firstOrNull().orEmpty()
        val pokemonDataMaps = ArrayList<DataMap>()
        for (pokemon in catalog) {
            val item = DataMap().apply {
                putInt("pokedexNumber", pokemon.pokedexNumber)
                putInt("currentProgress", pokemon.currentProgress)
                putBoolean("isUnlocked", pokemon.isUnlocked)
                pokemon.unlockedAtMillis?.let { putLong("unlockedAtMillis", it) }
            }
            pokemonDataMaps.add(item)
        }

        val dataMap = DataMap().apply {
            putDataMapArrayList("pokemon_list", pokemonDataMaps)
            putLong("syncTimestamp", System.currentTimeMillis())
        }
        transport.putDataMap(PoketchSyncConstants.PATH_POKEDEX_UNLOCKS, dataMap)
    }

    suspend fun syncCalorieLog(log: CalorieLog) {
        reEvaluateDailyCalorieCeiling(log.dateIso)
        val dataMap = DataMap().apply {
            putString("logId", log.logId)
            putString("dateIso", log.dateIso)
            putString("mealCategory", log.mealCategory.name)
            putString("foodDescription", log.foodDescription)
            putInt("caloriesKcal", log.caloriesKcal)
            putInt("proteinG", log.proteinG)
            putInt("carbsG", log.carbsG)
            putInt("fatG", log.fatG)
            putString("sourceDevice", log.sourceDevice.name)
            putLong("timestampMillis", log.timestampMillis)
            putBoolean("isSynced", true)
            putLong("syncTimestamp", System.currentTimeMillis())
        }
        transport.putDataMap("${PoketchSyncConstants.PATH_LOGS_CALORIES_PREFIX}${log.logId}", dataMap)
    }

    suspend fun syncCaloriesBatch(logs: List<CalorieLog>) {
        if (logs.isEmpty()) return
        val calorieDataMaps = ArrayList<DataMap>()
        for (log in logs) {
            val item = DataMap().apply {
                putString("logId", log.logId)
                putString("dateIso", log.dateIso)
                putString("mealCategory", log.mealCategory.name)
                putString("foodDescription", log.foodDescription)
                putInt("caloriesKcal", log.caloriesKcal)
                putInt("proteinG", log.proteinG)
                putInt("carbsG", log.carbsG)
                putInt("fatG", log.fatG)
                putString("sourceDevice", log.sourceDevice.name)
                putLong("timestampMillis", log.timestampMillis)
                putBoolean("isSynced", true)
            }
            calorieDataMaps.add(item)
        }

        val dataMap = DataMap().apply {
            putDataMapArrayList("calories_list", calorieDataMaps)
            putLong("syncTimestamp", System.currentTimeMillis())
        }
        transport.putDataMap(PoketchSyncConstants.PATH_LOGS_CALORIES_BATCH, dataMap)
    }

    suspend fun coalesceAndSyncCalorie(log: CalorieLog, debounceMillis: Long = 300L) {
        calorieCoalesceMutex.withLock {
            pendingCalorieBurst.add(log)
            calorieCoalesceJob?.cancel()
            calorieCoalesceJob = syncScope.launch {
                delay(debounceMillis)
                val batch = calorieCoalesceMutex.withLock {
                    val items = ArrayList(pendingCalorieBurst)
                    pendingCalorieBurst.clear()
                    items
                }
                if (batch.isNotEmpty()) {
                    runCatching {
                        syncCaloriesBatch(batch)
                        calorieRepository.markLogsAsSynced(batch.map { it.logId })
                        for (date in batch.map { it.dateIso }.distinct()) {
                            reEvaluateDailyCalorieCeiling(date)
                        }
                    }
                }
            }
        }
    }

    suspend fun flushCoalescedCalories() {
        val batch = calorieCoalesceMutex.withLock {
            calorieCoalesceJob?.cancel()
            calorieCoalesceJob = null
            val items = ArrayList(pendingCalorieBurst)
            pendingCalorieBurst.clear()
            items
        }
        if (batch.isNotEmpty()) {
            syncCaloriesBatch(batch)
            calorieRepository.markLogsAsSynced(batch.map { it.logId })
            for (date in batch.map { it.dateIso }.distinct()) {
                reEvaluateDailyCalorieCeiling(date)
            }
        }
    }

    suspend fun syncHabitLog(habit: HabitLog) {
        val dataMap = DataMap().apply {
            putString("logId", habit.logId)
            putString("dateIso", habit.dateIso)
            putString("habitType", habit.habitType.name)
            putDouble("numericValue", habit.numericValue)
            putInt("durationSeconds", habit.durationSeconds)
            putString("sourceDevice", habit.sourceDevice.name)
            putLong("timestampMillis", habit.timestampMillis)
            putBoolean("isSynced", true)
            putLong("syncTimestamp", System.currentTimeMillis())
        }
        transport.putDataMap("${PoketchSyncConstants.PATH_LOGS_HABITS_PREFIX}${habit.logId}", dataMap)
    }

    suspend fun syncHabitsBatch(habits: List<HabitLog>) {
        if (habits.isEmpty()) return
        val habitDataMaps = ArrayList<DataMap>()
        for (habit in habits) {
            val item = DataMap().apply {
                putString("logId", habit.logId)
                putString("dateIso", habit.dateIso)
                putString("habitType", habit.habitType.name)
                putDouble("numericValue", habit.numericValue)
                putInt("durationSeconds", habit.durationSeconds)
                putString("sourceDevice", habit.sourceDevice.name)
                putLong("timestampMillis", habit.timestampMillis)
                putBoolean("isSynced", true)
            }
            habitDataMaps.add(item)
        }

        val dataMap = DataMap().apply {
            putDataMapArrayList("habits_list", habitDataMaps)
            putLong("syncTimestamp", System.currentTimeMillis())
        }
        transport.putDataMap(PoketchSyncConstants.PATH_LOGS_HABITS_BATCH, dataMap)
    }

    suspend fun coalesceAndSyncHabit(habit: HabitLog, debounceMillis: Long = 300L) {
        habitCoalesceMutex.withLock {
            pendingHabitBurst.add(habit)
            habitCoalesceJob?.cancel()
            habitCoalesceJob = syncScope.launch {
                delay(debounceMillis)
                val batch = habitCoalesceMutex.withLock {
                    val items = ArrayList(pendingHabitBurst)
                    pendingHabitBurst.clear()
                    items
                }
                if (batch.isNotEmpty()) {
                    runCatching {
                        syncHabitsBatch(batch)
                        habitRepository.markHabitsAsSynced(batch.map { it.logId })
                    }
                }
            }
        }
    }

    suspend fun flushCoalescedHabits() {
        val batch = habitCoalesceMutex.withLock {
            habitCoalesceJob?.cancel()
            habitCoalesceJob = null
            val items = ArrayList(pendingHabitBurst)
            pendingHabitBurst.clear()
            items
        }
        if (batch.isNotEmpty()) {
            syncHabitsBatch(batch)
            habitRepository.markHabitsAsSynced(batch.map { it.logId })
        }
    }

    suspend fun flushOfflineQueue(): Boolean {
        var hasError = false

        // Flush any debounced coalesced bursts first
        runCatching { flushCoalescedCalories() }
        runCatching { flushCoalescedHabits() }

        // 1. Flush unsynced calorie logs in batch
        val unsyncedCalories = calorieRepository.getUnsyncedLogs()
        if (unsyncedCalories.isNotEmpty()) {
            try {
                syncCaloriesBatch(unsyncedCalories)
                calorieRepository.markLogsAsSynced(unsyncedCalories.map { it.logId })
            } catch (e: Exception) {
                hasError = true
            }
        }

        // 2. Flush unsynced habit logs in batch
        val unsyncedHabits = habitRepository.getUnsyncedHabits()
        if (unsyncedHabits.isNotEmpty()) {
            try {
                syncHabitsBatch(unsyncedHabits)
                habitRepository.markHabitsAsSynced(unsyncedHabits.map { it.logId })
            } catch (e: Exception) {
                hasError = true
            }
        }

        // 3. Sync User Profile & Pokédex state
        val profileResult = runCatching { syncUserProfile() }
        if (profileResult.isFailure) hasError = true

        val pokedexResult = runCatching { syncPokedexCatalog() }
        if (pokedexResult.isFailure) hasError = true

        // 4. Sync Location & TimeZone from system default
        runCatching { syncDeviceLocationAndTimeZone() }

        _lastSyncTimestampMillis = System.currentTimeMillis()
        return !hasError
    }

    private var _lastSyncTimestampMillis: Long = System.currentTimeMillis()
    val lastSyncTimestampMillis: Long get() = _lastSyncTimestampMillis

    suspend fun syncWeatherHourlyCache(jsonString: String) {
        val dataMap = DataMap().apply {
            putString("weather_json", jsonString)
            putLong("timestamp", System.currentTimeMillis())
        }
        transport.putDataMap(PoketchSyncConstants.PATH_WEATHER_HOURLY_CACHE, dataMap)
    }

    suspend fun syncLocationAndTimeZone(latitude: Double?, longitude: Double?, timeZoneId: String) {
        val dataMap = DataMap().apply {
            if (latitude != null && longitude != null && !latitude.isNaN() && !longitude.isNaN()) {
                putDouble("latitude", latitude)
                putDouble("longitude", longitude)
            }
            putString("timeZoneId", timeZoneId)
            putLong("timestamp", System.currentTimeMillis())
        }
        transport.putDataMap(PoketchSyncConstants.PATH_LOCATION_TIMEZONE, dataMap)
    }

    suspend fun syncDeviceLocationAndTimeZone() {
        val tzId = try {
            java.time.ZoneId.systemDefault().id
        } catch (_: Exception) {
            "Asia/Singapore"
        }
        syncLocationAndTimeZone(null, null, tzId)
    }

    suspend fun getSyncDiagnostics(): SyncDiagnosticsInfo {
        val nodes = runCatching { transport.getConnectedNodes() }.getOrElse { emptyList() }
        val unsyncedCalories = runCatching { calorieRepository.getUnsyncedLogs().size }.getOrElse { 0 }
        val unsyncedHabits = runCatching { habitRepository.getUnsyncedHabits().size }.getOrElse { 0 }

        return SyncDiagnosticsInfo(
            connectedNodes = nodes,
            pendingCaloriesCount = unsyncedCalories,
            pendingHabitsCount = unsyncedHabits,
            totalPendingCount = unsyncedCalories + unsyncedHabits,
            lastSyncTimestampMillis = _lastSyncTimestampMillis
        )
    }

    suspend fun forceFullSync(): SyncDiagnosticsInfo {
        flushOfflineQueue()
        return getSyncDiagnostics()
    }
}

data class SyncDiagnosticsInfo(
    val connectedNodes: List<ConnectedNodeInfo> = emptyList(),
    val pendingCaloriesCount: Int = 0,
    val pendingHabitsCount: Int = 0,
    val totalPendingCount: Int = 0,
    val lastSyncTimestampMillis: Long = 0L
)

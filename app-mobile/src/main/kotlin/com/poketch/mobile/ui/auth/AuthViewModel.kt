package com.poketch.mobile.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.poketch.core.data.repository.FirestoreSyncRepository
import com.poketch.core.domain.model.ActivityLevel
import com.poketch.core.domain.model.AuthState
import com.poketch.core.domain.model.AuthUser
import com.poketch.core.domain.model.BiologicalSex
import com.poketch.core.domain.model.DeficitTier
import com.poketch.core.domain.repository.AuthRepository
import com.poketch.core.domain.repository.CalorieRepository
import com.poketch.core.domain.repository.UserRepository
import com.poketch.core.sync.PoketchSyncManager
import com.poketch.mobile.settings.MobilePreferences
import com.poketch.mobile.ui.pairing.PairingPayloadParser
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject

data class AuthUiState(
    val email: String = "",
    val password: String = "",
    val isSignUp: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val isSyncing: Boolean = false,
    val lastSyncTime: String? = null,
    val isWatchConnected: Boolean = false,
    val connectedWatchName: String? = null,
    val isPairingWatch: Boolean = false,
    val lastPairedWatchName: String? = null
)

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val firestoreSyncRepository: FirestoreSyncRepository,
    private val userRepository: UserRepository,
    private val calorieRepository: CalorieRepository,
    private val syncManager: PoketchSyncManager,
    private val mobilePreferences: MobilePreferences
) : ViewModel() {

    private val _dummyUser = MutableStateFlow<AuthUser?>(null)

    val authState: StateFlow<AuthState> = combine(
        authRepository.authState,
        _dummyUser
    ) { repoState, dummy ->
        if (dummy != null) {
            AuthState.Authenticated(dummy)
        } else {
            repoState
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AuthState.Loading)

    private val _uiState = MutableStateFlow(
        AuthUiState(lastPairedWatchName = mobilePreferences.pairedWatchName)
    )
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    init {
        monitorWatchConnection()
    }

    private fun monitorWatchConnection() {
        viewModelScope.launch {
            val initialNodes = syncManager.refreshConnectedNodes()
            applyConnectedNodes(initialNodes)

            syncManager.connectedNodesFlow.collect { nodes ->
                applyConnectedNodes(nodes)
            }
        }
    }

    /**
     * Updates connection state and remembers the most recent watch so the
     * pairing survives process death and offline periods.
     */
    private fun applyConnectedNodes(nodes: List<com.poketch.core.sync.ConnectedNodeInfo>) {
        val watch = nodes.firstOrNull()
        if (watch != null) {
            mobilePreferences.saveWatchPairing(
                nodeId = watch.id,
                watchName = watch.displayName.ifBlank { "Pokétch Watch" }
            )
        }
        _uiState.update {
            it.copy(
                isWatchConnected = nodes.isNotEmpty(),
                connectedWatchName = watch?.displayName?.ifBlank { "Pokétch Watch" },
                lastPairedWatchName = mobilePreferences.pairedWatchName
            )
        }
    }

    fun forgetPairedWatch() {
        mobilePreferences.clearWatchPairing()
        _uiState.update {
            it.copy(
                lastPairedWatchName = null,
                infoMessage = "Forgot the saved watch pairing. Scan a new QR code to reconnect."
            )
        }
    }

    fun onEmailChanged(email: String) {
        _uiState.update { it.copy(email = email, errorMessage = null) }
    }

    fun onPasswordChanged(password: String) {
        _uiState.update { it.copy(password = password, errorMessage = null) }
    }

    fun toggleMode() {
        _uiState.update { it.copy(isSignUp = !it.isSignUp, errorMessage = null, infoMessage = null) }
    }

    fun submitEmailAuth() {
        val email = _uiState.value.email.trim()
        val password = _uiState.value.password
        val isSignUp = _uiState.value.isSignUp

        if (email.isBlank() || password.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Please enter both email and password") }
            return
        }

        if (password.length < 6) {
            _uiState.update { it.copy(errorMessage = "Password must be at least 6 characters") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val result = if (isSignUp) {
                authRepository.signUpWithEmail(email, password)
            } else {
                authRepository.signInWithEmail(email, password)
            }

            result.fold(
                onSuccess = { user ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            email = "",
                            password = "",
                            infoMessage = "Welcome, ${user.email ?: "Trainer"}!"
                        )
                    }
                    // Auto-sync profile to cloud upon sign in
                    userRepository.getUserProfile()?.let { profile ->
                        firestoreSyncRepository.uploadUserProfile(user.uid, profile)
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = error.localizedMessage ?: "Authentication failed"
                        )
                    }
                }
            )
        }
    }

    fun signInWithGoogleIdToken(idToken: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val result = authRepository.signInWithGoogleIdToken(idToken)
            result.fold(
                onSuccess = { user ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            infoMessage = "Signed in with Google as ${user.displayName ?: user.email}!"
                        )
                    }
                    userRepository.getUserProfile()?.let { profile ->
                        firestoreSyncRepository.uploadUserProfile(user.uid, profile)
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = error.localizedMessage ?: "Google sign-in failed"
                        )
                    }
                }
            )
        }
    }

    fun loginAsDummyTrainer() {
        val dummy = AuthUser(
            uid = "dummy_trainer_ash_001",
            email = "ash.ketchum@poketch.local",
            displayName = "Ash Ketchum (Guest Trainer)",
            photoUrl = null
        )
        _dummyUser.value = dummy
        viewModelScope.launch {
            if (userRepository.getUserProfile() == null) {
                userRepository.saveUserProfile(
                    ageYears = 16,
                    sex = BiologicalSex.MALE,
                    heightCm = 175.0,
                    weightKg = 70.0,
                    activityLevel = ActivityLevel.MODERATELY_ACTIVE,
                    deficitTier = DeficitTier.STANDARD,
                    dailyWaterGoalMl = 2500,
                    activeBuddyPokemonId = 25
                )
            }
        }
        _uiState.update {
            it.copy(
                infoMessage = "Welcome, Ash! Bypass test account active."
            )
        }
    }

    fun signOut() {
        viewModelScope.launch {
            _dummyUser.value = null
            authRepository.signOut()
            _uiState.update { it.copy(infoMessage = "Signed out successfully", errorMessage = null) }
        }
    }

    fun syncToCloud() {
        val user = _dummyUser.value ?: authRepository.currentUser ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null) }
            try {
                val profile = userRepository.getUserProfile()
                if (profile != null) {
                    firestoreSyncRepository.uploadUserProfile(user.uid, profile)
                }

                val nowStr = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
                _uiState.update {
                    it.copy(
                        isSyncing = false,
                        lastSyncTime = nowStr,
                        infoMessage = "Cloud backup completed at $nowStr"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSyncing = false,
                        errorMessage = "Sync failed: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    fun restoreFromCloud() {
        val user = _dummyUser.value ?: authRepository.currentUser ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, errorMessage = null) }
            firestoreSyncRepository.downloadUserProfile(user.uid).fold(
                onSuccess = { remoteProfile ->
                    if (remoteProfile != null) {
                        userRepository.upsertUserProfile(remoteProfile)
                        _uiState.update {
                            it.copy(
                                isSyncing = false,
                                infoMessage = "Restored profile from Cloud Firestore!"
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                isSyncing = false,
                                infoMessage = "No remote profile found in Cloud Firestore."
                            )
                        }
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isSyncing = false,
                            errorMessage = "Restore failed: ${error.localizedMessage}"
                        )
                    }
                }
            )
        }
    }

    fun pairWithScannedWatch(qrPayload: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isPairingWatch = true, errorMessage = null) }
            try {
                val parsed = PairingPayloadParser.parse(qrPayload)

                // Send handshake and trigger full synchronization
                syncManager.sendHandshake(parsed.nodeId)
                syncManager.flushOfflineQueue()
                val nodes = syncManager.refreshConnectedNodes()
                val isConnected = nodes.isNotEmpty()

                val resolvedNodeId = nodes.firstOrNull()?.id ?: parsed.nodeId
                val resolvedName = nodes.firstOrNull()?.displayName?.ifBlank { parsed.watchName }
                    ?: parsed.watchName

                // Remember the pairing even if the watch is not currently reachable.
                mobilePreferences.saveWatchPairing(nodeId = resolvedNodeId, watchName = resolvedName)

                _uiState.update {
                    it.copy(
                        isPairingWatch = false,
                        isWatchConnected = isConnected,
                        connectedWatchName = resolvedName,
                        lastPairedWatchName = resolvedName,
                        infoMessage = if (isConnected) {
                            "Paired with $resolvedName & synced successfully!"
                        } else {
                            "Handshake signal sent to $resolvedName! It will reconnect when nearby."
                        }
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isPairingWatch = false,
                        errorMessage = "Pairing failed: ${e.localizedMessage ?: e.message}"
                    )
                }
            }
        }
    }

    fun syncWithWatchNow() {
        viewModelScope.launch {
            _uiState.update { it.copy(isPairingWatch = true, errorMessage = null) }
            try {
                syncManager.flushOfflineQueue()
                val nodes = syncManager.refreshConnectedNodes()
                nodes.firstOrNull()?.let { watch ->
                    mobilePreferences.saveWatchPairing(
                        nodeId = watch.id,
                        watchName = watch.displayName.ifBlank { "Pokétch Watch" }
                    )
                }
                _uiState.update {
                    it.copy(
                        isPairingWatch = false,
                        isWatchConnected = nodes.isNotEmpty(),
                        connectedWatchName = nodes.firstOrNull()?.displayName?.ifBlank { "Pokétch Watch" }
                            ?: it.connectedWatchName,
                        lastPairedWatchName = mobilePreferences.pairedWatchName,
                        infoMessage = "Watch sync completed successfully!"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isPairingWatch = false,
                        errorMessage = "Sync error: ${e.localizedMessage ?: e.message}"
                    )
                }
            }
        }
    }
}

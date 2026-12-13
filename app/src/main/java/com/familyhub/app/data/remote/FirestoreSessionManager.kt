package com.familyhub.app.data.remote

import android.util.Log
import com.familyhub.app.data.model.CloudUser
import com.familyhub.app.data.model.FamilyRequest
import com.familyhub.app.data.model.LiveDeviceStatus
import com.familyhub.app.data.model.WatchSignal
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Clean, single-purpose Cloud Firestore synchronization manager with timeout &
 * quota-exhaustion guards so UI actions never hang indefinitely.
 */
@Singleton
class FirestoreSessionManager @Inject constructor() {

    private val db: FirebaseFirestore by lazy { FirebaseFirestore.getInstance() }

    @Volatile
    var lastErrorMessage: String? = null
        private set

    companion object {
        private const val TAG = "FirestoreSync"
        private const val USERS_COLLECTION = "users"
        private const val FAMILY_REQUESTS_COLLECTION = "family_requests"
        private const val LIVE_STATUS_COLLECTION = "live_status"
        private const val WATCH_SIGNALS_COLLECTION = "watch_signals"
        private const val WRITE_TIMEOUT_MS = 6_000L
    }

    private fun recordError(e: Exception, normPhone: String, contextMsg: String) {
        val friendly = when {
            e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED ->
                "Firebase daily write quota exceeded (resets at 1:30 PM IST / midnight PT)."
            e.message?.contains("QUOTA", ignoreCase = true) == true ||
                e.message?.contains("RESOURCE_EXHAUSTED", ignoreCase = true) == true ->
                "Firebase daily write quota exceeded (resets at 1:30 PM IST / midnight PT)."
            e is kotlinx.coroutines.TimeoutCancellationException ->
                "Firebase sync timed out — check internet or quota."
            else -> "$contextMsg: ${e.message ?: "Unknown error"}"
        }
        lastErrorMessage = friendly
        RemoteLogger.error(normPhone, TAG, contextMsg, e)
    }

    // ── User Profile & Discovery ──────────────────────────────────────────────

    suspend fun registerOrUpdateUser(
        phoneNumber: String,
        name: String,
        installId: String,
        fcmToken: String = "",
        shareDurationMinutes: Int = -1,
        shareExpiresAt: Long = 0L
    ): Boolean = withContext(Dispatchers.IO) {
        val norm = CloudUser.normalizePhone(phoneNumber)
        if (norm.isBlank()) return@withContext false
        try {
            val updates = mutableMapOf<String, Any>(
                "phoneNumber" to norm,
                "rawPhone" to phoneNumber,
                "name" to name.ifBlank { "Family Member" },
                "installId" to installId,
                "shareDurationMinutes" to shareDurationMinutes,
                "shareExpiresAt" to shareExpiresAt,
                "updatedAt" to System.currentTimeMillis()
            )
            if (fcmToken.isNotBlank()) {
                updates["fcmToken"] = fcmToken
            }
            withTimeout(WRITE_TIMEOUT_MS) {
                db.collection(USERS_COLLECTION).document(norm)
                    .set(updates, SetOptions.merge())
                    .await()
            }
            lastErrorMessage = null
            RemoteLogger.action(norm, TAG, "ProfileSynced", mapOf("name" to name, "installId" to installId))
            true
        } catch (e: Exception) {
            recordError(e, norm, "Failed to register user")
            false
        }
    }

    suspend fun updateShareDuration(
        ownPhone: String,
        durationMinutes: Int,
        expiresAt: Long
    ): Boolean = withContext(Dispatchers.IO) {
        val norm = CloudUser.normalizePhone(ownPhone)
        if (norm.isBlank()) return@withContext false
        try {
            val now = System.currentTimeMillis()
            val batch = db.batch()
            batch.set(
                db.collection(USERS_COLLECTION).document(norm),
                mapOf(
                    "shareDurationMinutes" to durationMinutes,
                    "shareExpiresAt" to expiresAt,
                    "updatedAt" to now
                ),
                SetOptions.merge()
            )
            batch.set(
                db.collection(LIVE_STATUS_COLLECTION).document(norm),
                mapOf(
                    "shareDurationMinutes" to durationMinutes,
                    "shareExpiresAt" to expiresAt,
                    "updatedAt" to now
                ),
                SetOptions.merge()
            )
            withTimeout(WRITE_TIMEOUT_MS) { batch.commit().await() }
            lastErrorMessage = null
            RemoteLogger.action(norm, TAG, "ShareDurationUpdated", mapOf("minutes" to durationMinutes, "expiresAt" to expiresAt))
            true
        } catch (e: Exception) {
            recordError(e, norm, "Failed to update share duration")
            false
        }
    }

    suspend fun findUserByPhone(phoneNumber: String): CloudUser? = withContext(Dispatchers.IO) {
        val norm = CloudUser.normalizePhone(phoneNumber)
        if (norm.isBlank()) return@withContext null
        try {
            val doc = withTimeout(WRITE_TIMEOUT_MS) {
                db.collection(USERS_COLLECTION).document(norm).get().await()
            }
            if (doc.exists()) doc.toObject(CloudUser::class.java) else null
        } catch (e: Exception) {
            recordError(e, norm, "Error finding user $norm")
            null
        }
    }

    fun observeAllRegisteredUsers(onUsersChanged: (List<CloudUser>) -> Unit): ListenerRegistration {
        return db.collection(USERS_COLLECTION)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "Error listening to registered users", error)
                    return@addSnapshotListener
                }
                val users = snapshot?.documents?.mapNotNull { it.toObject(CloudUser::class.java) } ?: emptyList()
                onUsersChanged(users)
            }
    }

    fun observeUserDoc(phoneNumber: String, onUserChanged: (CloudUser?) -> Unit): ListenerRegistration? {
        val norm = CloudUser.normalizePhone(phoneNumber)
        if (norm.isBlank()) return null
        return db.collection(USERS_COLLECTION).document(norm)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "Error listening to user doc $norm", error)
                    return@addSnapshotListener
                }
                onUserChanged(if (snapshot != null && snapshot.exists()) snapshot.toObject(CloudUser::class.java) else null)
            }
    }

    // ── Inbuilt Pairing Requests (Mutual Upon Accept) ─────────────────────────

    suspend fun sendPairRequest(
        fromPhone: String,
        fromName: String,
        fromInstallId: String,
        toPhone: String
    ): Boolean = withContext(Dispatchers.IO) {
        val normFrom = CloudUser.normalizePhone(fromPhone)
        val normTo = CloudUser.normalizePhone(toPhone)
        if (normFrom.isBlank() || normTo.isBlank() || normFrom == normTo) return@withContext false

        val req = FamilyRequest(
            requesterPhone = normFrom,
            requesterName = fromName.ifBlank { "Family Member" },
            requesterInstallId = fromInstallId,
            receiverPhone = normTo,
            timestamp = System.currentTimeMillis(),
            status = "PENDING"
        )
        try {
            withTimeout(WRITE_TIMEOUT_MS) {
                db.collection(USERS_COLLECTION).document(normTo)
                    .collection(FAMILY_REQUESTS_COLLECTION)
                    .document(normFrom)
                    .set(req)
                    .await()
            }
            lastErrorMessage = null
            RemoteLogger.action(normFrom, TAG, "PairRequestSent", mapOf("toPhone" to normTo))
            true
        } catch (e: Exception) {
            recordError(e, normFrom, "Failed to send pair request to $normTo")
            false
        }
    }

    fun observeIncomingPairRequests(
        ownPhone: String,
        onRequestsChanged: (List<FamilyRequest>) -> Unit
    ): ListenerRegistration? {
        val norm = CloudUser.normalizePhone(ownPhone)
        if (norm.isBlank()) return null
        return db.collection(USERS_COLLECTION).document(norm)
            .collection(FAMILY_REQUESTS_COLLECTION)
            .whereEqualTo("status", "PENDING")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "Error observing pair requests for $norm", error)
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { it.toObject(FamilyRequest::class.java) } ?: emptyList()
                onRequestsChanged(list)
            }
    }

    /**
     * Atomically pairs BOTH users symmetrically so both immediately gain dashboard access
     * to each other without any secondary tracking approval step.
     */
    suspend fun acceptPairRequest(ownPhone: String, requesterPhone: String): Boolean = withContext(Dispatchers.IO) {
        val normOwn = CloudUser.normalizePhone(ownPhone)
        val normReq = CloudUser.normalizePhone(requesterPhone)
        if (normOwn.isBlank() || normReq.isBlank()) return@withContext false

        try {
            val now = System.currentTimeMillis()
            val batch = db.batch()
            batch.set(
                db.collection(USERS_COLLECTION).document(normOwn),
                mapOf(
                    "phoneNumber" to normOwn,
                    "familyMembers" to FieldValue.arrayUnion(normReq),
                    "updatedAt" to now
                ),
                SetOptions.merge()
            )
            batch.set(
                db.collection(USERS_COLLECTION).document(normReq),
                mapOf(
                    "phoneNumber" to normReq,
                    "familyMembers" to FieldValue.arrayUnion(normOwn),
                    "updatedAt" to now
                ),
                SetOptions.merge()
            )
            batch.delete(
                db.collection(USERS_COLLECTION).document(normOwn)
                    .collection(FAMILY_REQUESTS_COLLECTION).document(normReq)
            )
            batch.delete(
                db.collection(USERS_COLLECTION).document(normReq)
                    .collection(FAMILY_REQUESTS_COLLECTION).document(normOwn)
            )
            withTimeout(WRITE_TIMEOUT_MS) { batch.commit().await() }
            lastErrorMessage = null
            RemoteLogger.action(normOwn, TAG, "PairAccepted", mapOf("pairedWith" to normReq))
            true
        } catch (e: Exception) {
            recordError(e, normOwn, "Failed to accept pair request from $normReq")
            false
        }
    }

    suspend fun declinePairRequest(ownPhone: String, requesterPhone: String): Boolean = withContext(Dispatchers.IO) {
        val normOwn = CloudUser.normalizePhone(ownPhone)
        val normReq = CloudUser.normalizePhone(requesterPhone)
        if (normOwn.isBlank() || normReq.isBlank()) return@withContext false

        try {
            withTimeout(WRITE_TIMEOUT_MS) {
                db.collection(USERS_COLLECTION).document(normOwn)
                    .collection(FAMILY_REQUESTS_COLLECTION).document(normReq)
                    .delete()
                    .await()
            }
            lastErrorMessage = null
            RemoteLogger.action(normOwn, TAG, "PairDeclined", mapOf("requesterPhone" to normReq))
            true
        } catch (e: Exception) {
            recordError(e, normOwn, "Failed to decline pair request from $normReq")
            false
        }
    }

    /**
     * Combined Stop/Unpair: Since sharing and watching are combined per pair, stopping
     * from either device immediately severs BOTH directions and clears watcher heartbeats.
     */
    suspend fun unpairMember(ownPhone: String, targetPhone: String): Boolean = withContext(Dispatchers.IO) {
        val normOwn = CloudUser.normalizePhone(ownPhone)
        val normTarget = CloudUser.normalizePhone(targetPhone)
        if (normOwn.isBlank() || normTarget.isBlank()) return@withContext false

        try {
            val now = System.currentTimeMillis()
            val batch = db.batch()
            batch.set(
                db.collection(USERS_COLLECTION).document(normOwn),
                mapOf("familyMembers" to FieldValue.arrayRemove(normTarget), "updatedAt" to now),
                SetOptions.merge()
            )
            batch.set(
                db.collection(USERS_COLLECTION).document(normTarget),
                mapOf("familyMembers" to FieldValue.arrayRemove(normOwn), "updatedAt" to now),
                SetOptions.merge()
            )
            batch.set(
                db.collection(WATCH_SIGNALS_COLLECTION).document(normTarget),
                mapOf("watchers.$normOwn" to FieldValue.delete()),
                SetOptions.merge()
            )
            batch.set(
                db.collection(WATCH_SIGNALS_COLLECTION).document(normOwn),
                mapOf("watchers.$normTarget" to FieldValue.delete()),
                SetOptions.merge()
            )
            withTimeout(WRITE_TIMEOUT_MS) { batch.commit().await() }
            lastErrorMessage = null
            RemoteLogger.action(normOwn, TAG, "StoppedPairSession", mapOf("targetPhone" to normTarget))
            true
        } catch (e: Exception) {
            recordError(e, normOwn, "Failed to stop pair session with $normTarget")
            false
        }
    }

    suspend fun stopAllPairings(ownPhone: String, pairedPhones: List<String>): Boolean = withContext(Dispatchers.IO) {
        val normOwn = CloudUser.normalizePhone(ownPhone)
        if (normOwn.isBlank()) return@withContext false

        try {
            val now = System.currentTimeMillis()
            val batch = db.batch()
            batch.set(
                db.collection(USERS_COLLECTION).document(normOwn),
                mapOf("familyMembers" to emptyList<String>(), "updatedAt" to now),
                SetOptions.merge()
            )
            batch.set(
                db.collection(LIVE_STATUS_COLLECTION).document(normOwn),
                mapOf("isStreamingLocation" to false, "updatedAt" to now),
                SetOptions.merge()
            )
            batch.set(
                db.collection(WATCH_SIGNALS_COLLECTION).document(normOwn),
                mapOf("watchers" to emptyMap<String, Long>()),
                SetOptions.merge()
            )
            for (target in pairedPhones) {
                val normTarget = CloudUser.normalizePhone(target)
                if (normTarget.isNotBlank()) {
                    batch.set(
                        db.collection(USERS_COLLECTION).document(normTarget),
                        mapOf("familyMembers" to FieldValue.arrayRemove(normOwn), "updatedAt" to now),
                        SetOptions.merge()
                    )
                    batch.set(
                        db.collection(WATCH_SIGNALS_COLLECTION).document(normTarget),
                        mapOf("watchers.$normOwn" to FieldValue.delete()),
                        SetOptions.merge()
                    )
                }
            }
            withTimeout(WRITE_TIMEOUT_MS) { batch.commit().await() }
            lastErrorMessage = null
            RemoteLogger.action(normOwn, TAG, "StoppedAllSessions", mapOf("count" to pairedPhones.size))
            true
        } catch (e: Exception) {
            recordError(e, normOwn, "Failed to stop all sessions")
            false
        }
    }

    // ── Live Device Status (`live_status/{phone}`) ────────────────────────────

    suspend fun publishLiveFields(ownPhone: String, fields: Map<String, Any?>): Boolean = withContext(Dispatchers.IO) {
        val norm = CloudUser.normalizePhone(ownPhone)
        if (norm.isBlank()) return@withContext false
        try {
            val payload = fields.filterValues { it != null }.toMutableMap()
            payload["phoneNumber"] = norm
            payload["updatedAt"] = System.currentTimeMillis()
            withTimeout(WRITE_TIMEOUT_MS) {
                db.collection(LIVE_STATUS_COLLECTION).document(norm)
                    .set(payload, SetOptions.merge())
                    .await()
            }
            true
        } catch (e: Exception) {
            recordError(e, norm, "Failed to publish live fields")
            false
        }
    }

    suspend fun getLiveStatus(targetPhone: String): LiveDeviceStatus? = withContext(Dispatchers.IO) {
        val norm = CloudUser.normalizePhone(targetPhone)
        if (norm.isBlank()) return@withContext null
        try {
            val doc = withTimeout(WRITE_TIMEOUT_MS) {
                db.collection(LIVE_STATUS_COLLECTION).document(norm).get().await()
            }
            if (doc.exists()) doc.toObject(LiveDeviceStatus::class.java) else null
        } catch (e: Exception) {
            recordError(e, norm, "Error fetching live status for $norm")
            null
        }
    }

    fun observeLiveStatus(
        targetPhone: String,
        onStatusChanged: (LiveDeviceStatus?) -> Unit
    ): ListenerRegistration? {
        val norm = CloudUser.normalizePhone(targetPhone)
        if (norm.isBlank()) return null
        return db.collection(LIVE_STATUS_COLLECTION).document(norm)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "Error listening to live_status/$norm", error)
                    return@addSnapshotListener
                }
                val status = if (snapshot != null && snapshot.exists()) {
                    snapshot.toObject(LiveDeviceStatus::class.java)
                } else null
                onStatusChanged(status)
            }
    }

    // ── Watcher Presence & On-Demand Refresh (`watch_signals/{targetPhone}`) ─

    fun observeWatchSignal(
        ownPhone: String,
        onSignalChanged: (WatchSignal?) -> Unit
    ): ListenerRegistration? {
        val norm = CloudUser.normalizePhone(ownPhone)
        if (norm.isBlank()) return null
        return db.collection(WATCH_SIGNALS_COLLECTION).document(norm)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "Error listening to watch_signals/$norm", error)
                    return@addSnapshotListener
                }
                val signal = if (snapshot != null && snapshot.exists()) {
                    snapshot.toObject(WatchSignal::class.java)
                } else null
                onSignalChanged(signal)
            }
    }

    suspend fun setWatcherHeartbeat(
        targetPhone: String,
        watcherPhone: String,
        active: Boolean,
        requestRefresh: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val normTarget = CloudUser.normalizePhone(targetPhone)
        val normWatcher = CloudUser.normalizePhone(watcherPhone)
        if (normTarget.isBlank() || normWatcher.isBlank()) return@withContext false
        try {
            val now = System.currentTimeMillis()
            val payload = mutableMapOf<String, Any>(
                "targetPhone" to normTarget,
                "watchers.$normWatcher" to if (active) now else 0L
            )
            if (requestRefresh) {
                payload["refreshRequestedAt"] = now
            }
            withTimeout(WRITE_TIMEOUT_MS) {
                db.collection(WATCH_SIGNALS_COLLECTION).document(normTarget)
                    .set(payload, SetOptions.merge())
                    .await()
            }
            true
        } catch (e: Exception) {
            recordError(e, normWatcher, "Failed to update watcher heartbeat on $normTarget")
            false
        }
    }

    suspend fun requestRefresh(targetPhone: String, requesterPhone: String): Boolean = withContext(Dispatchers.IO) {
        val normTarget = CloudUser.normalizePhone(targetPhone)
        val normWatcher = CloudUser.normalizePhone(requesterPhone)
        if (normTarget.isBlank()) return@withContext false
        try {
            val now = System.currentTimeMillis()
            val payload = mutableMapOf<String, Any>(
                "targetPhone" to normTarget,
                "refreshRequestedAt" to now
            )
            if (normWatcher.isNotBlank()) {
                payload["watchers.$normWatcher"] = now
            }
            withTimeout(WRITE_TIMEOUT_MS) {
                db.collection(WATCH_SIGNALS_COLLECTION).document(normTarget)
                    .set(payload, SetOptions.merge())
                    .await()
            }
            RemoteLogger.action(normWatcher, TAG, "ManualRefreshRequested", mapOf("targetPhone" to normTarget))
            true
        } catch (e: Exception) {
            recordError(e, normWatcher, "Failed to request refresh for $normTarget")
            false
        }
    }
}

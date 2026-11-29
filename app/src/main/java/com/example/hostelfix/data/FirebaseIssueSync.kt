package com.example.hostelfix.data

import android.util.Log
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID

data class FirebaseIssueRecord(
    val syncKey: String = "",
    val studentEmail: String = "",
    val title: String = "",
    val description: String = "",
    val category: String = "MAINTENANCE",
    val status: String = "OPEN",
    val timeAgo: String = "Just now",
    val createdAt: Long = System.currentTimeMillis()
)

class FirebaseIssueSync(
    private val dao: HostelDao,
    private val database: FirebaseDatabase = FirebaseDatabase.getInstance(
        "https://hostelfix-app-74692-default-rtdb.asia-southeast1.firebasedatabase.app"
    )
) {
    companion object {
        private const val TAG = "FirebaseIssueSync"
    }

    private var activeListener: ValueEventListener? = null
    private var activeListenedRegNo: String? = null

    private fun sanitizeKey(raw: String): String =
        raw.trim()
            .lowercase()
            .replace("@", "_at_")
            .replace(Regex("[.#$\\[\\]/]"), "_")

    private fun normalizeCategory(raw: String): String =
        when (raw.trim().uppercase()) {
            "ACADEMICAL" -> "ACADEMICAL"
            else -> "MAINTENANCE"
        }

    private fun normalizeStatus(raw: String): String =
        when (raw.trim().uppercase()) {
            "IN_PROGRESS" -> "IN_PROGRESS"
            "RESOLVED" -> "RESOLVED"
            else -> "OPEN"
        }

    private fun issuesRef(studentId: String) =
        database.reference
            .child("students")
            .child(sanitizeKey(studentId))
            .child("issues")

    private suspend fun writeIssueInternal(issue: IssueEntity) {
        val cleanRegNo = issue.studentEmail.trim()
        val cleanTitle = issue.title.trim()
        if (!RegistrationNumberHelper.isValid(cleanRegNo) || cleanTitle.isBlank()) return

        val rawKey = issue.syncKey.trim().ifBlank { UUID.randomUUID().toString() }
        val effectiveSyncKey = sanitizeKey(rawKey).ifBlank { UUID.randomUUID().toString() }
        val normalizedCategory = normalizeCategory(issue.category)
        val normalizedStatus = normalizeStatus(issue.status)
        val resolvedCreatedAt = if (issue.createdAt > 0L) issue.createdAt else System.currentTimeMillis()
        val resolvedTimeAgo = issue.timeAgo.trim().ifBlank { "Just now" }

        val updatedIssue = issue.copy(
            syncKey = effectiveSyncKey,
            studentEmail = cleanRegNo,
            title = cleanTitle,
            description = issue.description.trim(),
            category = normalizedCategory,
            status = normalizedStatus,
            timeAgo = resolvedTimeAgo,
            createdAt = resolvedCreatedAt
        )
        if (updatedIssue != issue) {
            dao.insertIssue(updatedIssue)
        }

        val record = FirebaseIssueRecord(
            syncKey = effectiveSyncKey,
            studentEmail = cleanRegNo,
            title = cleanTitle,
            description = updatedIssue.description,
            category = normalizedCategory,
            status = normalizedStatus,
            timeAgo = resolvedTimeAgo,
            createdAt = resolvedCreatedAt
        )
        try {
            issuesRef(cleanRegNo)
                .child(effectiveSyncKey)
                .setValue(record)
                .await()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to backup issue $effectiveSyncKey", e)
        }
    }

    suspend fun backupIssue(issue: IssueEntity) = withContext(Dispatchers.IO) {
        val cleanRegNo = issue.studentEmail.trim()
        val cleanTitle = issue.title.trim()
        if (!RegistrationNumberHelper.isValid(cleanRegNo) || cleanTitle.isBlank()) return@withContext
        if (!FirebaseAuthHelper.ensureStudentSignedIn()) return@withContext
        writeIssueInternal(issue)
    }

    suspend fun deleteIssueFromFirebase(issue: IssueEntity) = withContext(Dispatchers.IO) {
        val cleanRegNo = issue.studentEmail.trim()
        val cleanSyncKey = sanitizeKey(issue.syncKey)
        if (!RegistrationNumberHelper.isValid(cleanRegNo) || cleanSyncKey.isBlank()) return@withContext
        if (!FirebaseAuthHelper.ensureStudentSignedIn()) return@withContext

        try {
            issuesRef(cleanRegNo)
                .child(cleanSyncKey)
                .removeValue()
                .await()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to delete issue $cleanSyncKey from Firebase", e)
        }
    }

    suspend fun backupAllIssuesToFirebase(email: String) = withContext(Dispatchers.IO) {
        val cleanRegNo = email.trim()
        if (!RegistrationNumberHelper.isValid(cleanRegNo)) return@withContext
        if (!FirebaseAuthHelper.ensureStudentSignedIn()) return@withContext

        try {
            val localIssues = dao.getIssuesOnceForStudent(cleanRegNo)
            localIssues.forEach { issue ->
                writeIssueInternal(issue)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to backup all issues for $cleanRegNo", e)
        }
    }

    suspend fun restoreIssuesFromFirebase(email: String) = withContext(Dispatchers.IO) {
        val cleanRegNo = email.trim()
        if (!RegistrationNumberHelper.isValid(cleanRegNo)) return@withContext
        if (!FirebaseAuthHelper.ensureStudentSignedIn()) return@withContext

        try {
            val snapshot = issuesRef(cleanRegNo).get().await()
            syncSnapshotToRoom(cleanRegNo, snapshot)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to restore issues for $cleanRegNo", e)
        }
    }

    suspend fun startLiveSyncForStudent(email: String, scope: CoroutineScope) {
        val cleanRegNo = email.trim()
        if (!RegistrationNumberHelper.isValid(cleanRegNo)) return
        if (!FirebaseAuthHelper.ensureStudentSignedIn()) return

        stopLiveSync()

        val ref = issuesRef(cleanRegNo)
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                scope.launch(Dispatchers.IO) {
                    syncSnapshotToRoom(cleanRegNo, snapshot)
                }
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "Live sync cancelled for $cleanRegNo: ${error.message}")
            }
        }
        activeListenedRegNo = cleanRegNo
        activeListener = listener
        ref.addValueEventListener(listener)
    }

    fun stopLiveSync() {
        val regNo = activeListenedRegNo
        val listener = activeListener
        if (regNo != null && listener != null) {
            try {
                issuesRef(regNo).removeEventListener(listener)
            } catch (e: Exception) {
                Log.e(TAG, "Error removing live sync listener", e)
            }
        }
        activeListenedRegNo = null
        activeListener = null
    }

    private suspend fun syncSnapshotToRoom(cleanRegNo: String, snapshot: DataSnapshot) {
        for (child in snapshot.children) {
            val remote = child.getValue(FirebaseIssueRecord::class.java) ?: continue
            val rawKey = remote.syncKey.trim().ifBlank { child.key.orEmpty().trim() }
            val effectiveSyncKey = sanitizeKey(rawKey)
            val cleanTitle = remote.title.trim()
            if (effectiveSyncKey.isBlank() || cleanTitle.isBlank()) continue

            val resolvedStudentId = remote.studentEmail.trim().ifBlank { cleanRegNo }
            val cleanDescription = remote.description.trim()
            val normalizedCategory = normalizeCategory(remote.category)
            val normalizedStatus = normalizeStatus(remote.status)
            val remoteTimeAgo = remote.timeAgo.trim()

            val existing = dao.getIssueBySyncKey(cleanRegNo, effectiveSyncKey)
            val resolvedCreatedAt = when {
                remote.createdAt > 0L -> remote.createdAt
                existing != null && existing.createdAt > 0L -> existing.createdAt
                else -> System.currentTimeMillis()
            }

            if (existing != null) {
                val resolvedTimeAgo = when {
                    remoteTimeAgo.isNotBlank() && remoteTimeAgo != "Restored" -> remoteTimeAgo
                    existing.timeAgo.isNotBlank() -> existing.timeAgo
                    else -> remoteTimeAgo.ifBlank { "Restored" }
                }
                if (
                    existing.status != normalizedStatus ||
                    existing.title != cleanTitle ||
                    existing.description != cleanDescription ||
                    existing.category != normalizedCategory
                ) {
                    dao.updateIssueFromSync(
                        email = cleanRegNo,
                        syncKey = effectiveSyncKey,
                        title = cleanTitle,
                        description = cleanDescription,
                        category = normalizedCategory,
                        status = normalizedStatus,
                        timeAgo = resolvedTimeAgo,
                        createdAt = resolvedCreatedAt
                    )
                }
            } else {
                dao.insertIssue(
                    IssueEntity(
                        syncKey = effectiveSyncKey,
                        studentEmail = resolvedStudentId,
                        title = cleanTitle,
                        description = cleanDescription,
                        category = normalizedCategory,
                        status = normalizedStatus,
                        timeAgo = remoteTimeAgo.ifBlank { "Restored" },
                        createdAt = resolvedCreatedAt
                    )
                )
            }
        }
    }

    suspend fun fetchAllIssuesForWarden(): List<FirebaseIssueRecord> = withContext(Dispatchers.IO) {
        if (!FirebaseAuthHelper.isSignedIn()) return@withContext emptyList()

        return@withContext try {
            val snapshot = database.reference.child("students").get().await()
            val allIssues = mutableListOf<FirebaseIssueRecord>()

            for (studentNode in snapshot.children) {
                val regNo = studentNode.key.orEmpty().trim()
                val issuesNode = studentNode.child("issues")
                for (issueNode in issuesNode.children) {
                    val record = issueNode.getValue(FirebaseIssueRecord::class.java) ?: continue
                    val key = sanitizeKey(record.syncKey.trim().ifBlank { issueNode.key.orEmpty().trim() })
                    if (key.isBlank() || record.title.isBlank()) continue

                    allIssues.add(
                        record.copy(
                            syncKey = key,
                            studentEmail = record.studentEmail.trim().ifBlank { regNo },
                            category = normalizeCategory(record.category),
                            status = normalizeStatus(record.status)
                        )
                    )
                }
            }
            allIssues.sortedByDescending { it.createdAt }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to fetch all issues for warden", e)
            emptyList()
        }
    }

    suspend fun updateIssueStatus(regNo: String, syncKey: String, newStatus: String): Boolean =
        withContext(Dispatchers.IO) {
            val cleanRegNo = regNo.trim()
            val cleanKey = sanitizeKey(syncKey)
            if (!RegistrationNumberHelper.isValid(cleanRegNo) || cleanKey.isBlank()) return@withContext false
            if (!FirebaseAuthHelper.isSignedIn()) return@withContext false

            return@withContext try {
                issuesRef(cleanRegNo)
                    .child(cleanKey)
                    .child("status")
                    .setValue(normalizeStatus(newStatus))
                    .await()
                true
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Failed to update issue status for $cleanKey", e)
                false
            }
        }
}
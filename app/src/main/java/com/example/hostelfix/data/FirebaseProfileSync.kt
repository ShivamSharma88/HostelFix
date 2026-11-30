package com.example.hostelfix.data

import android.util.Log
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID

data class FirebaseUserProfile(
    val username: String = "",
    val name: String = "",
    val hostelNumber: String = "",
    val roomNumber: String = "",
    val phoneNumber: String = "",
    val department: String = "",
    val linkedGoogleEmail: String? = null,
    val photoUrl: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

class FirebaseProfileSync(
    private val dao: HostelDao,
    private val database: FirebaseDatabase = FirebaseDatabase.getInstance(
        "https://hostelfix-app-74692-default-rtdb.asia-southeast1.firebasedatabase.app"
    )
) {
    companion object {
        private const val TAG = "FirebaseProfileSync"
    }

    private fun sanitizeKey(raw: String): String =
        raw.trim()
            .lowercase()
            .replace("@", "_at_")
            .replace(Regex("[.#$\\[\\]/]"), "_")

    private fun studentRef(regNo: String) =
        database.reference
            .child("students")
            .child(sanitizeKey(regNo))

    private fun profileRef(regNo: String) =
        studentRef(regNo).child("profile")

    private fun issuesRef(regNo: String) =
        studentRef(regNo).child("issues")

    private fun googleLinkRef(email: String) =
        database.reference
            .child("google_links")
            .child(sanitizeKey(email))

    suspend fun findRegNoForGoogleEmail(email: String): String? = withContext(Dispatchers.IO) {
        val cleanEmail = email.trim().lowercase()
        if (cleanEmail.isBlank()) return@withContext null

        dao.getUserByLinkedGoogleEmail(cleanEmail)?.username?.let { return@withContext it }

        if (!FirebaseAuthHelper.ensureStudentSignedIn()) return@withContext null

        return@withContext try {
            googleLinkRef(cleanEmail).get().await()
                .getValue(String::class.java)?.trim()?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to find regNo for Google email", e)
            null
        }
    }

    suspend fun backupProfile(user: UserEntity) = withContext(Dispatchers.IO) {
        val cleanRegNo = user.username.trim()
        if (!RegistrationNumberHelper.isValid(cleanRegNo)) return@withContext
        val cleanEmail = user.linkedGoogleEmail?.trim()?.lowercase()?.ifBlank { null }
        if (!FirebaseAuthHelper.ensureStudentSignedIn()) return@withContext

        try {
            if (cleanEmail != null) {
                val existingOwner = googleLinkRef(cleanEmail).get().await()
                    .getValue(String::class.java)?.trim()
                if (!existingOwner.isNullOrBlank() && !existingOwner.equals(cleanRegNo, ignoreCase = true)) {
                    throw IllegalStateException("This Google account is already linked to registration number $existingOwner.")
                }
                googleLinkRef(cleanEmail).setValue(cleanRegNo).await()
            }

            val profile = FirebaseUserProfile(
                username = cleanRegNo,
                name = user.name.trim(),
                hostelNumber = user.hostelNumber.trim(),
                roomNumber = user.roomNumber.trim(),
                phoneNumber = user.phoneNumber.trim(),
                department = user.department.trim(),
                linkedGoogleEmail = cleanEmail,
                photoUrl = user.photoUrl,
                updatedAt = System.currentTimeMillis()
            )
            profileRef(cleanRegNo).setValue(profile).await()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is IllegalStateException) throw e
            Log.e(TAG, "Failed to backup profile for $cleanRegNo", e)
        }
    }

    suspend fun restoreProfile(
        regNo: String,
        fallbackPlainPassword: String? = null
    ) = withContext(Dispatchers.IO) {
        val cleanRegNo = regNo.trim()
        if (cleanRegNo.isBlank()) return@withContext
        if (!FirebaseAuthHelper.ensureStudentSignedIn()) return@withContext

        try {
            val remote = profileRef(cleanRegNo).get().await()
                .getValue(FirebaseUserProfile::class.java)

            if (remote == null) {
                // Legacy account recovery: if issues exist under this regNo without a profile node,
                // seed a local Room user and backfill the missing profile node in Firebase.
                val hasRemoteIssues = issuesRef(cleanRegNo).limitToFirst(1).get().await().exists()
                val existingLocal = dao.getUserByUsername(cleanRegNo)

                if (existingLocal != null) {
                    backupProfile(existingLocal)
                } else if (hasRemoteIssues && RegistrationNumberHelper.isValid(cleanRegNo)) {
                    val passwordToHash = fallbackPlainPassword?.takeIf { it.isNotBlank() }
                        ?: UUID.randomUUID().toString()
                    val recoveredUser = UserEntity(
                        username = cleanRegNo,
                        password = PasswordHasher.hashPassword(passwordToHash),
                        name = "Student $cleanRegNo",
                        hostelNumber = "",
                        roomNumber = "",
                        phoneNumber = "",
                        department = "",
                        linkedGoogleEmail = null,
                        photoUrl = null
                    )
                    dao.insertUser(recoveredUser)
                    backupProfile(recoveredUser)
                }
                return@withContext
            }

            val remoteUsername = remote.username.trim()
            val remoteEmail = remote.linkedGoogleEmail?.trim()?.lowercase()?.ifBlank { null }
            val existing = dao.getUserByUsername(cleanRegNo)
                ?: if (remoteUsername.isNotBlank()) dao.getUserByUsername(remoteUsername) else null

            if (existing != null) {
                val mergedEmail = remoteEmail ?: existing.linkedGoogleEmail
                dao.updateUserDetails(
                    username = existing.username,
                    name = remote.name.trim().ifBlank { existing.name },
                    hostelNumber = remote.hostelNumber.trim().ifBlank { existing.hostelNumber },
                    roomNumber = remote.roomNumber.trim().ifBlank { existing.roomNumber },
                    phoneNumber = remote.phoneNumber.trim().ifBlank { existing.phoneNumber },
                    department = remote.department.trim().ifBlank { existing.department },
                    linkedGoogleEmail = mergedEmail
                )
                if (!mergedEmail.isNullOrBlank()) {
                    try {
                        googleLinkRef(mergedEmail).setValue(existing.username).await()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Could not backfill google_links for ${existing.username}", e)
                    }
                }
            } else {
                val targetRegNo = remoteUsername.ifBlank { cleanRegNo }
                if (RegistrationNumberHelper.isValid(targetRegNo)) {
                    val passwordToHash = fallbackPlainPassword?.takeIf { it.isNotBlank() }
                        ?: UUID.randomUUID().toString()
                    dao.insertUser(
                        UserEntity(
                            username = targetRegNo,
                            password = PasswordHasher.hashPassword(passwordToHash),
                            name = remote.name.trim().ifBlank { "Student $targetRegNo" },
                            hostelNumber = remote.hostelNumber.trim(),
                            roomNumber = remote.roomNumber.trim(),
                            phoneNumber = remote.phoneNumber.trim(),
                            department = remote.department.trim(),
                            linkedGoogleEmail = remoteEmail,
                            photoUrl = remote.photoUrl
                        )
                    )
                    if (!remoteEmail.isNullOrBlank()) {
                        try {
                            googleLinkRef(remoteEmail).setValue(targetRegNo).await()
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Log.w(TAG, "Could not backfill google_links for $targetRegNo", e)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to restore profile for $cleanRegNo", e)
        }
    }
}
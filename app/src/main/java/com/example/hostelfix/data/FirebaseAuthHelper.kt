package com.example.hostelfix.data

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

object FirebaseAuthHelper {
    private const val TAG = "FirebaseAuthHelper"

    private val auth: FirebaseAuth get() = FirebaseAuth.getInstance()
    private val database: FirebaseDatabase
        get() = FirebaseDatabase.getInstance(
            "https://hostelfix-app-74692-default-rtdb.asia-southeast1.firebasedatabase.app"
        )

    fun isSignedIn(): Boolean = auth.currentUser != null

    suspend fun ensureStudentSignedIn(): Boolean {
        return try {
            if (auth.currentUser == null) {
                Log.d(TAG, "Signing in anonymously...")
                auth.signInAnonymously().await()
            }
            val user = auth.currentUser
            Log.d(TAG, "ensureStudentSignedIn: uid=${user?.uid}, isAnonymous=${user?.isAnonymous}")
            if (user == null) {
                Log.w(TAG, "Anonymous sign-in finished with null currentUser")
            }
            user != null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to ensure student anonymous sign-in", e)
            false
        }
    }

    suspend fun signInWarden(email: String, password: String): Result<String> {
        return try {
            val result = auth.signInWithEmailAndPassword(email.trim(), password).await()
            val uid = result.user?.uid ?: return Result.failure(Exception("Missing UID"))
            val isAdmin = database.reference
                .child("admins")
                .child(uid)
                .get()
                .await()
                .getValue(Boolean::class.java) == true

            if (!isAdmin) {
                auth.signOut()
                return Result.failure(Exception("Account is not authorized as a Warden"))
            }
            Result.success(uid)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Warden sign-in failed", e)
            Result.failure(e)
        }
    }

    fun signOut() {
        auth.signOut()
    }
}
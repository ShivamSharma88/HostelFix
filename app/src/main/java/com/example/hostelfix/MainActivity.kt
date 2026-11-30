package com.example.hostelfix

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.hostelfix.data.FirebaseAuthHelper
import com.example.hostelfix.data.FirebaseIssueRecord
import com.example.hostelfix.data.FirebaseIssueSync
import com.example.hostelfix.data.FirebaseProfileSync
import com.example.hostelfix.data.HostelDatabase
import com.example.hostelfix.data.IssueEntity
import com.example.hostelfix.ui.add.AddIssueScreen
import com.example.hostelfix.ui.chatbot.HostelBuddyChatScreen
import com.example.hostelfix.ui.complaint.FileComplaintScreen
import com.example.hostelfix.ui.detail.IssueDetailScreen
import com.example.hostelfix.ui.home.HomeScreen
import com.example.hostelfix.ui.login.LoginScreen
import com.example.hostelfix.ui.profile.UserDetailsScreen
import com.example.hostelfix.ui.splash.SplashScreen
import com.example.hostelfix.ui.theme.HostelFixTheme
import com.example.hostelfix.ui.warden.WardenDashboardScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    companion object {
        private const val SYNC_TAG = "FirebaseSync"
        private const val DEFAULT_STUDENT_NAME = "Student"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val database = HostelDatabase.getDatabase(applicationContext)
        val dao = database.hostelDao()

        setContent {
            HostelFixTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val navController = rememberNavController()
                    val coroutineScope = rememberCoroutineScope()
                    val issueSync = remember { FirebaseIssueSync(dao) }
                    val profileSync = remember { FirebaseProfileSync(dao) }
                    var activeRegNo by remember { mutableStateOf<String?>(null) }
                    var studentName by remember { mutableStateOf(DEFAULT_STUDENT_NAME) }
                    var lastSubmitTime by remember { mutableLongStateOf(0L) }

                    var openCount by remember { mutableIntStateOf(0) }
                    var inProgressCount by remember { mutableIntStateOf(0) }
                    var resolvedCount by remember { mutableIntStateOf(0) }
                    var studentIssues by remember { mutableStateOf<List<IssueEntity>>(emptyList()) }
                    var wardenIssues by remember { mutableStateOf<List<FirebaseIssueRecord>>(emptyList()) }

                    DisposableEffect(Unit) {
                        onDispose {
                            issueSync.stopLiveSync()
                        }
                    }

                    LaunchedEffect(activeRegNo) {
                        val cleanRegNo = activeRegNo?.trim()?.takeIf { it.isNotEmpty() }
                        if (cleanRegNo == null) {
                            issueSync.stopLiveSync()
                            studentName = DEFAULT_STUDENT_NAME
                            openCount = 0
                            inProgressCount = 0
                            resolvedCount = 0
                            studentIssues = emptyList()
                            return@LaunchedEffect
                        }

                        try {
                            withTimeoutOrNull(10_000L) {
                                withContext(Dispatchers.IO) {
                                    try {
                                        profileSync.restoreProfile(cleanRegNo)
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                        Log.e(SYNC_TAG, "Profile restore failed", e)
                                    }
                                    try {
                                        issueSync.restoreIssuesFromFirebase(cleanRegNo)
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                        Log.e(SYNC_TAG, "Issues restore failed", e)
                                    }
                                    try {
                                        issueSync.backupAllIssuesToFirebase(cleanRegNo)
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                        Log.e(SYNC_TAG, "Issues backup failed", e)
                                    }
                                }
                            }
                            issueSync.startLiveSyncForStudent(cleanRegNo, lifecycleScope)
                            val refreshedName = withContext(Dispatchers.IO) {
                                dao.getUserByUsername(cleanRegNo)?.name?.trim()
                            }
                            if (!refreshedName.isNullOrBlank()) {
                                studentName = refreshedName
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Log.e(SYNC_TAG, "Restore failed", e)
                        }

                        launch(Dispatchers.IO) {
                            dao.getOpenCount(cleanRegNo).collectLatest { count ->
                                withContext(Dispatchers.Main) { openCount = count }
                            }
                        }
                        launch(Dispatchers.IO) {
                            dao.getInProgressCount(cleanRegNo).collectLatest { count ->
                                withContext(Dispatchers.Main) { inProgressCount = count }
                            }
                        }
                        launch(Dispatchers.IO) {
                            dao.getResolvedCount(cleanRegNo).collectLatest { count ->
                                withContext(Dispatchers.Main) { resolvedCount = count }
                            }
                        }
                        launch(Dispatchers.IO) {
                            dao.getIssuesForStudent(cleanRegNo).collectLatest { list ->
                                withContext(Dispatchers.Main) { studentIssues = list }
                            }
                        }
                    }

                    val deleteIssueAction: (IssueEntity) -> Unit = { issue ->
                        if (issue.canBeDeleted()) {
                            lifecycleScope.launch(Dispatchers.IO) {
                                dao.deleteIssue(issue)
                                try {
                                    withTimeoutOrNull(8_000L) {
                                        issueSync.deleteIssueFromFirebase(issue)
                                    }
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    Log.e(SYNC_TAG, "Delete failed", e)
                                }
                            }
                        }
                    }

                    fun createIssue(
                        title: String,
                        desc: String,
                        category: String,
                        onDone: () -> Unit
                    ) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastSubmitTime < 1500L) {
                            onDone()
                            return
                        }
                        lastSubmitTime = now

                        val regNo = activeRegNo?.trim()?.takeIf { it.isNotEmpty() }
                        if (regNo == null) {
                            onDone()
                            return
                        }

                        lifecycleScope.launch(Dispatchers.IO) {
                            val newIssue = IssueEntity(
                                studentEmail = regNo,
                                title = title,
                                description = desc,
                                category = category,
                                status = "OPEN",
                                timeAgo = "Just now"
                            )
                            val insertedId: Long = dao.insertIssue(newIssue)
                            val savedIssue = if (insertedId > 0L) {
                                newIssue.copy(id = insertedId.toInt())
                            } else {
                                newIssue
                            }
                            try {
                                withTimeoutOrNull(8_000L) {
                                    issueSync.backupIssue(savedIssue)
                                }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                Log.e(SYNC_TAG, "Backup failed", e)
                            }
                            withContext(Dispatchers.Main) {
                                onDone()
                            }
                        }
                    }

                    suspend fun loadWardenIssues(): List<FirebaseIssueRecord> {
                        return try {
                            withTimeoutOrNull(10_000L) {
                                withContext(Dispatchers.IO) {
                                    issueSync.fetchAllIssuesForWarden()
                                }
                            }.orEmpty()
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Log.e(SYNC_TAG, "Warden fetch failed", e)
                            emptyList()
                        }
                    }

                    fun refreshWardenIssues() {
                        coroutineScope.launch {
                            wardenIssues = loadWardenIssues()
                        }
                    }

                    NavHost(
                        navController = navController,
                        startDestination = "splash",
                        enterTransition = { fadeIn(tween(300)) },
                        exitTransition = { fadeOut(tween(200)) },
                        popEnterTransition = { fadeIn(tween(300)) },
                        popExitTransition = { fadeOut(tween(200)) }
                    ) {
                        composable("splash") {
                            SplashScreen(
                                onFinished = {
                                    navController.navigate("login") {
                                        popUpTo("splash") { inclusive = true }
                                        launchSingleTop = true
                                    }
                                }
                            )
                        }
                        composable("login") {
                            LoginScreen(
                                dao = dao,
                                profileSync = profileSync,
                                onLoginSuccess = { user ->
                                    activeRegNo = user.username.trim()
                                    studentName = user.name.trim().ifBlank { DEFAULT_STUDENT_NAME }
                                    navController.navigate("home") {
                                        popUpTo("login") { inclusive = true }
                                        launchSingleTop = true
                                    }
                                },
                                onWardenLoginSuccess = {
                                    coroutineScope.launch {
                                        wardenIssues = loadWardenIssues()
                                        navController.navigate("warden_dashboard") {
                                            popUpTo("login") { inclusive = true }
                                            launchSingleTop = true
                                        }
                                    }
                                }
                            )
                        }
                        composable("warden_dashboard") {
                            WardenDashboardScreen(
                                issues = wardenIssues,
                                onUpdateStatus = { regNo, syncKey, newStatus ->
                                    coroutineScope.launch {
                                        try {
                                            val updated = withTimeoutOrNull(8_000L) {
                                                withContext(Dispatchers.IO) {
                                                    issueSync.updateIssueStatus(regNo, syncKey, newStatus)
                                                }
                                            } ?: false
                                            if (updated) {
                                                wardenIssues = loadWardenIssues()
                                            }
                                        } catch (e: Exception) {
                                            if (e is CancellationException) throw e
                                            Log.e(SYNC_TAG, "Warden status update failed", e)
                                        }
                                    }
                                },
                                onRefresh = { refreshWardenIssues() },
                                onLogout = {
                                    FirebaseAuthHelper.signOut()
                                    wardenIssues = emptyList()
                                    navController.navigate("login") {
                                        popUpTo("warden_dashboard") { inclusive = true }
                                        launchSingleTop = true
                                    }
                                }
                            )
                        }
                        composable("home") {
                            HomeScreen(
                                studentEmail = activeRegNo ?: "",
                                studentName = studentName,
                                openCount = openCount,
                                inProgressCount = inProgressCount,
                                resolvedCount = resolvedCount,
                                issues = studentIssues,
                                onIssueClick = { issue ->
                                    navController.navigate("issue_detail/${issue.id}") {
                                        launchSingleTop = true
                                    }
                                },
                                onDeleteIssue = deleteIssueAction,
                                onNavigateToProfile = {
                                    navController.navigate("user_details") {
                                        launchSingleTop = true
                                    }
                                },
                                onNavigateToChat = {
                                    navController.navigate("chatbot") {
                                        launchSingleTop = true
                                    }
                                },
                                onNavigateToAdd = {
                                    navController.navigate("add_issue") {
                                        launchSingleTop = true
                                    }
                                },
                                onNavigateToComplaint = {
                                    navController.navigate("file_complaint") {
                                        launchSingleTop = true
                                    }
                                },
                                onLogout = {
                                    issueSync.stopLiveSync()
                                    FirebaseAuthHelper.signOut()
                                    activeRegNo = null
                                    studentName = DEFAULT_STUDENT_NAME
                                    openCount = 0
                                    inProgressCount = 0
                                    resolvedCount = 0
                                    studentIssues = emptyList()
                                    navController.navigate("login") {
                                        popUpTo("home") { inclusive = true }
                                        launchSingleTop = true
                                    }
                                }
                            )
                        }
                        composable(
                            route = "issue_detail/{issueId}",
                            arguments = listOf(navArgument("issueId") { type = NavType.IntType })
                        ) { entry ->
                            val issueId = entry.arguments?.getInt("issueId") ?: -1
                            IssueDetailScreen(
                                issue = studentIssues.firstOrNull { it.id == issueId },
                                onNavigateBack = { navController.popBackStack() },
                                onDelete = deleteIssueAction
                            )
                        }
                        composable("user_details") {
                            UserDetailsScreen(
                                username = activeRegNo ?: "",
                                dao = dao,
                                profileSync = profileSync,
                                onNavigateBack = { navController.popBackStack() },
                                onSaved = { updatedName ->
                                    studentName = updatedName.trim().ifBlank { DEFAULT_STUDENT_NAME }
                                    navController.popBackStack()
                                }
                            )
                        }
                        composable("add_issue") {
                            AddIssueScreen(
                                onNavigateBack = { navController.popBackStack() },
                                onSubmit = { title, desc, onDone ->
                                    createIssue(
                                        title = title,
                                        desc = desc,
                                        category = "MAINTENANCE",
                                        onDone = onDone
                                    )
                                }
                            )
                        }
                        composable("file_complaint") {
                            FileComplaintScreen(
                                onNavigateBack = { navController.popBackStack() },
                                onSubmitComplaint = { title, desc, category, onDone ->
                                    createIssue(
                                        title = title,
                                        desc = desc,
                                        category = category,
                                        onDone = onDone
                                    )
                                }
                            )
                        }
                        composable("chatbot") {
                            HostelBuddyChatScreen(
                                onNavigateBack = { navController.popBackStack() },
                                onSendPrompt = { prompt, onReply ->
                                    val reply = when {
                                        prompt.contains("status", ignoreCase = true) ||
                                                prompt.contains("open", ignoreCase = true) ||
                                                prompt.contains("count", ignoreCase = true) ->
                                            "$studentName, you currently have $openCount open, $inProgressCount in progress, and $resolvedCount resolved issues."
                                        prompt.contains("delete", ignoreCase = true) ||
                                                prompt.contains("window", ignoreCase = true) ->
                                            "You can delete a reported issue within 1 hour of filing from Home or Issue Details."
                                        prompt.contains("report", ignoreCase = true) ||
                                                prompt.contains("complaint", ignoreCase = true) ||
                                                prompt.contains("room", ignoreCase = true) ->
                                            "Use Quick Issue for fast maintenance entries or File Complaint to choose Maintenance or Academical."
                                        else ->
                                            "Your issues and profile save locally in Room and sync to Firebase Realtime Database."
                                    }
                                    onReply(reply)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
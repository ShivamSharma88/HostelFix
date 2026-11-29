package com.example.hostelfix.ui.profile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.hostelfix.data.FirebaseProfileSync
import com.example.hostelfix.data.GoogleAuthHelper
import com.example.hostelfix.data.HostelDao
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserDetailsScreen(
    username: String,
    dao: HostelDao,
    profileSync: FirebaseProfileSync = remember(dao) { FirebaseProfileSync(dao) },
    webClientId: String = "2475045038-ginqkrmuta8k629jid8tklepaoufre56.apps.googleusercontent.com",
    onNavigateBack: () -> Unit,
    onSaved: (updatedName: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val cleanRegNo = remember(username) { username.trim() }

    var name by remember { mutableStateOf("") }
    var hostelNumber by remember { mutableStateOf("") }
    var roomNumber by remember { mutableStateOf("") }
    var phoneNumber by remember { mutableStateOf("") }
    var department by remember { mutableStateOf("") }
    var linkedGoogleEmail by remember { mutableStateOf<String?>(null) }

    var isLinkingGoogle by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    val busy = isSaving || isLinkingGoogle

    LaunchedEffect(cleanRegNo) {
        if (cleanRegNo.isBlank()) return@LaunchedEffect
        val existing = dao.getUserByUsername(cleanRegNo)
        if (existing != null) {
            name = existing.name
            hostelNumber = existing.hostelNumber
            roomNumber = existing.roomNumber
            phoneNumber = existing.phoneNumber
            department = existing.department
            linkedGoogleEmail = existing.linkedGoogleEmail
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = {
                    Text(
                        text = "Profile Details",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                navigationIcon = {
                    TextButton(onClick = onNavigateBack, enabled = !busy) {
                        Text("Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            OutlinedCard(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Google Account",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = linkedGoogleEmail ?: "Not linked",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            isLinkingGoogle = true
                            statusMessage = null
                            isError = false

                            scope.launch {
                                val picked = GoogleAuthHelper.pickGoogleAccount(context, webClientId)
                                picked.onSuccess { account ->
                                    val pickedEmail = account.email.trim().lowercase()
                                    val targetRegNo = dao.getUserByUsername(cleanRegNo)?.username
                                        ?: cleanRegNo

                                    val alreadyLinkedOwner = dao.getUserByLinkedGoogleEmail(pickedEmail)
                                    if (
                                        alreadyLinkedOwner != null &&
                                        !alreadyLinkedOwner.username.equals(targetRegNo, ignoreCase = true)
                                    ) {
                                        statusMessage = "This Google account is already linked to ${alreadyLinkedOwner.username}."
                                        isError = true
                                        isLinkingGoogle = false
                                        return@launch
                                    }

                                    linkedGoogleEmail = pickedEmail
                                    if (name.isBlank() && !account.displayName.isNullOrBlank()) {
                                        name = account.displayName.trim()
                                    }

                                    val cleanName = name.trim().ifBlank { "Student $targetRegNo" }

                                    dao.updateUserDetails(
                                        username = targetRegNo,
                                        name = cleanName,
                                        hostelNumber = hostelNumber.trim(),
                                        roomNumber = roomNumber.trim(),
                                        phoneNumber = phoneNumber.trim(),
                                        department = department.trim(),
                                        linkedGoogleEmail = pickedEmail
                                    )

                                    dao.getUserByUsername(targetRegNo)?.let { updated ->
                                        try {
                                            withTimeoutOrNull(8000L) {
                                                profileSync.backupProfile(updated)
                                            }
                                        } catch (e: Exception) {
                                            if (e is kotlinx.coroutines.CancellationException) throw e
                                            android.util.Log.e("FirebaseProfileSync", "Link sync failed", e)
                                        }
                                    }

                                    statusMessage = "Linked $pickedEmail"
                                    isError = false
                                }.onFailure { err ->
                                    statusMessage = err.message ?: "Could not link Google account."
                                    isError = true
                                }
                                isLinkingGoogle = false
                            }
                        }
                    ) {
                        Text(
                            text = when {
                                isLinkingGoogle -> "Linking..."
                                linkedGoogleEmail == null -> "Link Google"
                                else -> "Change"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Full Name") },
                        singleLine = true,
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = hostelNumber,
                        onValueChange = { hostelNumber = it },
                        label = { Text("Hostel Number") },
                        singleLine = true,
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = roomNumber,
                        onValueChange = { roomNumber = it },
                        label = { Text("Room Number") },
                        singleLine = true,
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = phoneNumber,
                        onValueChange = { phoneNumber = it },
                        label = { Text("Phone Number") },
                        singleLine = true,
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = department,
                        onValueChange = { department = it },
                        label = { Text("Department") },
                        singleLine = true,
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (statusMessage != null) {
                Surface(
                    color = if (isError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = statusMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isError) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Button(
                onClick = {
                    if (cleanRegNo.isBlank() || busy) return@Button
                    val cleanPhone = phoneNumber.trim()
                    if (cleanPhone.isNotEmpty()) {
                        val digitsOnly = cleanPhone.filter { it.isDigit() }
                        if (digitsOnly.length < 10 || digitsOnly.length > 15) {
                            statusMessage = "Enter a valid phone number (10 to 15 digits)."
                            isError = true
                            return@Button
                        }
                    }

                    isSaving = true
                    statusMessage = null
                    isError = false

                    scope.launch {
                        val targetRegNo = dao.getUserByUsername(cleanRegNo)?.username
                            ?: cleanRegNo
                        val cleanName = name.trim().ifBlank { "Student $targetRegNo" }
                        val cleanHostel = hostelNumber.trim()
                        val cleanRoom = roomNumber.trim()
                        val cleanDept = department.trim()

                        dao.updateUserDetails(
                            username = targetRegNo,
                            name = cleanName,
                            hostelNumber = cleanHostel,
                            roomNumber = cleanRoom,
                            phoneNumber = cleanPhone,
                            department = cleanDept,
                            linkedGoogleEmail = linkedGoogleEmail
                        )

                        val updatedUser = dao.getUserByUsername(targetRegNo)
                        if (updatedUser != null) {
                            try {
                                withTimeoutOrNull(8000L) {
                                    profileSync.backupProfile(updatedUser)
                                }
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                android.util.Log.e("FirebaseProfileSync", "Profile backup failed", e)
                            }
                        }

                        isSaving = false
                        onSaved(cleanName)
                    }
                },
                enabled = !busy,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = if (isSaving) "Saving..." else "Save Profile",
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
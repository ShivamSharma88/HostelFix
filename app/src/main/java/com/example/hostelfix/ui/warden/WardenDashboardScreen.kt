package com.example.hostelfix.ui.warden

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.hostelfix.data.FirebaseIssueRecord

@Composable
fun WardenDashboardScreen(
    issues: List<FirebaseIssueRecord>,
    onUpdateStatus: (regNo: String, syncKey: String, newStatus: String) -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit
) {
    var selectedFilter by remember { mutableStateOf("ALL") }
    val filters = listOf("ALL", "OPEN", "IN_PROGRESS", "RESOLVED")

    val filteredIssues = remember(issues, selectedFilter) {
        if (selectedFilter == "ALL") issues else issues.filter { it.status == selectedFilter }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Warden Dashboard", style = MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onRefresh) { Text("Refresh") }
                TextButton(onClick = onLogout) { Text("Logout") }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            filters.forEach { filter ->
                FilterChip(
                    selected = selectedFilter == filter,
                    onClick = { selectedFilter = filter },
                    label = { Text(filter.replace("_", " ")) }
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(filteredIssues, key = { "${it.studentEmail}_${it.syncKey}" }) { issue ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(issue.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Reg: ${issue.studentEmail} • ${issue.category} • ${issue.status}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (issue.description.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(issue.description, style = MaterialTheme.typography.bodyMedium)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (issue.status == "OPEN") {
                                Button(
                                    onClick = { onUpdateStatus(issue.studentEmail, issue.syncKey, "IN_PROGRESS") }
                                ) {
                                    Text("Mark In Progress")
                                }
                            }
                            if (issue.status != "RESOLVED") {
                                OutlinedButton(
                                    onClick = { onUpdateStatus(issue.studentEmail, issue.syncKey, "RESOLVED") }
                                ) {
                                    Text("Resolve")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
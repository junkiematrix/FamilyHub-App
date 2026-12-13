package com.familyhub.app.ui.family

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.familyhub.app.data.model.ContactFamilyMember
import com.familyhub.app.data.model.FamilyRequest
import com.familyhub.app.ui.components.EditMemberProfileDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FamilyScreen(
    familyViewModel: FamilyViewModel = hiltViewModel(),
    onViewMemberDashboard: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val state by familyViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showAddPhoneDialog by remember { mutableStateOf(false) }
    var memberToUnpair by remember { mutableStateOf<ContactFamilyMember?>(null) }
    var memberToEdit by remember { mutableStateOf<ContactFamilyMember?>(null) }

    // Re-scan contacts whenever Family tab is opened (picks up newly granted READ_CONTACTS permission)
    LaunchedEffect(Unit) {
        familyViewModel.syncContactsAndFamily()
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            familyViewModel.clearStatusMessage()
        }
    }
    LaunchedEffect(state.errorMessage) {
        state.errorMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            familyViewModel.clearStatusMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Family & Pairing", fontWeight = FontWeight.Bold)
                        Text(
                            if (state.ownPhone.isNotBlank()) "My Number: ${state.ownPhone}" else "Phone not registered",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { familyViewModel.syncContactsAndFamily() }) {
                        if (state.isScanning) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Sync Contacts")
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showAddPhoneDialog = true },
                icon = { Icon(Icons.Default.PersonAdd, contentDescription = null) },
                text = { Text("Pair Device") }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // ── Section 1: Incoming Pairing Requests ─────────────────────────
            if (state.incomingPairRequests.isNotEmpty()) {
                item {
                    Text(
                        "Incoming Pairing Requests (${state.incomingPairRequests.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                itemsIndexed(state.incomingPairRequests, key = { index, req -> "incoming_${req.requesterPhone}_$index" }) { _, req ->
                    IncomingPairRequestCard(
                        request = req,
                        onAccept = { familyViewModel.acceptPairRequest(req.requesterPhone) },
                        onDecline = { familyViewModel.declinePairRequest(req.requesterPhone) }
                    )
                }
            }

            // ── Section 2: Paired Family Devices (Live Mutual Dashboard) ─────
            item {
                Text(
                    "Paired Devices (${state.pairedMembers.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            if (state.pairedMembers.isEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Group, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
                            Text("No Paired Devices Yet", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Send a pairing request to a contact or phone number. Once accepted, both phones appear directly on each other's Dashboard with real-time location and device telemetry.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(state.pairedMembers, key = { index, member -> "paired_${member.normalizedPhone}_$index" }) { _, member ->
                    PairedMemberCard(
                        member = member,
                        onViewDashboard = { onViewMemberDashboard(member.normalizedPhone) },
                        onEditProfile = { memberToEdit = member },
                        onStopSession = { memberToUnpair = member }
                    )
                }
            }

            // ── Section 3: Contacts Found on FamilyHub ───────────────────────
            item {
                Text(
                    "Contacts on FamilyHub (${state.registeredContacts.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            if (state.registeredContacts.isEmpty()) {
                item {
                    Text(
                        "No new contacts discovered on FamilyHub yet. When a saved contact registers their phone number, they appear here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                itemsIndexed(state.registeredContacts, key = { index, contact -> "discovered_${contact.normalizedPhone}_$index" }) { _, contact ->
                    ContactHubUserCard(
                        contact = contact,
                        onRequestPair = { familyViewModel.sendPairRequest(contact.normalizedPhone, contact.name) },
                        onIgnore = { familyViewModel.ignoreContact(contact.normalizedPhone) }
                    )
                }
            }
        }
    }

    if (showAddPhoneDialog) {
        var inputPhone by remember { mutableStateOf("") }
        var inputName by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAddPhoneDialog = false },
            title = { Text("Pair Family Device") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Enter the mobile number of your family member. Once they accept, both devices start sharing location & device telemetry automatically.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = inputName,
                        onValueChange = { inputName = it },
                        label = { Text("Member Name (e.g. Mom, Wife, Dad)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = inputPhone,
                        onValueChange = { inputPhone = it },
                        label = { Text("Phone Number") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (inputPhone.isNotBlank()) {
                            familyViewModel.sendPairRequest(inputPhone, inputName)
                            showAddPhoneDialog = false
                        }
                    },
                    enabled = inputPhone.isNotBlank()
                ) {
                    Text("Send Request")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddPhoneDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (memberToUnpair != null) {
        val member = memberToUnpair!!
        AlertDialog(
            onDismissRequest = { memberToUnpair = null },
            icon = { Icon(Icons.Default.LinkOff, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Stop Tracking & Sharing?") },
            text = {
                Text("Stopping this pairing with ${member.name} (${member.phone}) immediately stops both sharing your location/telemetry and watching theirs.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        familyViewModel.unpairMember(member.normalizedPhone)
                        memberToUnpair = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Stop Both")
                }
            },
            dismissButton = {
                TextButton(onClick = { memberToUnpair = null }) { Text("Cancel") }
            }
        )
    }

    memberToEdit?.let { target ->
        EditMemberProfileDialog(
            initialName = target.name,
            initialPhotoUri = target.photoUri,
            phone = target.normalizedPhone,
            onDismiss = { memberToEdit = null },
            onSave = { newName, newPhotoUri ->
                familyViewModel.updateMemberProfile(target.normalizedPhone, newName, newPhotoUri)
                memberToEdit = null
            }
        )
    }
}

@Composable
private fun PairedMemberCard(
    member: ContactFamilyMember,
    onViewDashboard: () -> Unit,
    onEditProfile: () -> Unit,
    onStopSession: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onViewDashboard() }
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    MemberAvatar(
                        photoUri = member.photoUri,
                        name = member.name,
                        sizeDp = 52,
                        modifier = Modifier.clickable { onEditProfile() }
                    )
                    Column {
                        Text(member.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(member.phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFFE8F5E9),
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text(
                                "Paired • Live Sync",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF1B5E20),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = onViewDashboard,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Dashboard, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("View")
                    }

                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Options")
                    }
                }
            }

            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Open Live Dashboard") },
                    leadingIcon = { Icon(Icons.Default.Dashboard, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        showMenu = false
                        onViewDashboard()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Edit Name & Photo") },
                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        showMenu = false
                        onEditProfile()
                    }
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Stop Sharing & Tracking", color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.Default.LinkOff, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    onClick = {
                        showMenu = false
                        onStopSession()
                    }
                )
            }
        }
    }
}

@Composable
private fun ContactHubUserCard(
    contact: ContactFamilyMember,
    onRequestPair: () -> Unit,
    onIgnore: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showMenu = true }
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    MemberAvatar(photoUri = contact.photoUri, name = contact.name, sizeDp = 44)
                    Column {
                        Text(contact.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        Text(contact.phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("On FamilyHub", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (contact.hasPendingRequestSent) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                "Requested",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = onRequestPair,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Pair")
                        }
                    }

                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Options")
                    }
                }
            }

            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Send Pairing Request") },
                    leadingIcon = { Icon(Icons.Default.PersonAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        showMenu = false
                        onRequestPair()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Ignore") },
                    leadingIcon = { Icon(Icons.Default.VisibilityOff, contentDescription = null) },
                    onClick = {
                        showMenu = false
                        onIgnore()
                    }
                )
            }
        }
    }
}

@Composable
private fun IncomingPairRequestCard(
    request: FamilyRequest,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        request.requesterName.take(1).uppercase().ifEmpty { "F" },
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
                Column {
                    Text(
                        "${request.requesterName} wants to pair devices with you",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        "Accepting shares live location & device telemetry both ways",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onDecline,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Decline")
                }
                Button(
                    onClick = onAccept,
                    modifier = Modifier.weight(1.4f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Accept & Pair")
                }
            }
        }
    }
}

@Composable
private fun MemberAvatar(photoUri: String?, name: String, sizeDp: Int, modifier: Modifier = Modifier) {
    val size = sizeDp.dp
    if (!photoUri.isNullOrBlank()) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(photoUri)
                .crossfade(true)
                .build(),
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(CircleShape)
        )
    } else {
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = name.take(1).uppercase().ifEmpty { "F" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }
}

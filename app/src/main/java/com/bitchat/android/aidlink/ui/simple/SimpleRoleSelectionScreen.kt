package com.bitchat.android.aidlink.ui.simple

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.bitchat.android.R
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.map.GnssLocationHelper
import kotlinx.coroutines.launch

object RoleSelectionTags {
    const val CAMP_HOST_BUTTON = "role_camp_host_button"
    const val VOLUNTEER_BUTTON = "role_volunteer_button"
    const val CAMP_NAME_INPUT = "camp_name_input"
    const val CAMP_SAVE_BUTTON = "camp_save_button"
    const val ERROR_TEXT = "camp_error_text"
}

@Composable
fun SimpleRoleSelectionScreen(
    localCampId: String,
    campRepository: CampRepository,
    onRoleSelected: (UserRole) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { AidLinkPreferences.getInstance(context) }
    var showCampDialog by remember { mutableStateOf(false) }
    var campNameInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = SimpleStrings.ROLE_TITLE,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.headlineMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = SimpleStrings.ROLE_SUBTITLE,
            fontSize = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(36.dp))

        // Big Button 1: Camp Host (min 64dp height)
        Button(
            onClick = { showCampDialog = true },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .testTag(RoleSelectionTags.CAMP_HOST_BUTTON),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = SimpleStrings.ROLE_CAMP_HOST_BUTTON,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = SimpleStrings.ROLE_CAMP_HOST_DESC,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f)
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Big Button 2: Volunteer Helper (min 64dp height)
        OutlinedButton(
            onClick = {
                prefs.setUserRole(UserRole.VOLUNTEER_HELPER)
                com.bitchat.android.services.NicknameProvider.setNickname(context, "Helper-${localCampId.take(4)}")
                onRoleSelected(UserRole.VOLUNTEER_HELPER)
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .testTag(RoleSelectionTags.VOLUNTEER_BUTTON),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        ) {
            Column(
                modifier = Modifier.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = SimpleStrings.ROLE_VOLUNTEER_BUTTON,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = SimpleStrings.ROLE_VOLUNTEER_DESC,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // Single-step dialog to name camp (silent GNSS)
    if (showCampDialog) {
        Dialog(onDismissRequest = { showCampDialog = false }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth().padding(8.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = SimpleStrings.CAMP_SETUP_DIALOG_TITLE,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, Color.Gray),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    ) {
                        BasicTextField(
                            value = campNameInput,
                            onValueChange = {
                                campNameInput = it
                                errorMessage = null
                            },
                            textStyle = TextStyle(fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                                .testTag(RoleSelectionTags.CAMP_NAME_INPUT)
                        )
                    }

                    errorMessage?.let { err ->
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 14.sp,
                            modifier = Modifier.testTag(RoleSelectionTags.ERROR_TEXT)
                        )
                    }

                    val saveButtonLabel = SimpleStrings.CAMP_SAVE_BUTTON
                    val cancelLabel = "Cancel"

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showCampDialog = false },
                            modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                        ) {
                            Text(cancelLabel, fontSize = 16.sp)
                        }

                        Button(
                            onClick = {
                                val trimmed = campNameInput.trim()
                                if (trimmed.isEmpty()) {
                                    errorMessage = SimpleStrings.CAMP_NAME_EMPTY
                                    return@Button
                                }
                                if (trimmed.toByteArray(Charsets.UTF_8).size > 24) {
                                    errorMessage = SimpleStrings.CAMP_NAME_TOO_LONG
                                    return@Button
                                }

                                scope.launch {
                                    val now = System.currentTimeMillis()
                                    // Silent GNSS lookup without blocking or displaying coordinates
                                    val coords = GnssLocationHelper.getLastKnownGnssFix(context)
                                    val lat = coords?.first ?: 0.0
                                    val lon = coords?.second ?: 0.0

                                    val camp = Camp(
                                        campId = localCampId.lowercase(),
                                        name = trimmed,
                                        lat = lat,
                                        lon = lon,
                                        lastUpdated = now,
                                        version = 1L
                                    )
                                    campRepository.upsertIfNewer(camp)
                                    prefs.recordCampReceivedAt(localCampId, now)
                                    prefs.setUserRole(UserRole.CAMP_HOST)
                                    com.bitchat.android.services.NicknameProvider.setNickname(context, trimmed)
                                    showCampDialog = false
                                    onRoleSelected(UserRole.CAMP_HOST)
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp)
                                .testTag(RoleSelectionTags.CAMP_SAVE_BUTTON)
                        ) {
                            Text(saveButtonLabel, fontSize = 16.sp)
                        }
                    }
                }
            }
        }
    }
}

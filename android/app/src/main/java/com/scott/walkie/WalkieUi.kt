package com.scott.walkie

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

// -----------------------------------------------------------------------------
// Shared building blocks
// -----------------------------------------------------------------------------

@Composable
private fun BrandHeader(compact: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = "WALKIE",
            color = WalkieGreen,
            fontSize = if (compact) 26.sp else 36.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = if (compact) 6.sp else 8.sp,
        )
        Text(
            text = "PUSH. TALK. DONE.",
            color = WalkieMuted,
            fontSize = 10.sp,
            letterSpacing = 2.4.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun WalkieField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onDone: (() -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        label = { Text(label, fontSize = 12.sp) },
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() ?: focus.clearFocus() }),
        shape = RoundedCornerShape(10.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = WalkieText,
            unfocusedTextColor = WalkieText,
            disabledTextColor = WalkieMuted,
            focusedContainerColor = WalkieField,
            unfocusedContainerColor = WalkieField,
            disabledContainerColor = WalkieField,
            focusedBorderColor = WalkieGreen,
            unfocusedBorderColor = WalkieBorder,
            disabledBorderColor = WalkieBorder,
            focusedLabelColor = WalkieGreen,
            unfocusedLabelColor = WalkieMuted,
            disabledLabelColor = WalkieMuted,
            cursorColor = WalkieGreen,
        ),
    )
}

@Composable
private fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    container: Color = WalkieGreen,
    content: Color = Color(0xFF06110C),
) {
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = container.copy(alpha = 0.35f),
            disabledContentColor = content.copy(alpha = 0.7f),
        ),
    ) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, maxLines = 1)
    }
}

@Composable
private fun WalkieCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = WalkieSurface,
        border = BorderStroke(1.dp, WalkieBorder),
    ) {
        Column(Modifier.padding(14.dp), content = content)
    }
}

@Composable
private fun ErrorText(message: String?) {
    if (!message.isNullOrBlank()) {
        Text(
            text = message,
            color = WalkieRed,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = WalkieMuted,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.6.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

// -----------------------------------------------------------------------------
// Boot, authentication, and verification
// -----------------------------------------------------------------------------

@Composable
fun BootScreen() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BrandHeader()
            Spacer(Modifier.height(26.dp))
            CircularProgressIndicator(color = WalkieGreen, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(12.dp))
            Text("CONNECTING TO SERVER", color = WalkieMuted, fontSize = 10.sp, letterSpacing = 1.6.sp)
        }
    }
}

@Composable
private fun ServerDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = WalkieSurfaceHigh,
        titleContentColor = WalkieText,
        textContentColor = WalkieMuted,
        title = { Text("Server address", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    "Enter the public address of your Walkie server. Use https:// in production. Plain http:// works only for a local server.",
                    color = WalkieMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(12.dp))
                WalkieField(value, { value = it }, "Server URL", keyboardType = KeyboardType.Uri)
                Spacer(Modifier.height(8.dp))
                Text("Example: https://walkie-server.onrender.com", color = WalkieMuted, fontSize = 10.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value) }) { Text("SAVE", color = WalkieGreen, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CANCEL", color = WalkieMuted) }
        },
    )
}

@Composable
fun AuthScreen(state: UiState, vm: AppViewModel) {
    var showServerDialog by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    Box(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BrandHeader()
            Spacer(Modifier.height(18.dp))
            WalkieCard {
                when (state.authMode) {
                    AuthMode.LOGIN -> LoginForm(state, vm)
                    AuthMode.SIGNUP -> SignUpForm(state, vm)
                    AuthMode.GOOGLE_USERNAME -> GoogleUsernameForm(state, vm)
                }
                ErrorText(state.authError)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Server: ${state.serverUrl}",
                color = WalkieMuted,
                fontSize = 10.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = { showServerDialog = true }) {
                Text("Server settings", color = WalkieGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    if (showServerDialog) {
        ServerDialog(
            current = state.serverUrl,
            onDismiss = { showServerDialog = false },
            onSave = {
                showServerDialog = false
                vm.saveServerUrl(it)
            },
        )
    }
}

@Composable
private fun GoogleButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, WalkieBorder),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color(0xFFF4F6F2),
            contentColor = Color(0xFF171A18),
            disabledContainerColor = Color(0xFFF4F6F2).copy(alpha = 0.45f),
            disabledContentColor = Color(0xFF171A18).copy(alpha = 0.6f),
        ),
    ) {
        Text("G", color = Color(0xFF4285F4), fontWeight = FontWeight.Black, fontSize = 18.sp)
        Spacer(Modifier.width(10.dp))
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun GoogleAuthButton(label: String, state: UiState, vm: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    GoogleButton(label, enabled = !state.authLoading) {
        val clientId = state.config?.googleClientId
        if (clientId.isNullOrBlank()) {
            vm.setAuthError("Google sign-in is not set up on the server yet. Add GOOGLE_CLIENT_ID on the server.")
            return@GoogleButton
        }
        scope.launch {
            try {
                val credential = requestGoogleIdToken(context, clientId)
                if (credential != null) vm.signInWithGoogle(credential.idToken, credential.phoneNumber)
            } catch (error: Exception) {
                vm.setAuthError(error.message ?: "Google sign-in did not complete. Try again.")
            }
        }
    }
}

@Composable
private fun LoginForm(state: UiState, vm: AppViewModel) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }

    SectionLabel("SIGN IN")
    WalkieField(email, { email = it }, "Email", keyboardType = KeyboardType.Email)
    Spacer(Modifier.height(8.dp))
    WalkieField(
        password,
        { password = it },
        "Password",
        isPassword = true,
        imeAction = ImeAction.Done,
        onDone = { vm.login(email, password) },
    )
    Spacer(Modifier.height(14.dp))
    PrimaryButton(
        text = if (state.authLoading) "PLEASE WAIT..." else "SIGN IN",
        onClick = { vm.login(email, password) },
        enabled = !state.authLoading,
    )
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = WalkieBorder)
        Text("OR", color = WalkieMuted, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 10.dp))
        HorizontalDivider(Modifier.weight(1f), color = WalkieBorder)
    }
    Spacer(Modifier.height(12.dp))
    GoogleAuthButton("Continue with Google", state, vm)
    Spacer(Modifier.height(6.dp))
    TextButton(onClick = { vm.switchAuthMode(AuthMode.SIGNUP) }, enabled = !state.authLoading) {
        Text("New here? Create an account", color = WalkieGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SignUpForm(state: UiState, vm: AppViewModel) {
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    val submit = { vm.signUp(name, email, phone, username, password, confirm) }

    SectionLabel("CREATE ACCOUNT")
    WalkieField(name, { name = it }, "Name")
    Spacer(Modifier.height(8.dp))
    WalkieField(email, { email = it }, "Email", keyboardType = KeyboardType.Email)
    Spacer(Modifier.height(8.dp))
    WalkieField(phone, { phone = it }, "Phone number", keyboardType = KeyboardType.Phone)
    Spacer(Modifier.height(8.dp))
    WalkieField(username, { username = it }, "Username (unique, 3-20 letters, numbers, _)")
    Spacer(Modifier.height(8.dp))
    WalkieField(password, { password = it }, "Password (8+ characters)", isPassword = true)
    Spacer(Modifier.height(8.dp))
    WalkieField(
        confirm,
        { confirm = it },
        "Confirm password",
        isPassword = true,
        imeAction = ImeAction.Done,
        onDone = submit,
    )
    Spacer(Modifier.height(14.dp))
    PrimaryButton(
        text = if (state.authLoading) "PLEASE WAIT..." else "CREATE ACCOUNT",
        onClick = submit,
        enabled = !state.authLoading,
    )
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = WalkieBorder)
        Text("OR", color = WalkieMuted, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 10.dp))
        HorizontalDivider(Modifier.weight(1f), color = WalkieBorder)
    }
    Spacer(Modifier.height(10.dp))
    GoogleAuthButton("Sign up with Google", state, vm)
    Spacer(Modifier.height(2.dp))
    TextButton(onClick = { vm.switchAuthMode(AuthMode.LOGIN) }, enabled = !state.authLoading) {
        Text("Already have an account? Sign in", color = WalkieGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun GoogleUsernameForm(state: UiState, vm: AppViewModel) {
    val profile = state.pendingGoogleProfile
    var username by rememberSaveable { mutableStateOf("") }

    SectionLabel("FINISH GOOGLE SIGN-UP")
    Text(
        "Google shared these details:",
        color = WalkieMuted,
        fontSize = 12.sp,
    )
    Spacer(Modifier.height(8.dp))
    ProfileInfoRow("Name", profile?.name.orEmpty().ifBlank { "Not shared" })
    ProfileInfoRow("Email", profile?.email.orEmpty().ifBlank { "Not shared" })
    ProfileInfoRow("Phone", profile?.phone.orEmpty().ifBlank { "Google did not share a phone number" })
    Spacer(Modifier.height(10.dp))
    Text(
        "Pick a unique username to finish your account.",
        color = WalkieMuted,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    )
    Spacer(Modifier.height(8.dp))
    WalkieField(
        username,
        { username = it },
        "Username (3-20 letters, numbers, _)",
        imeAction = ImeAction.Done,
        onDone = { vm.completeGoogleUsername(username) },
    )
    Spacer(Modifier.height(14.dp))
    PrimaryButton(
        text = if (state.authLoading) "PLEASE WAIT..." else "FINISH SETUP",
        onClick = { vm.completeGoogleUsername(username) },
        enabled = !state.authLoading,
    )
    Spacer(Modifier.height(4.dp))
    TextButton(onClick = { vm.switchAuthMode(AuthMode.LOGIN) }, enabled = !state.authLoading) {
        Text("Cancel", color = WalkieMuted, fontSize = 12.sp)
    }
}

@Composable
fun VerifyScreen(state: UiState, vm: AppViewModel) {
    val scroll = rememberScrollState()
    Box(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(scroll)
            .padding(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.widthIn(max = 460.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            BrandHeader(compact = true)
            Spacer(Modifier.height(18.dp))
            WalkieCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = WalkieGreen, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    SectionLabel("CONFIRM YOUR EMAIL")
                }
                Text(
                    state.user?.email.orEmpty(),
                    color = WalkieText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    state.verifyInfo ?: "Open the link in your confirmation email, then come back and tap I confirmed my email.",
                    color = WalkieMuted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(14.dp))
                if (state.devVerifyToken != null) {
                    PrimaryButton("CONFIRM EMAIL NOW", onClick = { vm.confirmEmailWithDevToken() })
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Email sending is not set up on this server yet. This button confirms the email inside the app for local testing. With email set up, the link in the email does the same job.",
                        color = WalkieMuted,
                        fontSize = 10.sp,
                        lineHeight = 15.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedButton(
                    onClick = { vm.checkEmailConfirmed() },
                    enabled = !state.verifySending,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, WalkieGreen.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = WalkieGreen),
                ) {
                    Text("I CONFIRMED MY EMAIL", fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { vm.resendVerification() }, enabled = !state.verifySending) {
                    Text(
                        if (state.verifySending) "PLEASE WAIT..." else "Resend email",
                        color = WalkieText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                TextButton(onClick = { vm.signOut() }) {
                    Text("Sign out / use another account", color = WalkieMuted, fontSize = 11.sp)
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Main shell: left drawer, top search, content, always-visible right panel
// -----------------------------------------------------------------------------

private data class DrawerEntry(val label: String, val icon: ImageVector, val screen: AppScreen?)

@Composable
fun MainShell(state: UiState, vm: AppViewModel) {
    var drawerOpen by remember { mutableStateOf(false) }
    BackHandler(enabled = drawerOpen) { drawerOpen = false }
    BackHandler(enabled = !drawerOpen && state.screen != AppScreen.MAIN) { vm.openScreen(AppScreen.MAIN) }

    Box(Modifier.fillMaxSize().background(WalkieBg)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val panelWidth = when {
                maxWidth < 430.dp -> 102.dp
                maxWidth < 760.dp -> 138.dp
                else -> 176.dp
            }
            val widePanel = maxWidth >= 520.dp
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    if (state.screen == AppScreen.MAIN) {
                        MainTopBar(state, vm, onMenu = { drawerOpen = true })
                    } else {
                        SubTopBar(
                            title = when (state.screen) {
                                AppScreen.PROFILE -> "My Profile"
                                AppScreen.FRIENDS -> "Friends"
                                AppScreen.GROUPS -> "Groups"
                                AppScreen.ROOMS -> "Rooms"
                                AppScreen.BLOCKED -> "Blocked"
                                AppScreen.SETTINGS -> "Settings"
                                AppScreen.MAIN -> ""
                            },
                            onMenu = { drawerOpen = true },
                            onBack = { vm.openScreen(AppScreen.MAIN) },
                            onRefresh = {
                                if (state.screen == AppScreen.PROFILE) {
                                    vm.refreshProfile()
                                    vm.refreshLists()
                                } else {
                                    vm.refreshLists()
                                }
                            },
                        )
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when (state.screen) {
                            AppScreen.MAIN -> MainContent(state, vm)
                            AppScreen.PROFILE -> ProfileScreen(state, vm)
                            AppScreen.FRIENDS -> FriendsScreen(state, vm)
                            AppScreen.GROUPS -> GroupsScreen(state, vm)
                            AppScreen.ROOMS -> RoomsScreen(state, vm)
                            AppScreen.BLOCKED -> BlockedScreen(state, vm)
                            AppScreen.SETTINGS -> SettingsScreen(state, vm)
                        }
                        if (state.screen == AppScreen.MAIN && state.searchQuery.trim().length >= 2) {
                            SearchDropdown(state, vm, Modifier.align(Alignment.TopStart).padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                    }
                }
                RightPanel(
                    modifier = Modifier.width(panelWidth).fillMaxHeight(),
                    state = state,
                    vm = vm,
                    wide = widePanel,
                )
            }
        }

        if (drawerOpen) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .clickable { drawerOpen = false },
            )
            Surface(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .width(288.dp),
                color = WalkieSurface,
                border = BorderStroke(1.dp, WalkieBorder),
            ) {
                DrawerContent(state, vm) { drawerOpen = false }
            }
        }
    }
}

@Composable
private fun DrawerContent(state: UiState, vm: AppViewModel, close: () -> Unit) {
    val user = state.user ?: return
    val entries = listOf(
        DrawerEntry("My Profile", Icons.Default.AccountCircle, AppScreen.PROFILE),
        DrawerEntry("Friends", Icons.Default.Person, AppScreen.FRIENDS),
        DrawerEntry("Groups", Icons.Default.List, AppScreen.GROUPS),
        DrawerEntry("Rooms", Icons.Default.Home, AppScreen.ROOMS),
        DrawerEntry("Blocked", Icons.Default.Lock, AppScreen.BLOCKED),
        DrawerEntry("Settings", Icons.Default.Settings, AppScreen.SETTINGS),
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 22.dp)) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text("WALKIE", color = WalkieGreen, fontSize = 26.sp, fontWeight = FontWeight.Black, letterSpacing = 5.sp)
            Spacer(Modifier.height(10.dp))
            Text("@${user.username}", color = WalkieText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(user.email, color = WalkieMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(
                if (state.status == "busy") "Busy" else "Available",
                color = if (state.status == "busy") WalkieGold else WalkieGreen,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                when (user.provider) {
                    "google" -> "Signed in with Google"
                    "both" -> "Google + password account"
                    else -> "Email and password account"
                },
                color = WalkieMuted,
                fontSize = 10.sp,
            )
        }
        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = WalkieBorder)
        Spacer(Modifier.height(8.dp))
        entries.forEach { entry ->
            val selected = state.screen == entry.screen
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) WalkieGreen.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable {
                        close()
                        vm.openScreen(entry.screen!!)
                    }
                    .padding(horizontal = 12.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(entry.icon, contentDescription = null, tint = if (selected) WalkieGreen else WalkieMuted, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(entry.label, color = if (selected) WalkieGreen else WalkieText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = WalkieBorder)
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    close()
                    vm.signOut()
                }
                .padding(horizontal = 22.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.ExitToApp, contentDescription = null, tint = WalkieRed, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text("Sign out", color = WalkieRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.weight(1f))
        Text(
            "Walkie 0.1.0 · first version",
            color = WalkieMuted,
            fontSize = 10.sp,
            modifier = Modifier.padding(20.dp),
        )
    }
}

@Composable
private fun MainTopBar(state: UiState, vm: AppViewModel, onMenu: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onMenu) {
            Icon(Icons.Default.Menu, contentDescription = "Open menu", tint = WalkieText)
        }
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = { vm.onSearchQueryChange(it) },
            modifier = Modifier.weight(1f),
            singleLine = true,
            placeholder = { Text("Search username, email, phone", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = WalkieMuted, modifier = Modifier.size(18.dp)) },
            trailingIcon = if (state.searchQuery.isNotEmpty()) {
                {
                    IconButton(onClick = { vm.clearSearch() }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear search", tint = WalkieMuted, modifier = Modifier.size(17.dp))
                    }
                }
            } else null,
            textStyle = TextStyle(color = WalkieText, fontSize = 13.sp),
            shape = RoundedCornerShape(24.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = WalkieGreen,
                unfocusedBorderColor = WalkieBorder,
                focusedContainerColor = WalkieSurface,
                unfocusedContainerColor = WalkieSurface,
                cursorColor = WalkieGreen,
                focusedTextColor = WalkieText,
                unfocusedTextColor = WalkieText,
                focusedPlaceholderColor = WalkieMuted,
                unfocusedPlaceholderColor = WalkieMuted,
            ),
        )
        Spacer(Modifier.width(4.dp))
    }
}

@Composable
private fun SubTopBar(title: String, onMenu: () -> Unit, onBack: () -> Unit, onRefresh: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onMenu) {
            Icon(Icons.Default.Menu, contentDescription = "Open menu", tint = WalkieText)
        }
        IconButton(onClick = onBack) {
            Icon(Icons.Default.ArrowBack, contentDescription = "Back to main screen", tint = WalkieText)
        }
        Text(title, color = WalkieText, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        IconButton(onClick = onRefresh) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = WalkieGreen)
        }
    }
}

@Composable
private fun SearchDropdown(state: UiState, vm: AppViewModel, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().heightIn(max = 340.dp),
        shape = RoundedCornerShape(14.dp),
        color = WalkieSurfaceHigh,
        border = BorderStroke(1.dp, WalkieBorder),
        shadowElevation = 10.dp,
    ) {
        when {
            state.searching && state.searchResults.isEmpty() -> {
                Text("Searching...", color = WalkieMuted, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
            }
            state.searchResults.isEmpty() -> {
                Text(
                    "No users found. Try a username, email, or phone number.",
                    color = WalkieMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(16.dp),
                )
            }
            else -> {
                LazyColumn(Modifier.padding(vertical = 4.dp)) {
                    items(state.searchResults, key = { it.id }) { peer ->
                        SearchResultRow(peer, vm)
                        HorizontalDivider(color = WalkieBorder.copy(alpha = 0.55f))
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(peer: Peer, vm: AppViewModel) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "@${peer.username}",
                color = if (peer.online) WalkieText else WalkieMuted,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(peer.name, color = WalkieMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val peerBusy = peer.online && peer.status == "busy"
            Text(
                when {
                    peerBusy -> "Busy"
                    peer.online -> "Online"
                    else -> "Offline"
                },
                color = when {
                    peerBusy -> WalkieGold
                    peer.online -> WalkieGreen
                    else -> WalkieMuted
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        if (!peer.isBlocked) {
            TextButton(
                onClick = { vm.chatWith(peer) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.defaultMinSize(minWidth = 0.dp, minHeight = 0.dp).height(34.dp),
            ) {
                Text("Chat", color = WalkieGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(60.dp)) {
                IconButton(onClick = { vm.toggleFriend(peer) }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = if (peer.isFriend) "Remove friend" else "Add friend",
                        tint = if (peer.isFriend) WalkieGold else WalkieMuted,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text(
                    if (peer.isFriend) "Friends added" else "Add friend",
                    color = if (peer.isFriend) WalkieGold else WalkieMuted,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
        BlockToggleColumn(
            blocked = peer.isBlocked,
            onToggle = { if (peer.isBlocked) vm.unblockUser(peer) else vm.blockUser(peer) },
            modifier = Modifier.width(60.dp),
        )
    }
}

// Red circle with an X to block. Turns into a green circle with a check (Unblock) when blocked.
@Composable
private fun BlockToggleColumn(blocked: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val color = if (blocked) WalkieGreen else WalkieRed
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onToggle, modifier = Modifier.size(32.dp)) {
            Box(
                Modifier.size(22.dp).border(1.5.dp, color, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (blocked) Icons.Default.Check else Icons.Default.Close,
                    contentDescription = if (blocked) "Unblock" else "Block",
                    tint = color,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Text(
            if (blocked) "Unblock" else "Block",
            color = color,
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

// -----------------------------------------------------------------------------
// Main PTT area
// -----------------------------------------------------------------------------

@Composable
private fun MainContent(state: UiState, vm: AppViewModel) {
    val context = LocalContext.current
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.showMessage("Microphone access is needed to talk.")
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SelectedPeerHeader(state, vm)
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val diameter = minOf(maxWidth * 0.78f, maxHeight * 0.78f, 300.dp).coerceAtLeast(108.dp)
            PttCircle(
                state = state,
                diameter = diameter,
                onPressStart = {
                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        vm.startPtt()
                        true
                    } else {
                        micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        false
                    }
                },
                onPressEnd = { vm.stopPtt() },
            )
        }
        PttStatus(state, Modifier.padding(bottom = 6.dp))
    }
}

@Composable
private fun SelectedPeerHeader(state: UiState, vm: AppViewModel) {
    val peer = state.selected
    val group = state.selectedGroup
    val room = state.room
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = WalkieSurface,
        border = BorderStroke(1.dp, WalkieBorder),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            room != null -> WalkieGreen
                            group != null -> if (group.anyoneOnline) WalkieGreen else WalkieOffline
                            peer == null -> WalkieMuted
                            peer.online && peer.status == "busy" -> WalkieGold
                            peer.online -> WalkieGreen
                            else -> WalkieOffline
                        },
                    ),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        room != null -> "ROOM · ${room.members.size} ${if (room.members.size == 1) "PERSON" else "PEOPLE"}"
                        group != null -> "GROUP · ${group.members.size} MEMBER${if (group.members.size == 1) "" else "S"}"
                        else -> "TALKING TO"
                    },
                    color = WalkieMuted,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        room != null -> room.name
                        group != null -> group.name
                        peer == null -> "No one selected"
                        else -> "@${peer.username}"
                    },
                    color = if (room == null && group == null && peer == null) WalkieMuted else WalkieText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (room == null && group == null && peer != null) {
                val peerBusy = peer.online && peer.status == "busy"
                Text(
                    when {
                        peerBusy -> "BUSY"
                        peer.online -> "ONLINE"
                        else -> "OFFLINE"
                    },
                    color = when {
                        peerBusy -> WalkieGold
                        peer.online -> WalkieGreen
                        else -> WalkieMuted
                    },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                )
                Spacer(Modifier.width(8.dp))
            }
            if (room != null || group != null || peer != null) {
                OutlinedButton(
                    onClick = { vm.endChat() },
                    modifier = Modifier.height(32.dp),
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.dp, WalkieBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = WalkieText),
                ) {
                    Text(if (room != null) "Leave" else "End chat", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun PttCircle(state: UiState, diameter: Dp, onPressStart: () -> Boolean, onPressEnd: () -> Unit) {
    val latestPressStart = rememberUpdatedState(onPressStart)
    val latestPressEnd = rememberUpdatedState(onPressEnd)
    val ptt = state.ptt
    val transmitting = ptt is PttState.Transmitting
    val listening = ptt is PttState.Listening
    val accent = when {
        transmitting -> WalkieRed
        listening -> WalkieAmber
        else -> WalkieGreen
    }
    val halo = when {
        transmitting -> WalkieRed.copy(alpha = 0.16f)
        listening -> WalkieAmber.copy(alpha = 0.12f)
        else -> Color.Transparent
    }
    val label = when {
        transmitting -> "ON AIR"
        listening -> "LISTENING"
        else -> "HOLD TO TALK"
    }

    Box(Modifier.size(diameter + 26.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(diameter + if (transmitting || listening) 24.dp else 0.dp)
                .clip(CircleShape)
                .background(halo),
        )
        Box(
            Modifier
                .size(diameter)
                .shadow(
                    elevation = if (transmitting) 18.dp else 0.dp,
                    shape = CircleShape,
                    ambientColor = WalkieRed.copy(alpha = 0.8f),
                    spotColor = WalkieRed.copy(alpha = 0.8f),
                )
                .clip(CircleShape)
                .background(Color.Black)
                .border(7.dp, accent, CircleShape)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            val started = latestPressStart.value()
                            try {
                                tryAwaitRelease()
                            } finally {
                                if (started) latestPressEnd.value()
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "PTT",
                    color = accent,
                    fontSize = (diameter.value * 0.27f).coerceIn(30f, 68f).sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 2.sp,
                )
                Text(
                    text = label,
                    color = accent.copy(alpha = 0.9f),
                    fontSize = (diameter.value * 0.062f).coerceIn(8f, 12f).sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun PttStatus(state: UiState, modifier: Modifier = Modifier) {
    val selected = state.selected
    val group = state.selectedGroup
    val room = state.room
    val myId = state.user?.id
    val ptt = state.ptt
    val message: String
    val color: Color
    when {
        ptt is PttState.Transmitting -> {
            message = when {
                ptt.roomKey != null -> "Transmitting to the room — release to stop"
                ptt.groupId != null -> "Transmitting to the group — release to stop"
                else -> "Transmitting — release to stop"
            }
            color = WalkieRed
        }
        ptt is PttState.Listening -> {
            message = when {
                ptt.roomKey != null -> "Listening to @${ptt.callerName} in ${ptt.roomName} — wait for them to finish"
                ptt.groupId != null -> "Listening to @${ptt.callerName} in ${ptt.groupName} — wait for them to finish"
                else -> "Listening to @${ptt.callerName.ifBlank { selected?.username.orEmpty() }} — wait for them to finish"
            }
            color = WalkieAmber
        }
        room != null && room.others(myId).isEmpty() -> {
            message = "Share the room name so others can join."
            color = WalkieMuted
        }
        room != null && !state.wsConnected -> {
            message = "Connecting to the live channel..."
            color = WalkieMuted
        }
        room != null -> {
            message = "Hold PTT to talk to everyone in the room."
            color = WalkieText
        }
        group != null && group.members.isEmpty() -> {
            message = "Add friends to the group first."
            color = WalkieMuted
        }
        group != null && !group.anyoneOnline -> {
            message = "No one in the group is online."
            color = WalkieMuted
        }
        group != null && !state.wsConnected -> {
            message = "Connecting to the live channel..."
            color = WalkieMuted
        }
        group != null -> {
            message = "Hold PTT to talk to everyone online in the group."
            color = WalkieText
        }
        selected == null -> {
            message = "Pick a friend or a group, or search above."
            color = WalkieMuted
        }
        !selected.online -> {
            message = "User is offline"
            color = WalkieMuted
        }
        !state.wsConnected -> {
            message = "Connecting to the live channel..."
            color = WalkieMuted
        }
        else -> {
            message = "Hold PTT to talk. Release to let them reply."
            color = WalkieText
        }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(message, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (state.wsConnected) WalkieGreen else WalkieOffline),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                if (state.wsConnected) "LIVE" else "CONNECTING",
                color = WalkieMuted,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp,
            )
        }
    }
}

// -----------------------------------------------------------------------------
// Always-visible narrow right panel
// -----------------------------------------------------------------------------

@Composable
private fun RightPanel(modifier: Modifier, state: UiState, vm: AppViewModel, wide: Boolean) {
    Column(modifier.background(WalkiePanel).border(1.dp, WalkieBorder)) {
        PanelHeader("FRIENDS", state.friends.size)
        LazyColumn(
            modifier = Modifier.weight(0.54f).fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 2.dp),
        ) {
            if (state.friends.isEmpty()) {
                item { PanelEmpty("No friends yet") }
            }
            items(state.friends, key = { "f-${it.id}" }) { peer ->
                PanelPeerRow(
                    peer = peer,
                    selected = state.selected?.id == peer.id,
                    wide = wide,
                    onClick = { vm.selectPeer(peer) },
                )
            }
        }
        HorizontalDivider(color = Color(0xFFC7CCC5), thickness = 1.dp)
        PanelHeader("RECENT", state.recent.size)
        LazyColumn(
            modifier = Modifier.weight(0.46f).fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 2.dp),
        ) {
            if (state.recent.isEmpty()) {
                item { PanelEmpty("No recent chats") }
            }
            items(state.recent, key = { "r-${it.id}" }) { peer ->
                PanelPeerRow(
                    peer = peer,
                    selected = state.selected?.id == peer.id,
                    wide = wide,
                    onClick = { vm.selectPeer(peer) },
                    onBlockToggle = { if (peer.isBlocked) vm.unblockUser(peer) else vm.blockUser(peer) },
                )
            }
        }
    }
}

@Composable
private fun PanelHeader(title: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 7.dp, top = 11.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = WalkieInk, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.3.sp, modifier = Modifier.weight(1f))
        Text(count.toString(), color = WalkieOffline, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PanelEmpty(text: String) {
    Text(text, color = WalkieOffline, fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
}

@Composable
private fun PanelPeerRow(peer: Peer, selected: Boolean, wide: Boolean, onClick: () -> Unit, onBlockToggle: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(if (selected) Color(0xFFCDEFD9) else Color.Transparent)
            .padding(horizontal = 7.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (peer.online) WalkieGreenDark else WalkieOffline),
        )
        Spacer(Modifier.width(5.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = "@${peer.username}",
                color = if (peer.online) WalkieInk else WalkieOffline,
                fontSize = if (wide) 13.sp else 11.sp,
                fontWeight = if (selected || peer.online) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (wide) {
                Text(
                    text = peer.name,
                    color = WalkieOffline,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onBlockToggle != null) {
            val color = if (peer.isBlocked) WalkieGreenDark else WalkieRed
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBlockToggle),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(16.dp).border(1.3.dp, color, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (peer.isBlocked) Icons.Default.Check else Icons.Default.Close,
                        contentDescription = if (peer.isBlocked) "Unblock" else "Block",
                        tint = color,
                        modifier = Modifier.size(10.dp),
                    )
                }
            }
            Spacer(Modifier.width(2.dp))
        }
    }
}

// -----------------------------------------------------------------------------
// Profile, friends, and blocked pages
// -----------------------------------------------------------------------------

@Composable
private fun ProfileInfoRow(label: String, value: String) {
    Column(Modifier.padding(vertical = 5.dp)) {
        Text(label.uppercase(), color = WalkieMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        Text(value, color = WalkieText, fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp)
    }
}

@Composable
private fun ProfileScreen(state: UiState, vm: AppViewModel) {
    val user = state.user ?: return
    var newEmail by rememberSaveable { mutableStateOf("") }
    var emailPassword by rememberSaveable { mutableStateOf("") }
    var currentPassword by rememberSaveable { mutableStateOf("") }
    var newPassword by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable(user.id, user.phone) { mutableStateOf(user.phone) }

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(12.dp),
    ) {
        WalkieCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("ACCOUNT")
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { vm.refreshProfile() },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    modifier = Modifier.defaultMinSize(minWidth = 0.dp, minHeight = 0.dp).height(30.dp),
                ) {
                    Text("Refresh profile", color = WalkieGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            ProfileInfoRow("Name", user.name)
            ProfileInfoRow("Username", "@${user.username}")
            ProfileInfoRow("Email", user.email + if (user.emailVerified) "  (confirmed)" else "  (not confirmed)")
            ProfileInfoRow("Phone", user.phone.ifBlank { "Not provided" })
            ProfileInfoRow(
                "Password",
                if (user.hasPassword) "•••••••• (hidden)" else "Not set — Google sign-in only",
            )
        }
        Spacer(Modifier.height(10.dp))
        WalkieCard {
            SectionLabel("PHONE NUMBER")
            Text(
                "Your phone helps friends find you. You can change it any time.",
                color = WalkieMuted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(8.dp))
            WalkieField(phone, { phone = it }, "Phone number", enabled = !state.profileBusy, keyboardType = KeyboardType.Phone)
            Spacer(Modifier.height(10.dp))
            PrimaryButton(
                text = if (state.profileBusy) "PLEASE WAIT..." else "SAVE PHONE NUMBER",
                onClick = { vm.updatePhone(phone) },
                enabled = !state.profileBusy,
            )
        }
        Spacer(Modifier.height(10.dp))
        WalkieCard {
            SectionLabel("CHANGE EMAIL")
            Text(
                "We send a confirmation link to the new address. Your current email stays active until you confirm.",
                color = WalkieMuted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(8.dp))
            WalkieField(newEmail, { newEmail = it }, "New email", enabled = !state.profileBusy, keyboardType = KeyboardType.Email)
            if (user.hasPassword) {
                Spacer(Modifier.height(8.dp))
                WalkieField(emailPassword, { emailPassword = it }, "Current password", enabled = !state.profileBusy, isPassword = true)
            }
            Spacer(Modifier.height(10.dp))
            PrimaryButton(
                text = if (state.profileBusy) "PLEASE WAIT..." else "SEND CONFIRMATION EMAIL",
                onClick = { vm.requestEmailChange(newEmail, emailPassword) },
                enabled = !state.profileBusy,
            )
        }
        Spacer(Modifier.height(10.dp))
        WalkieCard {
            SectionLabel(if (user.hasPassword) "CHANGE PASSWORD" else "SET A PASSWORD")
            if (user.hasPassword) {
                WalkieField(currentPassword, { currentPassword = it }, "Current password", enabled = !state.profileBusy, isPassword = true)
                Spacer(Modifier.height(8.dp))
            }
            WalkieField(newPassword, { newPassword = it }, "New password (8+ characters)", enabled = !state.profileBusy, isPassword = true)
            Spacer(Modifier.height(8.dp))
            WalkieField(
                confirmPassword,
                { confirmPassword = it },
                "Confirm new password",
                enabled = !state.profileBusy,
                isPassword = true,
                imeAction = ImeAction.Done,
                onDone = { vm.changePassword(currentPassword, newPassword, confirmPassword) },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "We send a notice email after the password changes.",
                color = WalkieMuted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(10.dp))
            PrimaryButton(
                text = when {
                    state.profileBusy -> "PLEASE WAIT..."
                    user.hasPassword -> "CHANGE PASSWORD"
                    else -> "SET PASSWORD"
                },
                onClick = { vm.changePassword(currentPassword, newPassword, confirmPassword) },
                enabled = !state.profileBusy,
            )
        }
        if (!state.profileMessage.isNullOrBlank()) {
            Text(
                state.profileMessage,
                color = WalkieGreen,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp),
            )
        }
        ErrorText(state.profileError)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SettingsScreen(state: UiState, vm: AppViewModel) {
    val context = LocalContext.current
    val tick = state.resumeTick
    var help by remember { mutableStateOf<Pair<String, String>?>(null) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.showMessage("Microphone access is needed to talk.")
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    val micGranted = remember(tick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val notificationsGranted = remember(tick) {
        if (Build.VERSION.SDK_INT < 33) true
        else ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val batteryGranted = remember(tick) {
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            pm != null && pm.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
    }
    val overlayGranted = remember(tick) { AndroidSettings.canDrawOverlays(context) }

    fun launchSetting(intent: Intent) {
        val ok = runCatching { context.startActivity(intent) }.isSuccess
        if (!ok) vm.showMessage("Cannot open that setting on this phone.")
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        WalkieCard {
            SectionLabel("STATUS")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChoice(
                    label = "Available",
                    selected = state.status != "busy",
                    color = WalkieGreen,
                    onClick = { vm.setStatus("available") },
                    modifier = Modifier.weight(1f),
                )
                StatusChoice(
                    label = "Busy",
                    selected = state.status == "busy",
                    color = WalkieGold,
                    onClick = { vm.setStatus("busy") },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Available lets friends talk to you. Busy tells friends you are busy, and calls do not come through.",
                color = WalkieMuted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
        }
        Spacer(Modifier.height(10.dp))
        WalkieCard {
            SectionLabel("LOCK SCREEN & BACKGROUND")
            SettingsToggleRow(
                title = "Listen while phone is locked",
                checked = state.listenInBackground,
                onCheckedChange = { vm.setListenInBackground(it) },
                onHelp = {
                    help = "Listen while phone is locked" to
                        "Keeps Walkie connected when the screen is off or another app is open. A Walkie notification stays in your status bar. Tap Stop listening in that notification to turn it off."
                },
            )
            HorizontalDivider(color = WalkieBorder.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 4.dp))
            Text(
                "Tap each row to allow it in your phone settings.",
                color = WalkieMuted,
                fontSize = 10.sp,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            SettingsPermissionRow(
                title = "Microphone",
                granted = micGranted,
                onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            )
            SettingsPermissionRow(
                title = "Notifications",
                granted = notificationsGranted,
                onClick = {
                    if (Build.VERSION.SDK_INT >= 33 && !notificationsGranted) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        launchSetting(
                            Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName),
                        )
                    }
                },
            )
            SettingsPermissionRow(
                title = "Unrestricted battery",
                granted = batteryGranted,
                onClick = {
                    val request = Intent(
                        AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + context.packageName),
                    )
                    val opened = runCatching { context.startActivity(request) }.isSuccess
                    if (!opened) {
                        launchSetting(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                },
            )
            SettingsPermissionRow(
                title = "Display over other apps",
                granted = overlayGranted,
                onClick = {
                    launchSetting(
                        Intent(
                            AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + context.packageName),
                        ),
                    )
                },
            )
        }
        Spacer(Modifier.height(10.dp))
        WalkieCard {
            SectionLabel("FLOATING BUTTON")
            SettingsToggleRow(
                title = "Floating button",
                checked = state.floatingButton,
                onCheckedChange = { vm.setFloatingButton(it) },
                onHelp = {
                    help = "Floating button" to
                        "Off = never show. On = a small button floats over other apps and on the lock screen. Tap it to pick a friend, then press and hold it to talk. Only friends can be picked."
                },
            )
            HorizontalDivider(color = WalkieBorder.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 4.dp))
            SettingsToggleRow(
                title = "Pop up the floating button on a talk",
                checked = state.floatingPopup,
                onCheckedChange = { vm.setFloatingPopup(it) },
                onHelp = {
                    help = "Pop up the floating button on a talk" to
                        "When someone talks to you one to one, the floating button appears on screen even if it was hidden, ready to talk back. The app itself does not open."
                },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "The floating button needs Display over other apps. The lock screen needs Microphone, Notifications, and Unrestricted battery.",
                color = WalkieMuted,
                fontSize = 10.sp,
                lineHeight = 15.sp,
            )
        }
    }

    val currentHelp = help
    if (currentHelp != null) {
        AlertDialog(
            onDismissRequest = { help = null },
            containerColor = WalkieSurfaceHigh,
            titleContentColor = WalkieText,
            textContentColor = WalkieMuted,
            title = { Text(currentHelp.first, fontSize = 18.sp, fontWeight = FontWeight.Bold) },
            text = { Text(currentHelp.second, fontSize = 13.sp, lineHeight = 19.sp) },
            confirmButton = {
                TextButton(onClick = { help = null }) {
                    Text("GOT IT", color = WalkieGreen, fontWeight = FontWeight.Bold)
                }
            },
        )
    }
}

@Composable
private fun StatusChoice(
    label: String,
    selected: Boolean,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() },
        shape = RoundedCornerShape(10.dp),
        color = if (selected) color.copy(alpha = 0.16f) else WalkieSurfaceHigh,
        border = BorderStroke(1.dp, if (selected) color else WalkieBorder),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                label,
                color = if (selected) color else WalkieMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onHelp: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = WalkieText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onHelp, modifier = Modifier.size(30.dp)) {
            Icon(Icons.Default.Info, contentDescription = "What does this do?", tint = WalkieMuted, modifier = Modifier.size(17.dp))
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsPermissionRow(
    title: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(vertical = 9.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = WalkieText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        Text(
            if (granted) "Granted" else "Not granted",
            color = if (granted) WalkieGreen else WalkieGold,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun GroupsScreen(state: UiState, vm: AppViewModel) {
    var editorOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Group?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${state.groups.size} group${if (state.groups.size == 1) "" else "s"}",
                color = WalkieMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    editing = null
                    editorOpen = true
                },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.defaultMinSize(minWidth = 0.dp, minHeight = 0.dp).height(34.dp),
            ) {
                Text("New group", color = WalkieGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text(
            "A group lets you talk to several friends at once. Give it a name, pick who joins, then tap Talk and hold PTT to talk to everyone online in the group.",
            color = WalkieMuted,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp),
        )
        if (state.groups.isEmpty()) {
            WalkieCard {
                Text(
                    "No groups yet. Tap New group, give it a name, and pick friends.",
                    color = WalkieMuted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            }
        } else {
            state.groups.forEach { group ->
                WalkieCard(Modifier.padding(bottom = 8.dp)) {
                    Text(
                        group.name,
                        color = WalkieText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (group.members.isEmpty()) {
                            "No friends added yet"
                        } else {
                            "${group.members.size} member${if (group.members.size == 1) "" else "s"}: " +
                                group.members.joinToString(", ") { "@${it.username}" }
                        },
                        color = WalkieMuted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (group.isOwner) {
                        Spacer(Modifier.height(4.dp))
                        Text("You own this group", color = WalkieMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    }
                    Spacer(Modifier.height(9.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { vm.selectGroup(group) },
                            modifier = Modifier.weight(1f).height(40.dp),
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, WalkieGreen.copy(alpha = 0.7f)),
                            contentPadding = PaddingValues(horizontal = 6.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = WalkieGreen),
                        ) {
                            Text("Talk", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        if (group.isOwner) {
                            OutlinedButton(
                                onClick = {
                                    editing = group
                                    editorOpen = true
                                },
                                modifier = Modifier.weight(1f).height(40.dp),
                                shape = RoundedCornerShape(9.dp),
                                border = BorderStroke(1.dp, WalkieBorder),
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = WalkieText),
                            ) {
                                Text("Edit", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = { vm.deleteGroup(group) },
                                modifier = Modifier.weight(1f).height(40.dp),
                                shape = RoundedCornerShape(9.dp),
                                border = BorderStroke(1.dp, WalkieRed.copy(alpha = 0.6f)),
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = WalkieRed),
                            ) {
                                Text("Delete", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
    if (editorOpen) {
        GroupEditorDialog(
            initial = editing,
            friends = state.friends,
            onDismiss = { editorOpen = false },
            onSave = { name, memberIds ->
                editorOpen = false
                val target = editing
                if (target == null) vm.createGroup(name, memberIds) else vm.updateGroup(target, name, memberIds)
            },
        )
    }
}

@Composable
private fun GroupEditorDialog(
    initial: Group?,
    friends: List<Peer>,
    onDismiss: () -> Unit,
    onSave: (String, List<String>) -> Unit,
) {
    var name by remember(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var picked by remember(initial?.id) { mutableStateOf(initial?.members?.map { it.id }?.toSet() ?: emptySet()) }
    val canSave = name.trim().isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = WalkieSurfaceHigh,
        titleContentColor = WalkieText,
        textContentColor = WalkieMuted,
        title = { Text(if (initial == null) "New group" else "Edit group", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                WalkieField(name, { name = it }, "Group name (e.g. Work Crew)")
                Spacer(Modifier.height(10.dp))
                SectionLabel("ADD WHO YOU WANT")
                if (friends.isEmpty()) {
                    Text(
                        "No friends yet. Add friends first, then create a group.",
                        color = WalkieMuted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                } else {
                    Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                        friends.forEach { friend ->
                            val checked = friend.id in picked
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { picked = if (checked) picked - friend.id else picked + friend.id }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { picked = if (it) picked + friend.id else picked - friend.id },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = WalkieGreen,
                                        checkmarkColor = Color(0xFF06110C),
                                        uncheckedColor = WalkieMuted,
                                    ),
                                )
                                Text(
                                    "@${friend.username}",
                                    color = WalkieText,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name.trim(), picked.toList()) },
                enabled = canSave,
            ) {
                Text(
                    if (initial == null) "CREATE" else "SAVE",
                    color = if (canSave) WalkieGreen else WalkieMuted,
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CANCEL", color = WalkieMuted) }
        },
    )
}

@Composable
private fun RoomsScreen(state: UiState, vm: AppViewModel) {
    var roomName by rememberSaveable { mutableStateOf("") }
    val myId = state.user?.id
    val current = state.room
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Text(
            "Open rooms are quick rooms for anyone who knows the room name. No invites needed. A room closes by itself when the last person leaves.",
            color = WalkieMuted,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp),
        )
        if (current != null) {
            WalkieCard(Modifier.padding(bottom = 10.dp)) {
                SectionLabel("YOU ARE IN")
                Text(
                    current.name,
                    color = WalkieText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val others = current.others(myId)
                Text(
                    if (others.isEmpty()) {
                        "No one else is here yet. Share the room name so others can join."
                    } else {
                        "${current.members.size} in the room: " + current.members.joinToString(", ") { "@${it.username}" }
                    },
                    color = WalkieMuted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(9.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.openCurrentRoom() },
                        modifier = Modifier.weight(1f).height(40.dp),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, WalkieGreen.copy(alpha = 0.7f)),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = WalkieGreen),
                    ) {
                        Text("Talk", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { vm.leaveRoom() },
                        modifier = Modifier.weight(1f).height(40.dp),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, WalkieRed.copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = WalkieRed),
                    ) {
                        Text("Leave", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        WalkieCard {
            SectionLabel("ENTER A ROOM")
            Text(
                "Type a room name and tap the button. If the room is open, you join it. If no one is in it, it starts for you.",
                color = WalkieMuted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(8.dp))
            WalkieField(
                roomName,
                { roomName = it },
                "Room name (e.g. Night Shift)",
                enabled = !state.roomBusy,
                imeAction = ImeAction.Done,
                onDone = { if (roomName.trim().length >= 2) vm.joinRoom(roomName) },
            )
            Spacer(Modifier.height(4.dp))
            Text("Room names are not case sensitive. Spaces count.", color = WalkieMuted, fontSize = 10.sp)
            Spacer(Modifier.height(10.dp))
            PrimaryButton(
                text = if (state.roomBusy) "PLEASE WAIT..." else "CREATE OR JOIN ROOM",
                onClick = { vm.joinRoom(roomName) },
                enabled = !state.roomBusy && roomName.trim().length >= 2,
            )
        }
    }
}

@Composable
private fun FriendsScreen(state: UiState, vm: AppViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Text(
            "${state.friends.size} friend${if (state.friends.size == 1) "" else "s"}",
            color = WalkieMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            modifier = Modifier.padding(start = 2.dp, bottom = 8.dp),
        )
        if (state.friends.isEmpty()) {
            WalkieCard {
                Text(
                    "No friends yet. Search for a user at the top of the main screen and tap the star to add them.",
                    color = WalkieMuted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            }
        } else {
            state.friends.forEach { peer ->
                UserActionCard(
                    peer = peer,
                    primaryLabel = "Remove",
                    primaryColor = WalkieText,
                    primaryBorder = WalkieBorder,
                    onPrimary = { vm.removeFriend(peer) },
                    secondaryLabel = "Block",
                    secondaryColor = WalkieRed,
                    onSecondary = { vm.blockUser(peer) },
                )
            }
        }
    }
}

@Composable
private fun BlockedScreen(state: UiState, vm: AppViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Text(
            "Blocked users cannot see you, find you in search, or talk to you.",
            color = WalkieMuted,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp),
        )
        if (state.blocks.isEmpty()) {
            WalkieCard {
                Text(
                    "No blocked users. To block someone, tap the red X in search results or on a recent chat. You can also open Friends and tap Block. Tap Unblock to unblock a user.",
                    color = WalkieMuted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            }
        } else {
            state.blocks.forEach { peer ->
                UserActionCard(
                    peer = peer,
                    primaryLabel = "Unblock",
                    primaryColor = WalkieGreen,
                    primaryBorder = WalkieGreen.copy(alpha = 0.6f),
                    onPrimary = { vm.unblockUser(peer) },
                    secondaryLabel = null,
                    secondaryColor = WalkieRed,
                    onSecondary = {},
                )
            }
        }
    }
}

@Composable
private fun UserActionCard(
    peer: Peer,
    primaryLabel: String,
    primaryColor: Color,
    primaryBorder: Color,
    onPrimary: () -> Unit,
    secondaryLabel: String?,
    secondaryColor: Color,
    onSecondary: () -> Unit,
) {
    WalkieCard(Modifier.padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            peer.online && peer.status == "busy" -> WalkieGold
                            peer.online -> WalkieGreen
                            else -> WalkieOffline
                        },
                    ),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "@${peer.username}",
                    color = if (peer.online) WalkieText else WalkieMuted,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(peer.name, color = WalkieMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val peerBusy = peer.online && peer.status == "busy"
            Text(
                when {
                    peerBusy -> "BUSY"
                    peer.online -> "ONLINE"
                    else -> "OFFLINE"
                },
                color = when {
                    peerBusy -> WalkieGold
                    peer.online -> WalkieGreen
                    else -> WalkieMuted
                },
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
            )
        }
        Spacer(Modifier.height(9.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onPrimary,
                modifier = Modifier.weight(1f).height(40.dp),
                shape = RoundedCornerShape(9.dp),
                border = BorderStroke(1.dp, primaryBorder),
                contentPadding = PaddingValues(horizontal = 6.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = primaryColor),
            ) {
                Text(primaryLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            if (secondaryLabel != null) {
                OutlinedButton(
                    onClick = onSecondary,
                    modifier = Modifier.weight(1f).height(40.dp),
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.dp, secondaryColor.copy(alpha = 0.6f)),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = secondaryColor),
                ) {
                    Text(secondaryLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

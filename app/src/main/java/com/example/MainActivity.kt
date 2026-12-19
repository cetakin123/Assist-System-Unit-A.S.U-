package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.core.AndeeRuntime
import com.example.core.configureAppCheck
import com.example.data.AuthUiState
import com.example.device.FloatingOrbService
import com.example.device.KeyInputSource
import com.example.ui.AndeeViewModel
import com.example.ui.screens.ActivityAndBrainScreen
import com.example.ui.screens.AgentHomeScreen
import com.example.ui.screens.FirstSetupAndAuthScreen
import com.example.ui.screens.LiveFaceScreen
import com.example.ui.screens.MemoryAndVaultScreen
import com.example.ui.screens.PersonaAndPermissionsScreen
import com.example.ui.theme.AndeeTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

const val ROUTE_LIVE_FACE = "live_face"

private enum class AndeeRoute(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    AGENT("agent", R.string.nav_agent, Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome, "tab_agent"),
    PERSONA("persona", R.string.nav_persona, Icons.Filled.Face, Icons.Outlined.Face, "tab_persona"),
    MEMORY("memory", R.string.nav_memory, Icons.Filled.Book, Icons.Outlined.Book, "tab_memory"),
    ACTIVITY("activity", R.string.nav_activity, Icons.Filled.History, Icons.Outlined.History, "tab_activity")
}

class MainActivity : ComponentActivity() {
    private val openLiveModeTrigger = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Required first: App Check initialization with launch Intent before any UI or ViewModel
        runCatching { configureAppCheck(this, intent) }
        if (intent?.getBooleanExtra(EXTRA_OPEN_LIVE_MODE, false) == true) {
            openLiveModeTrigger.value = true
        }

        enableEdgeToEdge()
        setContent {
            AndeeTheme(darkTheme = true) {
                AndeeRootApp(
                    openLiveModeTrigger = openLiveModeTrigger
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_LIVE_MODE, false)) {
            openLiveModeTrigger.value = true
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isChangingConfigurations) {
            runCatching {
                AndeeRuntime.setMainUiForeground(false)
                if (Firebase.auth.currentUser != null) {
                    if (AndeeRuntime.isLiveModeActive()) {
                        com.example.device.LiveMiniVisorService.ensureShownIfLiveActive(applicationContext)
                    } else {
                        FloatingOrbService.ensureAutoShownWhenAppHidden(applicationContext)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations && isFinishing) {
            runCatching {
                AndeeRuntime.setMainUiForeground(false)
                if (Firebase.auth.currentUser != null) {
                    if (AndeeRuntime.isLiveModeActive()) {
                        com.example.device.LiveMiniVisorService.ensureShownIfLiveActive(applicationContext)
                    } else {
                        FloatingOrbService.ensureAutoShownWhenAppHidden(applicationContext)
                    }
                }
            }
        }
        super.onDestroy()
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handled = runCatching {
            AndeeRuntime.ensureInitialized(applicationContext)
            AndeeRuntime.headsetAndButtonManager.handleKeyEvent(event, KeyInputSource.ACTIVITY)
        }.getOrDefault(false)
        if (handled) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        const val EXTRA_OPEN_LIVE_MODE = "extra_open_live_mode"
    }
}

@Composable
private fun AndeeRootApp(
    openLiveModeTrigger: MutableStateFlow<Boolean> = MutableStateFlow(false),
    viewModel: AndeeViewModel = viewModel()
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val permissionStatus by viewModel.permissionStatus.collectAsStateWithLifecycle()
    val firebaseConfigRevision by viewModel.firebaseConfigRevision.collectAsStateWithLifecycle()
    val pendingOpenLiveMode by openLiveModeTrigger.collectAsStateWithLifecycle()

    var firebaseUser by remember {
        mutableStateOf(runCatching { Firebase.auth.currentUser }.getOrNull())
    }

    DisposableEffect(firebaseConfigRevision) {
        firebaseUser = runCatching { Firebase.auth.currentUser }.getOrNull()
        val listener = FirebaseAuth.AuthStateListener { auth ->
            firebaseUser = auth.currentUser
            viewModel.refreshAuthUser()
        }
        runCatching { Firebase.auth.addAuthStateListener(listener) }
        onDispose {
            runCatching { Firebase.auth.removeAuthStateListener(listener) }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.attemptAutoSignIn(context)
    }

    val currentUid = (authState as? AuthUiState.SignedIn)?.uid ?: firebaseUser?.uid
    val signedInEmail = (authState as? AuthUiState.SignedIn)?.email ?: firebaseUser?.email

    LaunchedEffect(currentUid) {
        if (currentUid != null) {
            AndeeRuntime.startCloudSyncForUser(currentUid)
            if (settings.gpsAutoLocationEnabled && permissionStatus.locationGranted) {
                viewModel.syncGpsLocationNow()
            }
        } else {
            AndeeRuntime.stopCloudSync()
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    runCatching {
                        AndeeRuntime.setMainUiForeground(true)
                        viewModel.refreshPermissions()
                        viewModel.refreshBluetoothMicStatus()
                        viewModel.refreshSystemRingerProfile()
                        viewModel.autoCheckGitHubUpdateIfConfigured()
                        if (Firebase.auth.currentUser != null &&
                            settings.gpsAutoLocationEnabled &&
                            permissionStatus.locationGranted
                        ) {
                            viewModel.syncGpsLocationNow()
                        }
                    }
                    runCatching { FloatingOrbService.onMainActivityResumed(context) }
                }
                Lifecycle.Event.ON_STOP -> {
                    val isRotating = (context as? ComponentActivity)?.isChangingConfigurations == true
                    if (!isRotating) {
                        runCatching {
                            AndeeRuntime.setMainUiForeground(false)
                            if (Firebase.auth.currentUser != null && settings.firstSetupCompleted) {
                                FloatingOrbService.ensureAutoShownWhenAppHidden(context)
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        coroutineScope.launch {
            snackbarHostState.showSnackbar(
                if (granted) "Izin mikrofon aktif. Ketuk Orb atau pakai tombol headset untuk bicara!"
                else "Izin mikrofon ditolak. Aktifkan di Pengaturan Aplikasi."
            )
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        coroutineScope.launch {
            snackbarHostState.showSnackbar(
                if (granted) "Izin notifikasi diaktifkan."
                else "Izin notifikasi belum diberikan."
            )
        }
    }

    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        viewModel.refreshBluetoothMicStatus()
        coroutineScope.launch {
            snackbarHostState.showSnackbar(
                if (granted) "Izin Bluetooth aktif. Headset mic siap digunakan!"
                else "Izin Bluetooth ditolak. Mic perangkat tetap bisa dipakai."
            )
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        viewModel.refreshPermissions()
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            viewModel.syncGpsLocationNow()
        }
        coroutineScope.launch {
            snackbarHostState.showSnackbar(
                if (granted) "Izin lokasi GPS aktif. A.S.U menyinkronkan lokasimu otomatis."
                else "Izin lokasi GPS belum diberikan."
            )
        }
    }

    val requestMic: () -> Unit = {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    val requestNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.refreshPermissions()
        }
    }

    val requestBluetooth: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            viewModel.refreshPermissions()
            viewModel.refreshBluetoothMicStatus()
        }
    }

    val requestLocation: () -> Unit = {
        locationPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    val legacyGoogleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.handleLegacyGoogleSignInResult(result.resultCode, result.data)
    }

    val importGoogleServicesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importGoogleServicesJsonFromUri(uri) { result ->
                coroutineScope.launch {
                    val msg = result.getOrElse {
                        it.localizedMessage ?: "Gagal memuat google-services.json."
                    }
                    snackbarHostState.showSnackbar(msg)
                }
            }
        }
    }

    if (currentUid == null || !settings.firstSetupCompleted) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets(0, 0, 0, 0)
        ) { innerPadding ->
            FirstSetupAndAuthScreen(
                authState = authState,
                settings = settings,
                permissionStatus = permissionStatus,
                signedInEmail = signedInEmail,
                firebaseConfigRevision = firebaseConfigRevision,
                onGoogleSignInClick = {
                    viewModel.signInWithGoogle(context) { intent ->
                        legacyGoogleSignInLauncher.launch(intent)
                    }
                },
                onImportGoogleServicesClick = {
                    importGoogleServicesLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                },
                onRequestLocationPermission = requestLocation,
                onRequestMicPermission = requestMic,
                onOpenOverlaySettings = { viewModel.permissionsController.openOverlaySettings() },
                onOpenAccessibilitySetup = { viewModel.permissionsController.openAccessibilitySetupActivity() },
                onToggleBankingSafeMode = { viewModel.setBankingSafeModeEnabled(it) },
                onToggleGpsAutoSync = { viewModel.setGpsAutoLocationEnabled(it) },
                onFinishFirstSetup = { agentName, userCallName ->
                    viewModel.finishFirstSetup(agentName, userCallName)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
        return
    }

    key(currentUid) {
        val navController = rememberNavController()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = backStackEntry?.destination?.route ?: AndeeRoute.AGENT.route

        LaunchedEffect(pendingOpenLiveMode) {
            if (pendingOpenLiveMode) {
                openLiveModeTrigger.value = false
                navController.navigate(ROUTE_LIVE_FACE) {
                    launchSingleTop = true
                }
            }
        }

        val density = LocalDensity.current
        val isImeVisible = WindowInsets.ime.getBottom(density) > 0
        val isLiveFaceMode = currentRoute == ROUTE_LIVE_FACE

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = if (isLiveFaceMode) Color.Black else MaterialTheme.colorScheme.background,
            contentWindowInsets = if (isLiveFaceMode) WindowInsets(0, 0, 0, 0) else WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!isImeVisible && !isLiveFaceMode) {
                    NavigationBar {
                        AndeeRoute.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(dest.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(if (isLiveFaceMode) PaddingValues(0.dp) else innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                NavHost(
                    navController = navController,
                    startDestination = AndeeRoute.AGENT.route
                ) {
                    composable(AndeeRoute.AGENT.route) {
                        AgentHomeScreen(
                            viewModel = viewModel,
                            onRequestMicPermission = requestMic,
                            onNavigateToPermissions = {
                                navController.navigate(AndeeRoute.PERSONA.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            onNavigateToLiveFace = {
                                navController.navigate(ROUTE_LIVE_FACE) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                    composable(ROUTE_LIVE_FACE) {
                        LiveFaceScreen(
                            viewModel = viewModel,
                            onRequestMicPermission = requestMic,
                            onExit = { navController.popBackStack() },
                            onSwitchToOrbMode = {
                                viewModel.stopGeminiLiveSession()
                                if (viewModel.permissionsController.readCurrentStatus().overlayEnabled) {
                                    FloatingOrbService.start(context)
                                    navController.popBackStack()
                                    (context as? ComponentActivity)?.moveTaskToBack(true)
                                } else {
                                    viewModel.permissionsController.openOverlaySettings()
                                    navController.popBackStack()
                                }
                            }
                        )
                    }
                    composable(AndeeRoute.PERSONA.route) {
                        PersonaAndPermissionsScreen(
                            viewModel = viewModel,
                            onRequestMicPermission = requestMic,
                            onRequestNotificationPermission = requestNotifications,
                            onRequestBluetoothPermission = requestBluetooth,
                            onRequestLocationPermission = requestLocation
                        )
                    }
                    composable(AndeeRoute.MEMORY.route) {
                        MemoryAndVaultScreen(viewModel = viewModel)
                    }
                    composable(AndeeRoute.ACTIVITY.route) {
                        ActivityAndBrainScreen(viewModel = viewModel)
                    }
                }
            }
        }
    }
}


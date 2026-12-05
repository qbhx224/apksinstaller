package com.yg.apksinstaller.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import priv.kit.ui.PrivilegeUiConfig
import priv.kit.ui.PrivilegeUiStartupMode
import priv.kit.ui.m3.PrivilegeM3ViewModel
import priv.kit.ui.m3.PrivilegeM3Page
import priv.kit.external.shizuku.PrivilegeExternalShizuku

private val PRIVILEGE_UI_CONFIG = PrivilegeUiConfig(
    startupModes = listOf(
        PrivilegeUiStartupMode.ROOT,
        PrivilegeUiStartupMode.ADB,
        PrivilegeUiStartupMode.MANUAL_SHELL,
    ),
    externalStartProviders = listOf(PrivilegeExternalShizuku),
    manualShellScriptPath = "priv.sh",
)

class StartupViewModel(application: Application) : PrivilegeM3ViewModel(application, PRIVILEGE_UI_CONFIG)

private enum class Screen { Install, Privilege }

class MainActivity : ComponentActivity() {

    private val viewModel: InstallerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            ApksInstallerTheme {
                AppRoot(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val data = intent.data
        val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        (data ?: stream)?.let { viewModel.load(it) }
    }
}

@Composable
private fun AppRoot(viewModel: InstallerViewModel) {
    var screen by remember { mutableStateOf(Screen.Install) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connected by viewModel.serverConnected.collectAsStateWithLifecycle()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::load)
    }

    when (screen) {
        Screen.Install -> InstallerScreen(
            state = state,
            serverConnected = connected,
            onPick = { picker.launch(arrayOf("*/*")) },
            onInstall = viewModel::install,
            onOpenPrivilege = { screen = Screen.Privilege },
            onUpdateOptions = viewModel::updateOptions,
            onMessageShown = viewModel::clearMessage,
        )

        Screen.Privilege -> PrivilegeScreen(onBack = { screen = Screen.Install })
    }
}
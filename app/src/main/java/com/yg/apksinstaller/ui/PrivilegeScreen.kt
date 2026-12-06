package com.yg.apksinstaller.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import priv.kit.ui.m3.PrivilegeM3Page

@Composable
fun PrivilegeScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val viewModel: StartupViewModel = viewModel()
    PrivilegeM3Page(
        viewModel = viewModel,
        onBack = onBack,
    )
}

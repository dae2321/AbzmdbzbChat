package com.abzmdbzb.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.abzmdbzb.chat.AppController

@Composable
fun AutoRouteTab(controller: AppController) {
    LaunchedEffect(Unit) {
        controller.loadAutoRoute()
        if (controller.remoteModels.none { it.id.isNotBlank() && it.id != "auto" }) {
            controller.refreshGateway()
        }
    }
    AutoRouteEditor(
        controller.autoRouteInfo, controller.remoteModels, controller.autoRouteSaving, controller.autoRouteLoading,
        controller.autoRouteMessage, controller.autoRouteMessageOk, controller::clearAutoRouteMessage,
        controller::loadAutoRoute, controller::saveAutoRoute,
    )
}

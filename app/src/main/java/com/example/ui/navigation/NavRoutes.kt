package com.example.ui.navigation

object NavRoutes {
    const val ROUTE_DASHBOARD = "dashboard"
    const val ROUTE_SERVERS = "servers"
    const val ROUTE_STORAGE = "storage"
    const val ROUTE_CERTIFICATES = "certificates"
    const val ROUTE_SETTINGS = "settings"
    const val ROUTE_EDITOR = "editor"
    const val ARG_SERVER_ID = "serverId"

    fun editorRoute(serverId: String? = null): String {
        return if (serverId.isNullOrBlank()) ROUTE_EDITOR else "$ROUTE_EDITOR?$ARG_SERVER_ID=$serverId"
    }

    const val ROUTE_EDITOR_PATTERN = "$ROUTE_EDITOR?$ARG_SERVER_ID={$ARG_SERVER_ID}"
}

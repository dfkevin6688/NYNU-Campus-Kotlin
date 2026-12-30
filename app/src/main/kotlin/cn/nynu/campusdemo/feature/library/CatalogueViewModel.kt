package cn.nynu.campusdemo.feature.library

import android.app.Application
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.nynu.campusdemo.services

internal class CatalogueViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs by lazy { app.services() }
    private fun newController(access: CatalogueAccess): CatalogueController {
        val client = CatalogueClient(CatalogueHttp::request)
        return access.controller(viewModelScope, { prefs.getString("catalogue", null) },
            { data -> prefs.edit { putString("catalogue", data) } },
            { op, body -> CatalogueHttp.queryCancellable(client, op, body.toString()) })
    }
    private val member by lazy { newController(CatalogueAccess.Member) }
    private val guest by lazy { newController(CatalogueAccess.Guest) }
    fun controller(access: CatalogueAccess) = if (access == CatalogueAccess.Guest) guest else member
}

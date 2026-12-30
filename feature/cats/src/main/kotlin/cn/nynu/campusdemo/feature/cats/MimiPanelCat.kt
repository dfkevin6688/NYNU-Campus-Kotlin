package cn.nynu.campusdemo.feature.cats

data class MimiPanelCat(val id: String, val name: String, val status: String = "", val description: String = "",
    val photoKey: String = "", val aliases: String = "")

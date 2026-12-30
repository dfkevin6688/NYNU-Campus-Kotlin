package cn.nynu.campusdemo.feature.cats

data class MimiPanelReceipt(
    val catName: String, val kind: String, val message: String, val ticket: String = "",
    val at: Long = System.currentTimeMillis(), val catId: String = "", val photoId: String = "",
    val publicChanged: Boolean = true, // transient signal from confirmed server response, not display copy
    val effects: Set<MimiReceiptEffect> = emptySet(),
)

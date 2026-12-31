package cn.nynu.campusdemo.feature.laundry.scan

data class ScanProgram(
    val id: Long,
    val name: String,
    val minutes: String,
    val cents: Int,
)

data class LaundryScanState(
    val busy: Boolean = false,
    val message: String = "",
    val error: String = "",
    val scanned: Boolean = false,
    val qrCode: String = "",
    val deviceLabel: String = "",
    val originalDeviceName: String = "",
    val storeName: String = "",
    val available: Boolean = false,
    val reason: String = "",
    val deviceId: String = "",
    val storeId: String = "",
    val deviceTypeId: Int = 0,
    val moduleType: Int = -1,
    val serviceSubjectId: String = "",
    val temperatureEnabled: Boolean = false,
    val requiresSupplies: Boolean = false,
    val programs: List<ScanProgram> = emptyList(),
    val selected: Int = -1,
    val temperature: Int = 1,
    val orderId: String = "",
    val orderStatus: Int = -1,
    val orderTitle: String = "",
    val awaitingPay: Boolean = false,
    val awaitingStart: Boolean = false,
    val checkedPay: Boolean = false,
    /** 服务端换算出的洗衣剩余截止时间（毫秒时间戳，仅洗衣中 40 且 remainTime/now 有效时非 0）。 */
    val remainUntil: Long = 0L,
)

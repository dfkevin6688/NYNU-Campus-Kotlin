package cn.nynu.campusdemo.feature.laundry

/** Host creation already starts the session read. Only subsequent foreground returns refresh it. */
class LaundryResumeGate {
    private var seen = false
    fun onResume(refresh: () -> Unit) { if (seen) refresh() else seen = true }
}

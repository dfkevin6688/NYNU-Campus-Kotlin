package cn.nynu.campusdemo

/** Opens an externally validated http(s) link from the Ilife bridge. */
internal fun interface IlifeUrlOpener {
    fun open(url: String)
}

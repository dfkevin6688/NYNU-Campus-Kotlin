package cn.nynu.campusdemo.host

/** A callback belongs to the exact original service epoch, never merely the same feature. */
internal fun ownsServiceEpoch(opened: String, current: String?, exiting: Boolean): Boolean =
    !exiting && opened.isNotEmpty() && opened == current

package cn.nynu.campusdemo.core.network

/** Transport-neutral view of an HTTP status failure so failure classification has no Android dependency. */
interface HttpStatusFailure {
    val statusCode: Int
}

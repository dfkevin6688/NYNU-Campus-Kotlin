package cn.nynu.campusdemo.feature.cats

enum class MimiReceiptEffect {
    /** 公开相册/目击等缓存需要失效并重新读取。 */
    ArchiveMutation,
    /** 按 ticket 撤销对应的历史纠错回执。 */
    RevokeTicket,
    /** 写入或覆盖本机提交记录（照片投稿、介绍修改、信息纠错）。 */
    UpsertRecord,
}

package cn.nynu.campusdemo.feature.cats

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun PanelMore(isAdmin: Boolean, open: (MimiNativePanelTarget) -> Unit, onClearCache: (() -> Unit)?) {
    var clear by remember { mutableStateOf(false) }
    PanelForm {
        PanelButton("我的投稿", { open(MimiNativePanelTarget.Submissions) })
        PanelButton("设备码", { open(MimiNativePanelTarget.Device) }, secondary = true)
        PanelButton("关于与隐私", { open(MimiNativePanelTarget.About) }, secondary = true)
        if (onClearCache != null) PanelButton("清除咪咪缓存", { clear = true }, secondary = true)
        if (isAdmin) PanelButton("新增小猫", { open(MimiNativePanelTarget.AdminCat(null)) }, secondary = true)
    }
    if (clear) PanelConfirm("清除咪咪缓存？", "仅清理本机可重新下载的相册与目录缓存，不删除设备身份或服务器数据。",
        "清除缓存", onDismiss = { clear = false }, onConfirm = { clear = false; onClearCache?.invoke() })
}

@Composable
internal fun PanelAbout() {
    PanelForm {
        PanelHeading("资料来源")
        PanelHint("首批资料来自抖音用户「咪在南师的一天」。更正、删除或侵权反馈可从档案提交纠错。")
        PanelHeading("上传与公审")
        PanelHint("只上传自己拍摄或已获授权的猫照片，避开人脸、宿舍内部和其他个人信息。照片可能用于完善档案和训练识别模型；普通投稿通过公审后才公开展示。")
        PanelHeading("设备标识")
        PanelHint("浏览不需要登录校园账号。咪咪以独立设备码识别投稿和纠错，不上传校园账号密码。服务端对照片去除定位元数据并生成缩略图。")
    }
}

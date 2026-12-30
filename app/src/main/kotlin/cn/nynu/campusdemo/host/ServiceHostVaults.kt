package cn.nynu.campusdemo.host

import cn.nynu.campusdemo.*

import android.content.Context
import cn.nynu.campusdemo.feature.learning.LearningVault

/** Owns only the existing service host vaults; creation order and namespaces are unchanged. */
internal class ServiceHostVaults(context: Context) {
    val learning = LearningVault(context)
    val school = LearningVault(context, "school")
    val ilife = LearningVault(context, "ilife")
    val ujing = LearningVault(context, "ujing")

    fun clearSchoolPassword(): Boolean = school.forgetPassword()
}

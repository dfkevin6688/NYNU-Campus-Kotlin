package cn.nynu.campusdemo

import android.app.Activity
import android.content.Context
import android.content.Intent
import cn.nynu.campusdemo.feature.library.nativeLibraryLaunch
import cn.nynu.campusdemo.host.openCampusModule

/**
 * Single typed registry for campus service entry points.
 *
 * Legacy Intent extras (`module` string + `command`) and shortcuts keep working through
 * the same ids and names; new code should reference [ServiceKind]/[ServiceDescriptor]
 * instead of repeating string comparisons across host/page/routing files.
 */
internal enum class ServiceKind {
    POWER, LAUNDRY, WATER, CATS, LIBRARY, CATALOGUE, GUEST_CATALOGUE, HOT, CLIMATE, LEARNING, FEEDBACK, SETTINGS, QUIZ
}

/** Service-specific initialization performed by ServiceActivity after the account epoch is ready. */
internal enum class ServiceInit {
    NONE, POWER, MIMI, LIBRARY, UTILITY, HOT
}

internal data class ServiceDescriptor(
    val kind: ServiceKind,
    val id: String,
    val displayName: String,
    val surface: CampusServiceSurface,
    /** Only these commands are accepted; empty string is the default entry. */
    val allowedCommands: Set<String> = setOf(""),
    val guestAllowed: Boolean = false,
    val requiresAccount: Boolean = surface == CampusServiceSurface.FEATURE && !guestAllowed,
    val init: ServiceInit = ServiceInit.NONE,
) {
    fun allowsCommand(command: String): Boolean = command.isEmpty() || command in allowedCommands
}

internal data class ServiceLaunch(
    val descriptor: ServiceDescriptor,
    /** Module extra handed to the host Activity (library personal stays "library"). */
    val module: String,
    val command: String,
)

internal object ServiceRegistry {
    private const val LEARNING_COMMANDS = "sync,full,scope,login,manage,account"

    private val descriptors = listOf(
        ServiceDescriptor(ServiceKind.POWER, "power", "宿舍电量", CampusServiceSurface.FEATURE,
            init = ServiceInit.POWER),
        ServiceDescriptor(ServiceKind.LAUNDRY, "ujing", "U净洗衣机", CampusServiceSurface.FEATURE,
            init = ServiceInit.UTILITY),
        ServiceDescriptor(ServiceKind.WATER, "water", "喝水", CampusServiceSurface.FEATURE,
            init = ServiceInit.UTILITY),
        ServiceDescriptor(ServiceKind.CATS, "cats", "咪咪", CampusServiceSurface.FEATURE,
            guestAllowed = true, init = ServiceInit.MIMI),
        // "library" is the personal loan/renewal page reached with command "personal".
        ServiceDescriptor(ServiceKind.LIBRARY, "library", "图书馆", CampusServiceSurface.FEATURE,
            allowedCommands = setOf("personal"), init = ServiceInit.LIBRARY),
        // Public catalogue search is a tool; member and guest keep their own entries.
        ServiceDescriptor(ServiceKind.CATALOGUE, "catalogue", "图书馆", CampusServiceSurface.TOOL,
            init = ServiceInit.NONE),
        ServiceDescriptor(ServiceKind.GUEST_CATALOGUE, "guestCatalogue", "图书馆", CampusServiceSurface.TOOL,
            guestAllowed = true),
        ServiceDescriptor(ServiceKind.HOT, "hot", "今日热点", CampusServiceSurface.FEATURE,
            init = ServiceInit.HOT),
        ServiceDescriptor(ServiceKind.CLIMATE, "ac", "空调遥控", CampusServiceSurface.TOOL,
            guestAllowed = true),
        ServiceDescriptor(ServiceKind.LEARNING, "tasks", "学习通", CampusServiceSurface.LEARNING,
            allowedCommands = LEARNING_COMMANDS.split(",").toSet() + "",
            guestAllowed = true, init = ServiceInit.NONE),
        ServiceDescriptor(ServiceKind.FEEDBACK, "feedback", "意见反馈", CampusServiceSurface.TOOL,
            guestAllowed = true),
        ServiceDescriptor(ServiceKind.SETTINGS, "settings", "服务设置", CampusServiceSurface.TOOL,
            guestAllowed = true),
        ServiceDescriptor(ServiceKind.QUIZ, "quiz", "思政刷题", CampusServiceSurface.FEATURE,
            guestAllowed = true),
    )

    private val byId = descriptors.associateBy { it.id }
    private val byKind = descriptors.associateBy { it.kind }

    val all: List<ServiceDescriptor> get() = descriptors
    val displayNames: Map<String, String> get() = descriptors.associate { it.id to it.displayName }
    val toolIds: Set<String> get() = descriptors.filter { it.surface == CampusServiceSurface.TOOL }.map { it.id }.toSet()

    fun find(id: String): ServiceDescriptor? = byId[id]
    fun find(kind: ServiceKind): ServiceDescriptor = byKind.getValue(kind)
    fun require(id: String): ServiceDescriptor = byId[id] ?: error("unknown service: $id")
    fun displayName(id: String): String = byId[id]?.displayName ?: id
    fun surface(id: String): CampusServiceSurface? = byId[id]?.surface

    /**
     * Resolves a legacy (module, command) pair into a typed launch, including the historic
     * `library` alias: "" -> public catalogue tool, "personal" -> personal library page.
     */
    fun launchTarget(module: String, command: String = ""): ServiceLaunch? {
        if (module == "library") {
            val route = nativeLibraryLaunch(command) ?: return null
            val descriptor = byId[route.module] ?: return null
            if (!descriptor.allowsCommand(command)) return null
            return ServiceLaunch(descriptor, route.module, command)
        }
        val descriptor = byId[module] ?: return null
        if (!descriptor.allowsCommand(command)) return null
        return ServiceLaunch(descriptor, module, command)
    }
}

internal enum class CampusServiceSurface { FEATURE, LEARNING, TOOL }

/** Kept as thin compatibility views so existing callers/tests keep one source of truth. */
internal val serviceNames: Map<String, String> get() = ServiceRegistry.displayNames
internal val toolModules: Set<String> get() = ServiceRegistry.toolIds

internal fun campusServiceSurface(module: String): CampusServiceSurface? = ServiceRegistry.surface(module)

internal fun Context.openService(module: String, command: String = "") {
    val launch = ServiceRegistry.launchTarget(module, command) ?: return
    val target = launch.module
    if (openSimulatedService(target)) return
    val host = when (launch.descriptor.surface) {
        CampusServiceSurface.LEARNING -> LearningTaskActivity::class.java
        CampusServiceSurface.TOOL -> ToolsActivity::class.java
        CampusServiceSurface.FEATURE -> ServiceActivity::class.java
    }
    val intent = Intent(this, host).putExtra("module", target).putExtra("command", launch.command)
    val activity = this as? Activity
    if (activity != null) activity.openCampusModule(intent) else startActivity(intent)
}

internal fun Context.openService(kind: ServiceKind, command: String = "") = openService(ServiceRegistry.find(kind).id, command)

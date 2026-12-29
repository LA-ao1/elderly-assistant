package com.elderly.assistant.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.elderly.assistant.core.storage.SessionStore
import com.elderly.assistant.core.storage.UserRole
import com.elderly.assistant.elder.LauncherActivity

/**
 * Controls dynamic enabling/disabling of [LauncherActivity] (Ticket 003 / spec §1.3 #4, §3.1.1).
 */
interface LauncherComponentController {
    fun enableLauncher()
    fun disableLauncher()
    fun isLauncherEnabled(): Boolean

    fun applyRole(role: UserRole) {
        when (role) {
            UserRole.ELDER -> enableLauncher()
            UserRole.FAMILY, UserRole.UNSET -> disableLauncher()
        }
    }
}

class AndroidLauncherComponentManager(
    context: Context,
) : LauncherComponentController {

    private val appContext = context.applicationContext
    private val packageManager = appContext.packageManager
    private val launcherComponent = ComponentName(appContext, LauncherActivity::class.java)

    override fun enableLauncher() {
        packageManager.setComponentEnabledSetting(
            launcherComponent,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    override fun disableLauncher() {
        packageManager.setComponentEnabledSetting(
            launcherComponent,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    override fun isLauncherEnabled(): Boolean {
        val state = packageManager.getComponentEnabledSetting(launcherComponent)
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }
}

enum class RoleRouteDestination {
    ROLE_SELECTOR,
    ELDER_HOME,
    FAMILY_HOME,
}

/**
 * Pure role-routing & selection coordinator enforcing Ticket 003 invariants:
 * - ELDER -> persist role, generate/persist UUID v4, enable LauncherActivity
 * - FAMILY -> persist role, explicitly disable LauncherActivity
 * - UNSET -> explicitly keep LauncherActivity disabled
 */
class RoleSelectionCoordinator(
    private val sessionStore: SessionStore,
    private val launcherController: LauncherComponentController,
) {
    fun resolveStartupDestination(): RoleRouteDestination {
        val currentRole = sessionStore.role
        launcherController.applyRole(currentRole)
        return when (currentRole) {
            UserRole.ELDER -> {
                sessionStore.getOrCreateDeviceUuid()
                RoleRouteDestination.ELDER_HOME
            }
            UserRole.FAMILY -> RoleRouteDestination.FAMILY_HOME
            UserRole.UNSET -> RoleRouteDestination.ROLE_SELECTOR
        }
    }

    fun selectElderRole(): String {
        sessionStore.role = UserRole.ELDER
        val uuid = sessionStore.getOrCreateDeviceUuid()
        launcherController.enableLauncher()
        return uuid
    }

    fun selectFamilyRole() {
        sessionStore.role = UserRole.FAMILY
        launcherController.disableLauncher()
    }

    fun resetRole() {
        sessionStore.resetRole()
        launcherController.disableLauncher()
    }
}

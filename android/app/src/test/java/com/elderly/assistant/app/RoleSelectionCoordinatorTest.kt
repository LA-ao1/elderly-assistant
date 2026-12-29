package com.elderly.assistant.app

import com.elderly.assistant.core.storage.InMemorySessionStore
import com.elderly.assistant.core.storage.UserRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleSelectionCoordinatorTest {

    private class FakeLauncherController : LauncherComponentController {
        var enabled: Boolean = false
        var enableCalls: Int = 0
        var disableCalls: Int = 0

        override fun enableLauncher() {
            enabled = true
            enableCalls++
        }

        override fun disableLauncher() {
            enabled = false
            disableCalls++
        }

        override fun isLauncherEnabled(): Boolean = enabled
    }

    @Test
    fun `unset role keeps launcher disabled and routes to role selector`() {
        val store = InMemorySessionStore()
        val launcher = FakeLauncherController()
        val coordinator = RoleSelectionCoordinator(store, launcher)

        val destination = coordinator.resolveStartupDestination()

        assertEquals(RoleRouteDestination.ROLE_SELECTOR, destination)
        assertFalse(launcher.isLauncherEnabled())
        assertEquals(0, launcher.enableCalls)
        assertEquals(1, launcher.disableCalls)
    }

    @Test
    fun `selecting family role persists FAMILY and explicitly disables launcher`() {
        val store = InMemorySessionStore()
        val launcher = FakeLauncherController()
        val coordinator = RoleSelectionCoordinator(store, launcher)

        coordinator.selectFamilyRole()

        assertEquals(UserRole.FAMILY, store.role)
        assertFalse(launcher.isLauncherEnabled())
        assertEquals(0, launcher.enableCalls)
        assertEquals(1, launcher.disableCalls)
        assertEquals(RoleRouteDestination.FAMILY_HOME, coordinator.resolveStartupDestination())
        assertFalse(launcher.isLauncherEnabled())
    }

    @Test
    fun `selecting elder role persists ELDER, creates stable UUID v4, and enables launcher`() {
        val store = InMemorySessionStore()
        val launcher = FakeLauncherController()
        val coordinator = RoleSelectionCoordinator(store, launcher)

        val uuid = coordinator.selectElderRole()

        assertEquals(UserRole.ELDER, store.role)
        assertNotNull(uuid)
        assertTrue(uuid.length == 36)
        assertTrue(launcher.isLauncherEnabled())
        assertEquals(1, launcher.enableCalls)

        // Subsequent startup keeps same UUID and routes directly to Elder Home
        assertEquals(RoleRouteDestination.ELDER_HOME, coordinator.resolveStartupDestination())
        assertEquals(uuid, store.getOrCreateDeviceUuid())
        assertTrue(launcher.isLauncherEnabled())
    }

    @Test
    fun `resetting role disables launcher and preserves device uuid`() {
        val store = InMemorySessionStore()
        val launcher = FakeLauncherController()
        val coordinator = RoleSelectionCoordinator(store, launcher)

        val uuid = coordinator.selectElderRole()
        store.elderDeviceToken = "tok_elder_123"
        assertTrue(launcher.isLauncherEnabled())

        coordinator.resetRole()

        assertEquals(UserRole.UNSET, store.role)
        assertFalse(launcher.isLauncherEnabled())
        assertEquals(null, store.elderDeviceToken)
        assertEquals(uuid, store.getDeviceUuidOrNull())
    }
}

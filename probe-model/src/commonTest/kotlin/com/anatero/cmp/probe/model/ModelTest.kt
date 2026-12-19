package com.anatero.cmp.probe.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ModelTest {
    private fun node(i: Int, id: String? = null, role: String? = null, name: String? = null, text: String? = null) =
        UiNode(i, id, role, name, text, 0.0, 0.0, 10.0, 10.0)

    private val screen = listOf(
        node(0, "welcome_screen_sign_in_tab_button", "button", "Sign in"),
        node(1, "welcome_screen_email_text_field", "textbox", text = "ada@example.com"),
        node(2, null, null, "Welcome back. Use the email you signed up with."),
        node(3, "com.example:id/settings_screen_save_button", "button", "Save"),
        node(4, null, "button", "Sign in"),
    )

    @Test
    fun targetsPickByIdRoleNameTextAndIndex() {
        assertEquals(1, Target(id = "welcome_screen_email_text_field").pick(screen)?.index)
        assertEquals(3, Target(id = "settings_screen_save_button").pick(screen)?.index) // Android's package prefix
        assertEquals(0, Target(role = "button", name = "Sign in").pick(screen)?.index)
        assertEquals(4, Target(role = "button", name = "Sign in", index = 1).pick(screen)?.index)
        assertEquals(2, Target(text = "Welcome back").pick(screen)?.index)
        assertNull(Target(name = "Sign").pick(screen))
    }

    @Test
    fun aPlainStringIsATextTarget() = assertEquals(Target(text = "Save"), Target.from("Save"))

    @Test
    fun jsonRoundTrips() {
        val value = mapOf("a" to listOf(1L, 2.5, true, null, "x\"y\n"), "b" to mapOf("c" to "שלום"))
        assertEquals(value, parseJson(writeJson(value)))
        assertEquals("""{"n":3}""", writeJson(mapOf("n" to 3.0)))
    }

    @Test
    fun theNavigationMapRecordsActionsAndWhereTheyLead() {
        val map = NavigationMapRecorder()
        map.declare(listOf(Screen("SignIn", "/signin"), Screen("Home", "/", signIn = true)))
        map.seen("SignIn", screen)
        map.led("SignIn", "welcome_screen_sign_in_tab_button", "SignIn")
        @Suppress("UNCHECKED_CAST")
        val screens = map.toMap()["screens"] as List<Map<String, Any?>>
        assertEquals(listOf("SignIn", "Home"), screens.map { it["screen"] })
        @Suppress("UNCHECKED_CAST")
        val actions = screens[0]["actions"] as List<Map<String, Any?>>
        assertEquals(listOf("welcome_screen_sign_in_tab_button", "welcome_screen_email_text_field", "com.example:id/settings_screen_save_button"), actions.map { it["id"] })
        assertEquals(listOf("SignIn"), actions[0]["leadsTo"])
        assertEquals(false, screens[1]["visited"])
    }
}

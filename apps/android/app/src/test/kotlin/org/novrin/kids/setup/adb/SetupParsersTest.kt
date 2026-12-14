package org.novrin.kids.setup.adb

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SetupParsersTest {
    private val android10 = """
        User UserInfo{0:Owner:13} :
          Accounts: 2
            Account {name=kid.one@gmail.com, type=com.google}
            Account {name=+2348031234567, type=com.whatsapp}

          Active Sessions: 0

          RegisteredServicesCache: 3 services
            ServiceInfo: AuthenticatorDescription {type=com.google}, ComponentInfo{com.google.android.gms/...}, uid 10120
    """.trimIndent()

    private val android14TwoUsers = """
        User UserInfo{0:Owner:c13} :
          Accounts: 1
            Account {name=parent@example.com, type=com.google}

          AccountId, Action_type, timestamp, UID, TableName, Key
            Accounts History
            1,action_account_add,2024-05-01 10:00:00,1000,accounts,0
        User UserInfo{10:Work profile:1030} :
          Accounts: 1
            Account {name=work@corp.example, type=com.microsoft.workaccount}
            Account {name=parent@example.com, type=com.google}
    """.trimIndent()

    private val android16None = """
        User UserInfo{0:Owner:4c13} :
          Accounts: 0

          Active Sessions: 0
    """.trimIndent()

    private val xiaomiHyperOs = """
        User UserInfo{0:Owner:c13} :
          Accounts: 2
            Account {name=x@gmail.com, type=com.google}
            Account {name=1234567890, type=com.xiaomi}
        User UserInfo{999:XSpace:801010} :
          Accounts: 0
    """.trimIndent()

    @Test
    fun `reads accounts from the Android 10 format and ignores authenticator lines`() {
        assertEquals(
            listOf(AccountEntry("com.google", "kid.one@gmail.com"), AccountEntry("com.whatsapp", "+2348031234567")),
            SetupParsers.accounts(android10),
        )
    }

    @Test
    fun `reads accounts across users without duplicates and skips the history table`() {
        assertEquals(
            listOf(AccountEntry("com.google", "parent@example.com"), AccountEntry("com.microsoft.workaccount", "work@corp.example")),
            SetupParsers.accounts(android14TwoUsers),
        )
    }

    @Test
    fun `no accounts gives an empty list`() {
        assertTrue(SetupParsers.accounts(android16None).isEmpty())
    }

    @Test
    fun `reads the Xiaomi HyperOS format with a Mi account`() {
        assertEquals(
            listOf(AccountEntry("com.google", "x@gmail.com"), AccountEntry("com.xiaomi", "1234567890")),
            SetupParsers.accounts(xiaomiHyperOs),
        )
    }

    @Test
    fun `an account name is kept out of toString`() {
        assertFalse(AccountEntry("com.google", "x@gmail.com").toString().contains("x@gmail.com"))
    }

    @Test
    fun `counts users including Xiaomi Second space`() {
        val pm = "Users:\n\tUserInfo{0:Owner:c13} running\n\tUserInfo{999:XSpace:801010} running\n"
        assertEquals(2, SetupParsers.userCount(pm))
        assertEquals(1, SetupParsers.userCount("Users:\n\tUserInfo{0:Owner:c13} running\n"))
    }

    @Test
    fun `reads the device owner from dpm list-owners`() {
        assertEquals(
            "org.novrin.kids/.admin.NovrinAdminReceiver",
            SetupParsers.deviceOwner("1 owner:\nUser 0: admin=org.novrin.kids/.admin.NovrinAdminReceiver,DeviceOwner,Affiliated\n"),
        )
        assertNull(SetupParsers.deviceOwner("no owners\n"))
    }

    @Test
    fun `classifies dpm set-device-owner results`() {
        fun result(text: String, exit: Int = 255) = SetupParsers.deviceOwnerResult(text, exit)
        assertEquals(
            DeviceOwnerResult.Ok,
            result(
                "Success: Device owner set to package ComponentInfo{org.novrin.kids/org.novrin.kids.admin.NovrinAdminReceiver}\n" +
                    "Active admin set to component {org.novrin.kids/org.novrin.kids.admin.NovrinAdminReceiver}\n",
                0,
            ),
        )
        assertEquals(
            DeviceOwnerResult.AccountsPresent,
            result("java.lang.IllegalStateException: Not allowed to set the device owner because there are already several accounts on the device\n"),
        )
        assertEquals(
            DeviceOwnerResult.AccountsPresent,
            result("Exception occurred while executing 'set-device-owner':\njava.lang.IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device.\n\tat com.android.server..."),
        )
        assertEquals(
            DeviceOwnerResult.UsersPresent,
            result("java.lang.IllegalStateException: Not allowed to set the device owner because there are already several users on the device\n"),
        )
        assertEquals(
            DeviceOwnerResult.OwnerAlreadySet,
            result("java.lang.IllegalStateException: Trying to set the device owner (org.novrin.kids/.admin.NovrinAdminReceiver), but device owner (x) is already set.\n"),
        )
        assertEquals(
            DeviceOwnerResult.XiaomiSecuritySettingNeeded,
            result("java.lang.SecurityException: Neither user 2000 nor current process has android.permission.MANAGE_DEVICE_ADMINS.\n"),
        )
        assertEquals(
            DeviceOwnerResult.Failed("java.lang.IllegalArgumentException: Unknown admin: ComponentInfo{x/y}"),
            result("java.lang.IllegalArgumentException: Unknown admin: ComponentInfo{x/y}\n\tat com.android.server.devicepolicy\n"),
        )
    }

    @Test
    fun `only the fixed setup commands are allowed`() {
        assertTrue(SetupCommands.SET_DEVICE_OWNER in SetupCommands.ALLOWED)
        assertFalse("pm uninstall org.novrin.kids" in SetupCommands.ALLOWED)
        assertFalse("dumpsys account; reboot" in SetupCommands.ALLOWED)
    }

    @Test
    fun `usage access is allowed as one exact command and nothing like it`() {
        assertTrue("appops set org.novrin.kids GET_USAGE_STATS allow" in SetupCommands.ALLOWED)
        for (bad in listOf(
            "appops set org.novrin.kids GET_USAGE_STATS deny",
            "appops set com.other GET_USAGE_STATS allow",
            "appops set org.novrin.kids SYSTEM_ALERT_WINDOW allow",
            "appops set org.novrin.kids GET_USAGE_STATS allow; reboot",
            "appops set org.novrin.kids GET_USAGE_STATS allow ",
            "appops set --user 0 org.novrin.kids GET_USAGE_STATS allow",
        )) assertFalse(bad in SetupCommands.ALLOWED, bad)
        assertEquals(7, SetupCommands.ALLOWED.size)
    }
}

package org.novrin.kids.setup

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.setup.adb.AccountEntry
import org.novrin.kids.setup.adb.ConnectResult
import org.novrin.kids.setup.adb.DeviceOwnerResult
import org.novrin.kids.setup.adb.PairResult
import org.novrin.kids.setup.adb.SetupCommands
import org.novrin.kids.setup.adb.SetupShell
import org.novrin.kids.setup.adb.ShellResult
import org.novrin.kids.testing.MemoryStore
import org.novrin.kids.testing.UnreadableStore
import org.novrin.kids.ui.offerPhoneSetup

private val GOOGLE = AccountEntry("com.google", "mum@gmail.com")
private val WHATSAPP = AccountEntry("com.whatsapp", "WhatsApp")
private val MI = AccountEntry("com.xiaomi", "123456789")

/** A connection that answers the allowed commands with real adbd output, so the parsers run too. */
class FakeShell : SetupShell {
    var paired = false
    var accounts = mutableListOf<AccountEntry>()
    var users = 1
    var ownerResult: DeviceOwnerResult = DeviceOwnerResult.Ok
    var pairResult: PairResult = PairResult.Ok
    /** Commands fail as if the connection dropped mid-way. */
    var dropped = false
    /** What Android does when dpm succeeds: the app becomes Device Owner. */
    var onOwnerSet: () -> Unit = {}
    val calls = mutableListOf<String>()

    override suspend fun pair(code: String, port: Int?): PairResult {
        calls += "pair $code"
        if (pairResult == PairResult.Ok) paired = true
        return pairResult
    }

    override suspend fun connect(): ConnectResult { calls += "connect"; return if (paired) ConnectResult.Ok else ConnectResult.NotPaired }

    override suspend fun run(command: String): ShellResult {
        calls += command
        if (!paired) return ShellResult.NotConnected
        if (dropped) return ShellResult.Failed("connection reset")
        return when (command) {
            SetupCommands.DUMPSYS_ACCOUNT -> ShellResult.Output(
                "Accounts: ${accounts.size}\n" + accounts.joinToString("") { "    Account {name=${it.name}, type=${it.type}}\n" }, 0,
            )
            SetupCommands.LIST_USERS ->
                ShellResult.Output("Users:\n" + (0 until users).joinToString("") { "\tUserInfo{${it * 10}:User $it:c13} running\n" }, 0)
            SetupCommands.SET_DEVICE_OWNER -> when (val r = ownerResult) {
                DeviceOwnerResult.Ok -> ShellResult.Output("Success: Device owner set to package org.novrin.kids\n", 0).also { onOwnerSet() }
                DeviceOwnerResult.AccountsPresent -> ShellResult.Output(
                    "java.lang.IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device\n", 255,
                )
                DeviceOwnerResult.UsersPresent -> ShellResult.Output(
                    "java.lang.IllegalStateException: Not allowed to set the device owner because there are already several users on the device\n", 255,
                )
                DeviceOwnerResult.OwnerAlreadySet -> ShellResult.Output(
                    "java.lang.IllegalStateException: Trying to set the device owner, but device owner (other/.Admin) is already set.\n", 255,
                )
                DeviceOwnerResult.XiaomiSecuritySettingNeeded -> ShellResult.Output(
                    "java.lang.SecurityException: Neither user 2000 nor current process has android.permission.MANAGE_DEVICE_ADMINS.\n", 255,
                )
                is DeviceOwnerResult.Failed -> ShellResult.Output("${r.message}\n", 1)
            }
            SetupCommands.DISABLE_ADB_WIFI -> ShellResult.Output("", 0)
            else -> ShellResult.Refused
        }
    }

    override suspend fun forget() { calls += "forget" }
}

class FakeDevice(
    override var sdkInt: Int = 34,
    override var isXiaomi: Boolean = false,
    var developerOptions: Boolean = true,
) : SetupDevice {
    var owner = false
    var enrolled = false
    /** ACCESS_LOCAL_NETWORK granted; asked about only from [LOCAL_NETWORK_PERMISSION_SDK]. */
    var localNetwork = true
    var visible = mutableListOf<AccountEntry>()
    val calls = mutableListOf<String>()

    override fun developerOptionsOn() = developerOptions
    override fun isDeviceOwner() = owner
    override fun isEnrolled() = enrolled
    override fun localNetworkGranted() = localNetwork
    override fun visibleAccounts() = visible.toList()
    override fun onDeviceOwner() { calls += "onDeviceOwner"; owner = true }
    override fun turnOffDebugging() { calls += "turnOffDebugging" }
}

class SetupChecklistTest {
    private val device = FakeDevice()
    private val shell = FakeShell().apply { onOwnerSet = { device.owner = true } }
    private val notes = StoreSetupNotes(MemoryStore())
    private val checklist = SetupChecklist(shell, notes, device)

    private fun Checklist.status(id: StepId) = step(id)!!.status
    private fun Checklist.reason(id: StepId) = step(id)!!.reason

    @Test
    fun `steps come in order and each waits for the one it needs`() = runBlocking {
        device.developerOptions = false
        val c = checklist.refresh()
        assertEquals(
            listOf(StepId.ANDROID_VERSION, StepId.DEVELOPER_OPTIONS, StepId.WIRELESS_DEBUGGING, StepId.ACCOUNTS,
                StepId.ONE_USER, StepId.MAKE_MANAGER, StepId.SIGN_BACK_IN, StepId.LINK_PARENT),
            c.steps.map { it.id },
        )
        assertEquals(StepStatus.DONE, c.status(StepId.ANDROID_VERSION))
        assertEquals(StepStatus.TODO, c.status(StepId.DEVELOPER_OPTIONS))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.WIRELESS_DEBUGGING))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.ACCOUNTS))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.ONE_USER))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.MAKE_MANAGER))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.SIGN_BACK_IN))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.LINK_PARENT))
        assertFalse(c.managerEnabled)
        // Developer options off: the connection is not even tried.
        assertTrue(shell.calls.isEmpty())

        device.developerOptions = true
        val unpaired = checklist.refresh()
        assertEquals(StepStatus.TODO, unpaired.status(StepId.WIRELESS_DEBUGGING))
        assertEquals("Not paired yet", unpaired.reason(StepId.WIRELESS_DEBUGGING))
        assertEquals(StepStatus.BLOCKED, unpaired.status(StepId.ACCOUNTS))
    }

    @Test
    fun `Android 10 points to the laptop setup and never touches the connection`() = runBlocking {
        device.sdkInt = 29
        val c = checklist.refresh()
        assertEquals(StepStatus.BLOCKED, c.status(StepId.ANDROID_VERSION))
        assertEquals("This phone has Android 10 or older. Use the laptop setup instead.", c.reason(StepId.ANDROID_VERSION))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.MAKE_MANAGER))
        assertTrue(shell.calls.isEmpty())
    }

    @Test
    fun `pairing reports the result and then lists the accounts`() = runBlocking {
        shell.pairResult = PairResult.WrongCode
        val wrong = checklist.pair("123456")
        assertEquals(StepMessage(StepId.WIRELESS_DEBUGGING, "That code did not work. Check the 6 numbers and try again.", false), wrong.message)
        assertEquals(StepStatus.TODO, wrong.status(StepId.WIRELESS_DEBUGGING))

        shell.pairResult = PairResult.Ok
        shell.accounts += listOf(GOOGLE, WHATSAPP)
        val ok = checklist.pair(" 123456 ")
        assertTrue("pair 123456" in shell.calls)
        assertEquals(StepStatus.DONE, ok.status(StepId.WIRELESS_DEBUGGING))
        assertEquals(StepStatus.TODO, ok.status(StepId.ACCOUNTS))
        assertEquals("2 accounts left", ok.reason(StepId.ACCOUNTS))
        assertEquals(listOf(GOOGLE, WHATSAPP), ok.accounts)
        assertEquals(StepStatus.DONE, ok.status(StepId.ONE_USER))
    }

    @Test
    fun `the first account list is saved and later lists do not replace it`() = runBlocking {
        assertNull(notes.savedAccounts)
        shell.paired = true
        shell.accounts += listOf(GOOGLE, WHATSAPP)
        checklist.refresh()
        assertEquals(listOf(GOOGLE, WHATSAPP), notes.savedAccounts)

        shell.accounts.remove(GOOGLE)
        val one = checklist.refresh()
        assertEquals("1 account left", one.reason(StepId.ACCOUNTS))
        shell.accounts.clear()
        val none = checklist.refresh()
        assertEquals(StepStatus.DONE, none.status(StepId.ACCOUNTS))
        assertEquals(listOf(GOOGLE, WHATSAPP), notes.savedAccounts)
    }

    @Test
    fun `the manager button waits until no account is left`() = runBlocking {
        shell.paired = true
        shell.accounts += GOOGLE
        val c = checklist.refresh()
        // Everything else is done: only the account holds it back.
        assertEquals(StepStatus.DONE, c.status(StepId.DEVELOPER_OPTIONS))
        assertEquals(StepStatus.DONE, c.status(StepId.WIRELESS_DEBUGGING))
        assertEquals(StepStatus.DONE, c.status(StepId.ONE_USER))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.MAKE_MANAGER))
        assertFalse(c.managerEnabled)

        val pressed = checklist.makeManager()
        assertFalse(SetupCommands.SET_DEVICE_OWNER in shell.calls)
        assertEquals(StepMessage(StepId.MAKE_MANAGER, "Finish the steps above first.", false), pressed.message)

        shell.accounts.clear()
        assertTrue(checklist.refresh().managerEnabled)
    }

    @Test
    fun `the manager button waits for a single user`() = runBlocking {
        shell.paired = true
        shell.users = 2
        val c = checklist.refresh()
        assertEquals("2 users on this phone", c.reason(StepId.ONE_USER))
        assertFalse(c.managerEnabled)
    }

    @Test
    fun `success forgets the connection, starts setup mode and opens the last two steps`() = runBlocking {
        shell.paired = true
        shell.accounts += listOf(GOOGLE, WHATSAPP)
        checklist.refresh()
        shell.accounts.clear()

        val done = checklist.makeManager()
        // Wireless debugging goes off while the connection still works, then the key is forgotten.
        assertEquals(
            listOf(SetupCommands.SET_DEVICE_OWNER, SetupCommands.ALLOW_USAGE_ACCESS, SetupCommands.DISABLE_ADB_WIFI, "forget"),
            shell.calls.dropWhile { it != SetupCommands.SET_DEVICE_OWNER },
        )
        assertEquals(listOf("onDeviceOwner"), device.calls)
        assertEquals(StepMessage(StepId.MAKE_MANAGER, ownerMessage(DeviceOwnerResult.Ok), true), done.message)
        assertEquals(StepStatus.DONE, done.status(StepId.MAKE_MANAGER))
        assertEquals(StepStatus.TODO, done.status(StepId.SIGN_BACK_IN))
        assertEquals(StepStatus.TODO, done.status(StepId.LINK_PARENT))
        assertEquals(listOf(RestoreRow(GOOGLE, false), RestoreRow(WHATSAPP, false)), done.restore)
    }

    @Test
    fun `a refused attempt keeps the connection`() = runBlocking {
        shell.paired = true
        shell.ownerResult = DeviceOwnerResult.AccountsPresent
        val c = checklist.makeManager()
        assertTrue(SetupCommands.SET_DEVICE_OWNER in shell.calls)
        assertFalse("forget" in shell.calls)
        assertTrue(device.calls.isEmpty())
        assertEquals(ownerMessage(DeviceOwnerResult.AccountsPresent), c.message?.text)
        assertFalse(c.message!!.ok)
    }

    @Test
    fun `each refusal has its own plain fix`() {
        val all = listOf(
            DeviceOwnerResult.Ok, DeviceOwnerResult.AccountsPresent, DeviceOwnerResult.UsersPresent,
            DeviceOwnerResult.OwnerAlreadySet, DeviceOwnerResult.XiaomiSecuritySettingNeeded, DeviceOwnerResult.Failed("boom"),
        ).map(::ownerMessage)
        assertEquals(all.size, all.toSet().size)
        assertTrue(ownerMessage(DeviceOwnerResult.AccountsPresent).contains("Sign out of every account"))
        assertTrue(ownerMessage(DeviceOwnerResult.UsersPresent).contains("another user"))
        assertTrue(ownerMessage(DeviceOwnerResult.XiaomiSecuritySettingNeeded).contains("USB debugging (Security settings)"))
        assertTrue(ownerMessage(DeviceOwnerResult.Failed("boom")).contains("boom"))
        assertTrue(ownerMessage(DeviceOwnerResult.Failed("boom")).contains("laptop setup"))
    }

    @Test
    fun `Xiaomi step comes first and must be ticked before signing out`() = runBlocking {
        device.isXiaomi = true
        shell.paired = true
        shell.accounts += MI
        val c = checklist.refresh()
        assertEquals(listOf(StepId.ANDROID_VERSION, StepId.XIAOMI, StepId.DEVELOPER_OPTIONS), c.steps.take(3).map { it.id })
        assertEquals(StepStatus.TODO, c.status(StepId.XIAOMI))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.ACCOUNTS))
        assertEquals("Do the Xiaomi step first, while your Mi account is signed in", c.reason(StepId.ACCOUNTS))

        shell.accounts.clear()
        // Even with no account left, an unticked Xiaomi step holds the manager button back.
        assertFalse(checklist.refresh().managerEnabled)
        val ticked = checklist.setXiaomiDone(true)
        assertEquals(StepStatus.DONE, ticked.status(StepId.XIAOMI))
        assertTrue(ticked.managerEnabled)
    }

    @Test
    fun `a Xiaomi refusal unticks the Xiaomi step`() = runBlocking {
        device.isXiaomi = true
        shell.paired = true
        checklist.setXiaomiDone(true)
        shell.ownerResult = DeviceOwnerResult.XiaomiSecuritySettingNeeded
        val c = checklist.makeManager()
        assertFalse(notes.xiaomiDone)
        assertEquals(StepStatus.TODO, c.status(StepId.XIAOMI))
        assertFalse("forget" in shell.calls)
    }

    @Test
    fun `accounts are ticked as they come back and the list is forgotten when all are back`() = runBlocking {
        shell.paired = true
        shell.accounts += listOf(GOOGLE, WHATSAPP)
        checklist.refresh()
        shell.accounts.clear()
        checklist.makeManager()

        device.visible += GOOGLE
        val half = checklist.refresh()
        assertEquals(listOf(RestoreRow(GOOGLE, true), RestoreRow(WHATSAPP, false)), half.restore)
        assertEquals("1 to go", half.reason(StepId.SIGN_BACK_IN))
        assertEquals(listOf(GOOGLE, WHATSAPP), notes.savedAccounts)

        device.visible += WHATSAPP
        val all = checklist.refresh()
        assertEquals(StepStatus.DONE, all.status(StepId.SIGN_BACK_IN))
        assertEquals(listOf(RestoreRow(GOOGLE, true), RestoreRow(WHATSAPP, true)), all.restore)
        assertNull(notes.savedAccounts)
        assertEquals("Nothing left to sign back in", checklist.refresh().reason(StepId.SIGN_BACK_IN))
    }

    @Test
    fun `finishing early forgets the saved list`() = runBlocking {
        notes.savedAccounts = listOf(GOOGLE)
        notes.xiaomiDone = true
        device.owner = true
        val c = checklist.finishRestore()
        assertNull(notes.savedAccounts)
        assertFalse(notes.xiaomiDone)
        assertEquals(StepStatus.DONE, c.status(StepId.SIGN_BACK_IN))
    }

    @Test
    fun `linking is offered once Novrin is the manager and done once enrolled`() = runBlocking {
        device.owner = true
        assertEquals(StepStatus.TODO, checklist.refresh().status(StepId.LINK_PARENT))
        device.enrolled = true
        assertEquals(StepStatus.DONE, checklist.refresh().status(StepId.LINK_PARENT))
        // Already the manager: the connection is not used.
        assertTrue(shell.calls.isEmpty())
    }

    @Test
    fun `account types get plain names`() {
        assertEquals("Google", accountLabel("com.google"))
        assertEquals("WhatsApp", accountLabel("com.whatsapp"))
        assertEquals("WhatsApp", accountLabel("com.whatsapp.w4b"))
        assertEquals("Mi account", accountLabel("com.xiaomi"))
        assertEquals("Facebook", accountLabel("com.facebook.auth.login"))
        assertEquals("org.telegram.messenger", accountLabel("org.telegram.messenger"))
    }

    @Test
    fun `Xiaomi, Redmi and POCO count as Xiaomi`() {
        assertTrue(isXiaomiFamily("Xiaomi", "Redmi"))
        assertTrue(isXiaomiFamily("Xiaomi", "POCO"))
        assertTrue(isXiaomiFamily("unknown", "poco"))
        assertFalse(isXiaomiFamily("INFINIX MOBILITY LIMITED", "Infinix"))
    }

    @Test
    fun `saved notes survive a round trip and an unreadable store is treated as empty`() {
        val store = MemoryStore()
        StoreSetupNotes(store).savedAccounts = listOf(GOOGLE, AccountEntry("com.x", "a\"b,c\nd"))
        assertEquals(listOf(GOOGLE, AccountEntry("com.x", "a\"b,c\nd")), StoreSetupNotes(store).savedAccounts)
        assertEquals(emptyList<AccountEntry>(), StoreSetupNotes(MemoryStore()).apply { savedAccounts = emptyList() }.savedAccounts)

        val broken = StoreSetupNotes(UnreadableStore())
        broken.savedAccounts = listOf(GOOGLE)
        assertNull(broken.savedAccounts)
        assertFalse(broken.xiaomiDone)
    }

    @Test
    fun `the setup card shows until Novrin is the manager, then only while accounts wait`() {
        assertTrue(offerPhoneSetup(deviceOwner = false, released = false, accountsWaiting = false))
        assertFalse(offerPhoneSetup(deviceOwner = true, released = false, accountsWaiting = false))
        assertTrue(offerPhoneSetup(deviceOwner = true, released = false, accountsWaiting = true))
        assertFalse(offerPhoneSetup(deviceOwner = false, released = true, accountsWaiting = false))
    }

    @Test
    fun `each dpm answer from the phone reaches the grown-up as its own message`() = runBlocking {
        for (r in listOf(DeviceOwnerResult.AccountsPresent, DeviceOwnerResult.UsersPresent, DeviceOwnerResult.OwnerAlreadySet,
            DeviceOwnerResult.XiaomiSecuritySettingNeeded)) {
            shell.paired = true
            shell.ownerResult = r
            assertEquals(ownerMessage(r), checklist.makeManager().message?.text)
        }
        shell.ownerResult = DeviceOwnerResult.Failed("java.lang.RuntimeException: odd")
        assertEquals(ownerMessage(DeviceOwnerResult.Failed("java.lang.RuntimeException: odd")), checklist.makeManager().message?.text)
        assertFalse("forget" in shell.calls)
    }

    @Test
    fun `a dropped connection blocks the later steps instead of crashing`() = runBlocking {
        shell.paired = true
        shell.dropped = true
        val c = checklist.refresh()
        assertEquals(StepStatus.BLOCKED, c.status(StepId.ACCOUNTS))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.ONE_USER))
        assertFalse(c.managerEnabled)
        assertNull(notes.savedAccounts)
    }

    @Test
    fun `Novrin still becomes the manager when switching Wireless debugging off fails`() = runBlocking {
        val forgetting = FakeShell().apply { paired = true; onOwnerSet = { device.owner = true } }
        val checklist = SetupChecklist(object : SetupShell by forgetting {
            override suspend fun run(command: String): ShellResult =
                if (command == SetupCommands.DISABLE_ADB_WIFI) throw java.io.IOException("adbd went away") else forgetting.run(command)
        }, notes, device)
        val done = checklist.makeManager()
        assertTrue(done.message!!.ok)
        assertTrue("forget" in forgetting.calls)
        // The connection could not confirm it, so the restriction turns debugging off; setup mode lifts it again.
        assertEquals(listOf("turnOffDebugging", "onDeviceOwner"), device.calls)
    }

    /** A connection whose `dpm set-device-owner` makes Novrin Device Owner and then reports [after]. */
    private fun ownerThen(after: suspend () -> ShellResult) = object : SetupShell by shell {
        override suspend fun run(command: String): ShellResult =
            if (command == SetupCommands.SET_DEVICE_OWNER) { shell.calls += command; device.owner = true; after() } else shell.run(command)
    }

    @Test
    fun `dpm succeeding with an unreadable answer still finishes the setup`() = runBlocking {
        val answers = listOf<suspend () -> ShellResult>(
            { ShellResult.Output("something new\n", 1) },
            { ShellResult.Failed("SocketTimeoutException") },
            { throw org.novrin.kids.setup.adb.SetupShellException(ShellResult.NotConnected) },
        )
        for (answer in answers) {
            shell.calls.clear(); device.calls.clear(); device.owner = false
            shell.paired = true
            val done = SetupChecklist(ownerThen(answer), notes, device).makeManager()
            assertTrue(SetupCommands.DISABLE_ADB_WIFI in shell.calls)
            assertTrue("forget" in shell.calls)
            assertEquals(listOf("onDeviceOwner"), device.calls)
            assertEquals(StepMessage(StepId.MAKE_MANAGER, ownerMessage(DeviceOwnerResult.Ok), true), done.message)
            assertFalse(notes.cleanupPending)
        }
    }

    @Test
    fun `a Success answer without Device Owner is not called done`() = runBlocking {
        shell.paired = true
        shell.onOwnerSet = {} // a fake adbd claims success; Android did nothing
        val c = checklist.makeManager()
        assertFalse(c.message!!.ok)
        assertFalse("forget" in shell.calls)
        assertTrue(device.calls.isEmpty())
        assertFalse(notes.cleanupPending)
    }

    @Test
    fun `a setup cut short after dpm is finished at the next refresh, once`() = runBlocking {
        notes.cleanupPending = true
        device.owner = true
        shell.paired = true
        checklist.refresh()
        assertEquals(listOf("connect", SetupCommands.ALLOW_USAGE_ACCESS, SetupCommands.DISABLE_ADB_WIFI, "forget"), shell.calls)
        assertEquals(listOf("onDeviceOwner"), device.calls)
        assertFalse(notes.cleanupPending)
        checklist.refresh()
        assertFalse(checklist.finishSetup())
        assertEquals(listOf("onDeviceOwner"), device.calls)
        assertEquals(1, shell.calls.count { it == "forget" })
    }

    @Test
    fun `a setup cut short with the connection gone turns debugging off through the restriction`() = runBlocking {
        notes.cleanupPending = true
        device.owner = true
        assertTrue(checklist.finishSetup())
        assertEquals(listOf("connect", "forget"), shell.calls)
        assertEquals(listOf("turnOffDebugging", "onDeviceOwner"), device.calls)
        assertFalse(notes.cleanupPending)
    }

    @Test
    fun `nothing is finished without the marker or before Device Owner`() = runBlocking {
        notes.cleanupPending = true
        assertFalse(checklist.finishSetup())
        assertTrue(notes.cleanupPending)
        assertTrue(device.calls.isEmpty())
    }

    @Test
    fun `pairing is refused once Novrin is Device Owner`() = runBlocking {
        device.owner = true
        val c = checklist.pair("123456")
        assertFalse("pair 123456" in shell.calls)
        assertFalse(c.message!!.ok)
        assertFalse(shell.paired)
    }

    @Test
    fun `Android 17 without the local network permission says how to allow it and never looks for the phone`() = runBlocking {
        device.sdkInt = LOCAL_NETWORK_PERMISSION_SDK
        device.localNetwork = false
        val c = checklist.refresh()
        assertEquals(StepStatus.TODO, c.status(StepId.WIRELESS_DEBUGGING))
        assertEquals(ALLOW_LOCAL_NETWORK, c.reason(StepId.WIRELESS_DEBUGGING))
        assertEquals(StepStatus.BLOCKED, c.status(StepId.ACCOUNTS))

        val paired = checklist.pair("123456")
        assertEquals(StepMessage(StepId.WIRELESS_DEBUGGING, ALLOW_LOCAL_NETWORK, ok = false), paired.message)
        assertFalse(shell.paired)
        // Neither pairing nor connecting (both start with discovery) was tried.
        assertEquals(emptyList<String>(), shell.calls)
    }

    @Test
    fun `with the local network permission, or before Android 17, pairing works as before`() = runBlocking {
        for ((sdk, granted) in listOf(LOCAL_NETWORK_PERMISSION_SDK to true, LOCAL_NETWORK_PERMISSION_SDK - 1 to false)) {
            val phone = FakeShell()
            val list = SetupChecklist(phone, StoreSetupNotes(MemoryStore()), FakeDevice(sdkInt = sdk).apply { localNetwork = granted })
            assertEquals("Not paired yet", list.refresh().reason(StepId.WIRELESS_DEBUGGING), "API $sdk, granted $granted")
            val ok = list.pair("123456")
            assertEquals(StepMessage(StepId.WIRELESS_DEBUGGING, "Paired.", ok = true), ok.message, "API $sdk, granted $granted")
            assertEquals(StepStatus.DONE, ok.status(StepId.WIRELESS_DEBUGGING))
            assertTrue("pair 123456" in phone.calls)
        }
    }

    @Test
    fun `the cleanup marker survives clear and is stored`() {
        val store = MemoryStore()
        StoreSetupNotes(store).apply { cleanupPending = true; savedAccounts = listOf(GOOGLE); clear() }
        assertTrue(StoreSetupNotes(store).cleanupPending)
        assertNull(StoreSetupNotes(store).savedAccounts)
    }
}

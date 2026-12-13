package org.novrin.kids.setup

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.setup.adb.AccountEntry
import org.novrin.kids.setup.adb.ConnectResult
import org.novrin.kids.setup.adb.OwnerResult
import org.novrin.kids.setup.adb.PairResult
import org.novrin.kids.setup.adb.SetupShell
import org.novrin.kids.testing.MemoryStore
import org.novrin.kids.testing.UnreadableStore
import org.novrin.kids.ui.offerPhoneSetup

private val GOOGLE = AccountEntry("com.google", "mum@gmail.com")
private val WHATSAPP = AccountEntry("com.whatsapp", "WhatsApp")
private val MI = AccountEntry("com.xiaomi", "123456789")

class FakeShell : SetupShell {
    var paired = false
    var accounts = mutableListOf<AccountEntry>()
    var users = 1
    var ownerResult: OwnerResult = OwnerResult.Ok
    var pairResult: PairResult = PairResult.Ok
    val calls = mutableListOf<String>()

    override suspend fun pair(code: String, port: Int?): PairResult {
        calls += "pair $code"
        if (pairResult == PairResult.Ok) paired = true
        return pairResult
    }

    override suspend fun connect(): ConnectResult { calls += "connect"; return if (paired) ConnectResult.Ok else ConnectResult.NotPaired }
    override suspend fun listAccounts(): List<AccountEntry>? = if (paired) accounts.toList() else null
    override suspend fun userCount(): Int? = if (paired) users else null
    override suspend fun deviceOwner(): String? = null
    override suspend fun setDeviceOwner(): OwnerResult { calls += "setDeviceOwner"; return ownerResult }
    override fun forget() { calls += "forget" }
}

class FakeDevice(
    override var sdkInt: Int = 34,
    override var isXiaomi: Boolean = false,
    var developerOptions: Boolean = true,
) : SetupDevice {
    var owner = false
    var enrolled = false
    var visible = mutableListOf<AccountEntry>()
    val calls = mutableListOf<String>()

    override fun developerOptionsOn() = developerOptions
    override fun isDeviceOwner() = owner
    override fun isEnrolled() = enrolled
    override fun visibleAccounts() = visible.toList()
    override fun onDeviceOwner() { calls += "onDeviceOwner"; owner = true }
}

class SetupChecklistTest {
    private val shell = FakeShell()
    private val device = FakeDevice()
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
        assertFalse("setDeviceOwner" in shell.calls)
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
        assertEquals(listOf("setDeviceOwner", "forget"), shell.calls.filter { it != "connect" }.takeLast(2))
        assertEquals(listOf("onDeviceOwner"), device.calls)
        assertEquals(StepMessage(StepId.MAKE_MANAGER, ownerMessage(OwnerResult.Ok), true), done.message)
        assertEquals(StepStatus.DONE, done.status(StepId.MAKE_MANAGER))
        assertEquals(StepStatus.TODO, done.status(StepId.SIGN_BACK_IN))
        assertEquals(StepStatus.TODO, done.status(StepId.LINK_PARENT))
        assertEquals(listOf(RestoreRow(GOOGLE, false), RestoreRow(WHATSAPP, false)), done.restore)
    }

    @Test
    fun `a refused attempt keeps the connection`() = runBlocking {
        shell.paired = true
        shell.ownerResult = OwnerResult.AccountsPresent
        val c = checklist.makeManager()
        assertTrue("setDeviceOwner" in shell.calls)
        assertFalse("forget" in shell.calls)
        assertTrue(device.calls.isEmpty())
        assertEquals(ownerMessage(OwnerResult.AccountsPresent), c.message?.text)
        assertFalse(c.message!!.ok)
    }

    @Test
    fun `each refusal has its own plain fix`() {
        val all = listOf(
            OwnerResult.Ok, OwnerResult.AccountsPresent, OwnerResult.UsersPresent,
            OwnerResult.XiaomiSecuritySettingNeeded, OwnerResult.Failed("boom"),
        ).map(::ownerMessage)
        assertEquals(all.size, all.toSet().size)
        assertTrue(ownerMessage(OwnerResult.AccountsPresent).contains("Sign out of every account"))
        assertTrue(ownerMessage(OwnerResult.UsersPresent).contains("another user"))
        assertTrue(ownerMessage(OwnerResult.XiaomiSecuritySettingNeeded).contains("USB debugging (Security settings)"))
        assertTrue(ownerMessage(OwnerResult.Failed("boom")).contains("boom"))
        assertTrue(ownerMessage(OwnerResult.Failed("boom")).contains("laptop setup"))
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
        shell.ownerResult = OwnerResult.XiaomiSecuritySettingNeeded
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
}

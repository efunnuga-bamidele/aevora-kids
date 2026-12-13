package org.novrin.kids.setup.adb
data class AccountEntry(val type: String, val name: String)
sealed interface PairResult { object Ok: PairResult; object WrongCode: PairResult; object NotFound: PairResult; data class Failed(val msg: String): PairResult }
sealed interface ConnectResult { object Ok: ConnectResult; object NotPaired: ConnectResult; object NotFound: ConnectResult; data class Failed(val msg: String): ConnectResult }
sealed interface OwnerResult { object Ok: OwnerResult; object AccountsPresent: OwnerResult; object UsersPresent: OwnerResult; object XiaomiSecuritySettingNeeded: OwnerResult; data class Failed(val msg: String): OwnerResult }
interface SetupShell {
  suspend fun pair(code: String, port: Int? = null): PairResult
  suspend fun connect(): ConnectResult
  suspend fun listAccounts(): List<AccountEntry>?   // null = not connected
  suspend fun userCount(): Int?
  suspend fun deviceOwner(): String?
  suspend fun setDeviceOwner(): OwnerResult
  fun forget()
}

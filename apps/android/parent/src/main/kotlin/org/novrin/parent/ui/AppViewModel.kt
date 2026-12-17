package org.novrin.parent.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.novrin.parent.OldWebView
import org.novrin.parent.Tab
import org.novrin.parent.auth.SignIn
import org.novrin.parent.data.EnrolCode
import org.novrin.parent.data.HomeData
import org.novrin.parent.data.SignedOutException
import java.io.IOException

/** The app's state: signed in or not, the sign-in form, the selected tab, Home's data, the Devices tab and an open device page. */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    data class SignInState(val email: String? = null, val busy: Boolean = false, val error: String? = null)
    data class HomeState(val data: HomeData? = null, val loading: Boolean = false, val error: String? = null)

    private val deps = AppDeps.get(app)
    private val supabase = deps.supabase
    private val cache = deps.cache
    private val home = deps.home
    private val signIn = deps.signIn

    /** The Devices tab. */
    val devices = DevicesListState(deps.devices, viewModelScope, ::forgetEverything, onCreated = { openDevice(it.deviceId, it) })
    /** The Children tab. */
    val children = ChildrenState(deps.children, viewModelScope, ::forgetEverything)
    /** The Requests tab. */
    val requests = RequestsState(deps.requests, viewModelScope, ::forgetEverything)
    private val _device = MutableStateFlow<DeviceScreenState?>(null)
    /** The device page on top of the tabs, or null. */
    val device: StateFlow<DeviceScreenState?> = _device.asStateFlow()
    private val _schedule = MutableStateFlow<ScheduleScreenState?>(null)
    /** The Schedule and apps page on top of the tabs, or null. */
    val schedule: StateFlow<ScheduleScreenState?> = _schedule.asStateFlow()
    private val _controls = MutableStateFlow<ControlsScreenState?>(null)
    /** The Phone controls page on top of the tabs, or null. */
    val controls: StateFlow<ControlsScreenState?> = _controls.asStateFlow()
    private val _data = MutableStateFlow<DataScreenState?>(null)
    /** The Data limits page on top of the tabs, or null. */
    val data: StateFlow<DataScreenState?> = _data.asStateFlow()
    private val _morePage = MutableStateFlow<MorePage?>(null)
    /** Settings or Curriculum on top of the tabs, or null. */
    val morePage: StateFlow<MorePage?> = _morePage.asStateFlow()

    private val _signedIn = MutableStateFlow<Boolean?>(null)
    val signedIn: StateFlow<Boolean?> = _signedIn.asStateFlow()
    private val _signInState = MutableStateFlow(SignInState())
    val signInState: StateFlow<SignInState> = _signInState.asStateFlow()
    private val _home = MutableStateFlow(HomeState())
    val homeState: StateFlow<HomeState> = _home.asStateFlow()
    private val _tab = MutableStateFlow(Tab.HOME)
    val tab: StateFlow<Tab> = _tab.asStateFlow()

    init {
        viewModelScope.launch {
            val has = withContext(Dispatchers.IO) {
                OldWebView.clearOnce(getApplication<Application>().dataDir, getApplication<Application>().noBackupFilesDir)
                supabase.session() != null
            }
            _signedIn.value = has
            if (has) refreshHome()
        }
    }

    /** The tab "Add a device" was opened from (a child's page on Children); back returns there. */
    private var addReturnTo: Tab? = null

    fun select(tab: Tab) {
        addReturnTo = null
        _device.value = null
        _schedule.value = null
        _controls.value = null
        _data.value = null
        _morePage.value = null
        _tab.value = tab
    }

    /**
     * Opens a device's page; [code] is the set-up code just made by Add a device, shown there at once. [step] is a waiting
     * device's "Get a new code" or "Cancel" tapped in a list, done once the page has loaded.
     */
    fun openDevice(id: String, code: EnrolCode? = null, step: PendingStep? = null) {
        _device.value = DeviceScreenState(
            id, deps.devices, viewModelScope, ::forgetEverything, initialCode = code,
            onLeft = { closeDevice(); devices.refresh(); children.refreshPage() },
            firstStep = step,
        )
    }

    /** "Add a device" from a child's page: the Devices tab with its add dialog open and [childId] chosen. */
    fun addDeviceFor(childId: String) {
        val from = _tab.value
        select(Tab.DEVICES)
        addReturnTo = addDeviceReturnTab(from)
        devices.openAdd(childId)
    }

    /** Cancel (or back) on the add dialog: back to the page it was opened from. */
    fun closeAdd() {
        devices.closeAdd()
        if (!devices.state.value.addOpen) returnFromAdd()
    }

    fun closeDevice() {
        _device.value = null
        returnFromAdd()
    }

    private fun returnFromAdd() {
        _tab.value = backFromAddDevice(_tab.value, addReturnTo)
        addReturnTo = null
    }

    /** Opens Schedule and apps, on [childId] if given (else the first child). */
    fun openSchedule(childId: String? = null) {
        _schedule.value = ScheduleScreenState(deps.schedule, viewModelScope, ::forgetEverything, initialChildId = childId)
    }

    fun closeSchedule() {
        _schedule.value = null
    }

    /** Opens Phone controls, on [childId] if given (else the first child). */
    fun openControls(childId: String? = null) {
        _controls.value = ControlsScreenState(deps.schedule, viewModelScope, ::forgetEverything, initialChildId = childId)
    }

    fun closeControls() {
        _controls.value = null
    }

    /** Opens Data limits, on [childId] if given (else the first child). */
    fun openData(childId: String? = null) {
        _data.value = DataScreenState(deps.data, viewModelScope, ::forgetEverything, initialChildId = childId)
    }

    fun closeData() {
        _data.value = null
    }

    fun openSettings() { _morePage.value = MorePage.Settings(SettingsState(deps.settings, viewModelScope, ::forgetEverything)) }

    fun openCurriculum() { _morePage.value = MorePage.Curriculum(CurriculumState(deps.curriculum, viewModelScope, ::forgetEverything)) }

    fun closeMorePage() { _morePage.value = null }

    fun sendCode(email: String) = signInStep { signIn.sendCode(email) }

    fun verify(code: String) {
        val email = _signInState.value.email ?: return
        signInStep { signIn.verify(email, code) }
    }

    fun changeEmail() {
        _signInState.value = SignInState()
    }

    private fun signInStep(call: () -> SignIn.Result) {
        if (_signInState.value.busy) return
        _signInState.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    call()
                } catch (_: Exception) {
                    SignIn.Result.Error("Something went wrong. Please try again.")
                }
            }
            when (val r = result) {
                is SignIn.Result.Sent -> _signInState.value = SignInState(email = r.email)
                is SignIn.Result.Error -> _signInState.update { it.copy(busy = false, error = r.message) }
                SignIn.Result.SignedIn -> {
                    _signInState.value = SignInState()
                    _tab.value = Tab.HOME
                    _signedIn.value = true
                    refreshHome()
                }
            }
        }
    }

    fun refreshHome() {
        if (_home.value.loading) return
        _home.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val data = withContext(Dispatchers.IO) { home.load() }
                _home.value = HomeState(data = data)
            } catch (_: SignedOutException) {
                forgetEverything()
            } catch (_: IOException) {
                _home.update { it.copy(loading = false, error = SignIn.OFFLINE) }
            } catch (e: Exception) {
                _home.update { it.copy(loading = false, error = "Something went wrong loading your family. Pull down to try again.") }
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                supabase.signOut()
                cache.clear()
            }
            forgetEverything()
        }
    }

    private suspend fun forgetEverything() {
        withContext(Dispatchers.IO) { cache.clear() }
        _home.value = HomeState()
        _device.value = null
        _schedule.value = null
        _controls.value = null
        _data.value = null
        _morePage.value = null
        devices.reset()
        children.reset()
        requests.reset()
        _signInState.value = SignInState()
        _tab.value = Tab.HOME
        _signedIn.value = false
    }
}

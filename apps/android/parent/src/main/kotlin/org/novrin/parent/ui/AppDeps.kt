package org.novrin.parent.ui

import android.app.Application
import okhttp3.OkHttpClient
import org.novrin.parent.BuildConfig
import org.novrin.parent.auth.EncryptedFileSessionStore
import org.novrin.parent.auth.KeystoreCipher
import org.novrin.parent.auth.SignIn
import org.novrin.parent.data.ChildrenRepository
import org.novrin.parent.data.DataRepository
import org.novrin.parent.data.CurriculumRepository
import org.novrin.parent.data.DevicesRepository
import org.novrin.parent.data.HomeRepository
import org.novrin.parent.data.JsonCache
import org.novrin.parent.data.RequestsRepository
import org.novrin.parent.data.ScheduleRepository
import org.novrin.parent.data.SettingsRepository
import org.novrin.parent.data.Supabase
import java.io.File
import java.util.concurrent.TimeUnit

/** The app's one connection, session and cache, shared by every screen. Held by [AppViewModel]. */
class AppDeps(app: Application) {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    val supabase = Supabase(
        BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_KEY, http,
        EncryptedFileSessionStore(File(app.noBackupFilesDir, "session.bin"), KeystoreCipher()),
    )
    val cache = JsonCache(File(app.noBackupFilesDir, "cache"))
    val signIn = SignIn(supabase)
    val home = HomeRepository(supabase, cache)
    val devices = DevicesRepository(supabase, cache)
    val schedule = ScheduleRepository(supabase, devices)
    val data = DataRepository(supabase, schedule)
    val children = ChildrenRepository(supabase, cache)
    val requests = RequestsRepository(supabase, devices)
    val settings = SettingsRepository(supabase, devices)
    val curriculum = CurriculumRepository(supabase)
}

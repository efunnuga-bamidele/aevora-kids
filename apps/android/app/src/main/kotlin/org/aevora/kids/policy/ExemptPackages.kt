package org.aevora.kids.policy

/** What the phone reports about the apps LOCK and BEDTIME must leave running. */
interface PackageSource {
    val self: String

    /** The default phone app, which also places emergency calls. */
    fun defaultDialer(): String?

    fun defaultSms(): String?

    /** Apps that handle AlarmClock.ACTION_SET_ALARM or AlarmClock.ACTION_SHOW_ALARMS. */
    fun alarmApps(): Set<String>

    /** Apps that open ContactsContract.Contacts.CONTENT_URI. */
    fun contactsApps(): Set<String>
}

/** Builds the set of packages LOCK and BEDTIME never suspend: this app, calls, SMS, the alarm clock and contacts. */
object ExemptPackages {
    /**
     * Clock, contacts and system apps on the family's phones (Infinix XOS, Xiaomi HyperOS) that the intent
     * lookups may miss. TODO(verify on device): confirm each name on the Infinix Note 8 and Redmi 13C.
     */
    val OEM_ALLOWLIST: Set<String> = setOf(
        "com.android.deskclock",
        "com.google.android.deskclock",
        "com.android.contacts",
        "com.miui.securitycenter",
        "com.transsion.deskclock",
    )

    fun build(source: PackageSource): Set<String> =
        setOfNotNull(source.self, source.defaultDialer(), source.defaultSms()) +
            source.alarmApps() +
            source.contactsApps() +
            OEM_ALLOWLIST
}

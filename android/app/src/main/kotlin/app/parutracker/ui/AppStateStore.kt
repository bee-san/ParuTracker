package app.parutracker.ui

import android.annotation.SuppressLint
import android.content.Context
import app.parutracker.core.model.MainSection
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@SuppressLint("ApplySharedPref", "UseKtx")
class AppStateStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val preferences = context.getSharedPreferences(
        "parutracker_app_state",
        Context.MODE_PRIVATE,
    )

    fun onboardingComplete(): Boolean =
        preferences.getBoolean(KEY_ONBOARDING_COMPLETE, false)

    fun setOnboardingComplete(complete: Boolean) {
        check(
            preferences.edit()
                .putBoolean(KEY_ONBOARDING_COMPLETE, complete)
                .commit(),
        ) { "Unable to persist onboarding state" }
    }

    fun mainSection(): MainSection =
        preferences.getString(KEY_MAIN_SECTION, null)
            ?.let { route -> MainSection.entries.firstOrNull { it.route == route } }
            ?: MainSection.MAP

    fun setMainSection(section: MainSection) {
        check(
            preferences.edit()
                .putString(KEY_MAIN_SECTION, section.route)
                .commit(),
        ) { "Unable to persist selected section" }
    }

    private companion object {
        const val KEY_ONBOARDING_COMPLETE = "onboarding_complete"
        const val KEY_MAIN_SECTION = "main_section"
    }
}

package app.parutracker.data.auth

import dagger.Binds
import dagger.Module
import dagger.multibindings.Multibinds
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class AuthModule {
    @Binds
    abstract fun bindTokenStore(implementation: KeystoreScopedTokenStore): ScopedTokenStore

    @Binds
    abstract fun bindSessionStore(implementation: PreferencesActiveSessionStore): ActiveSessionStore

    @Binds
    abstract fun bindSessionStatusStore(
        implementation: PreferencesScopedSessionStatusStore,
    ): ScopedSessionStatusStore

    @Multibinds
    abstract fun sessionScopeLifecycleHooks(): Set<SessionScopeLifecycleHook>
}

package com.danieldk.splatevpn.di

import com.google.gson.Gson
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.WeakHashMap
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/** Process-wide shared OkHttpClient / Gson singletons so all clients share one Dispatcher and ConnectionPool. */
object SharedNetworkPools {
    private val retiredDispatchers = WeakHashMap<Dispatcher, Unit>()
    private var sharedClient: OkHttpClient? = null

    val baseOkHttpClient: OkHttpClient
        @Synchronized get() {
            val current = sharedClient
            if (current != null && !current.dispatcher.executorService.isShutdown) return current
            if (current != null) retiredDispatchers[current.dispatcher] = Unit
            return (current?.newBuilder() ?: OkHttpClient.Builder().addInterceptor { chain ->
                com.danieldk.splatevpn.data.AppPerformance.stats.request()
                chain.proceed(chain.request())
            })
                .dispatcher(Dispatcher()).build().also { sharedClient = it }
        }

    // Long-lived clients keep the old dispatcher even after the singleton has recovered.
    // Only repair dispatchers owned by this pool. A private probe may be shutting down on purpose.
    internal fun activeClient(client: OkHttpClient): OkHttpClient {
        if (!client.dispatcher.executorService.isShutdown) return client
        return synchronized(this) {
            if (client.dispatcher !== sharedClient?.dispatcher && client.dispatcher !in retiredDispatchers) client
            else client.newBuilder().dispatcher(baseOkHttpClient.dispatcher).build()
        }
    }

    val gson: Gson by lazy { Gson() }
    val applicationScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
}

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideBaseOkHttpClient(): OkHttpClient = SharedNetworkPools.baseOkHttpClient

    @Provides
    @Singleton
    fun provideGson(): Gson = SharedNetworkPools.gson

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = SharedNetworkPools.applicationScope
}

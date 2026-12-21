package com.danieldk.splatevpn.di

import android.content.Context
import androidx.room.Room
import com.danieldk.splatevpn.data.AppDatabase
import com.danieldk.splatevpn.data.ServerDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "splatevpn.db"
        )
        .addMigrations(
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_12_13,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_11_12,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_10_11,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_9_10,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_8_9,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_7_8,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_6_7,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_1_2,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_2_3,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_3_4,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_4_5,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_5_6,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_3_5,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_2_5,
            com.danieldk.splatevpn.data.DatabaseMigrations.MIGRATION_1_5
        )
        .build()
    }

    @Provides
    fun provideServerDao(database: AppDatabase): ServerDao {
        return database.serverDao()
    }

    @Provides
    fun provideSubscriptionDao(database: AppDatabase): com.danieldk.splatevpn.data.SubscriptionDao {
        return database.subscriptionDao()
    }
}

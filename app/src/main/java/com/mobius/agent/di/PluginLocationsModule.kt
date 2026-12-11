package com.mobius.agent.di

import com.mobius.agent.plugin.PluginLocations
import com.mobius.agent.plugin.PluginRegistry
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** 插件目录定位：草稿区靠它找 `_drafts/`，已装插件靠它找 `{id}/` */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginLocationsModule {

    @Binds
    @Singleton
    abstract fun bindPluginLocations(registry: PluginRegistry): PluginLocations
}

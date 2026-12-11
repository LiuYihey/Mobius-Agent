package com.mobius.agent.plugin

import java.io.File

/**
 * 插件目录的定位
 *
 * 草稿区（`_drafts/`）和已装插件目录（`{id}/`）都从这里来。
 * 抽成接口是为了让草稿区能脱离 Android 跑单测。
 */
interface PluginLocations {
    /** 插件根目录 */
    fun pluginsDir(): File

    /** 某个已装插件的目录 */
    fun dirOf(pluginId: String): File
}

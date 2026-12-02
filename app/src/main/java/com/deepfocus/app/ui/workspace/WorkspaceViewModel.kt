package com.deepfocus.app.ui.workspace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deepfocus.app.ai.WakePlan
import com.deepfocus.app.ai.WakeSchedule
import com.deepfocus.app.data.local.entity.EventEntity
import com.deepfocus.app.data.local.dao.EventDao
import com.deepfocus.app.plugin.PluginHostApi
import com.deepfocus.app.plugin.PluginInstaller
import com.deepfocus.app.plugin.PluginManifest
import com.deepfocus.app.plugin.PluginRegistry
import com.deepfocus.app.plugin.PluginSummaryResolver
import com.deepfocus.app.plugin.WorkspaceEntry
import com.deepfocus.app.ui.plugin.PluginPageHolder
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 正在看的那一页插件
 */
data class OpenedPlugin(
    val id: String,
    val title: String,
    val html: String,
    val manifest: PluginManifest
)

/**
 * 工作区状态
 */
data class WorkspaceUiState(
    val entries: List<WorkspaceEntry> = emptyList(),
    val manageMode: Boolean = false,
    val opened: OpenedPlugin? = null,
    val reminders: List<EventEntity> = emptyList(),
    /** agent 自己用 set_wakeup 定的 timer（随机心跳不显示） */
    val agentTimer: WakePlan? = null,
    val loading: Boolean = true,
    val errorMessage: String? = null
)

/**
 * 工作区 ViewModel
 *
 * 工作区只做三件事：把入口画出来、点进去、管理态删除。
 * 造和改都去聊天页 —— 这里没有编辑入口。
 */
@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    private val registry: PluginRegistry,
    private val installer: PluginInstaller,
    private val hostApi: PluginHostApi,
    private val summaryResolver: PluginSummaryResolver,
    private val eventDao: EventDao,
    private val wakeSchedule: WakeSchedule
) : ViewModel() {

    /** 插件页 WebView 复用的槽：关掉页面不销毁，再点开立刻是原样 */
    val pageHolder = PluginPageHolder()

    private val _state = MutableStateFlow(WorkspaceUiState())
    val state: StateFlow<WorkspaceUiState> = _state.asStateFlow()

    init {
        // 首启释放预装件（只释放一次，删了不会自己回来）
        viewModelScope.launch {
            runCatching { registry.ensurePreinstalledReleased() }
        }

        viewModelScope.launch {
            registry.observeEntries().collect { entries ->
                _state.update { it.copy(entries = entries, loading = false) }
            }
        }

        viewModelScope.launch {
            eventDao.observeAll().collect { events ->
                _state.update { it.copy(reminders = events) }
            }
        }

        // 只展示它自己用 set_wakeup 定的 timer；
        // 随机心跳和每晚固定的起床 timer 属于内部节奏，不对外展示。
        viewModelScope.launch {
            wakeSchedule.plan.collect { plan ->
                _state.update {
                    it.copy(agentTimer = plan?.takeIf { p -> p.requestedBy == "agent" })
                }
            }
        }
    }

    /** 管理态开关 */
    fun toggleManage() {
        _state.update {
            it.copy(manageMode = !it.manageMode, opened = null, errorMessage = null)
        }
    }

    /** 打开一个插件页 */
    fun open(entry: WorkspaceEntry) {
        if (_state.value.manageMode) return
        viewModelScope.launch {
            val manifest = registry.manifestOf(entry.pluginId)
            val html = entry.pageEntry?.let { registry.pageHtml(entry.pluginId, it) }
            if (manifest == null || html == null) {
                _state.update { it.copy(errorMessage = "这个插件的页面读不出来") }
                return@launch
            }
            _state.update {
                it.copy(
                    opened = OpenedPlugin(
                        id = entry.pluginId,
                        title = manifest.name,
                        html = html,
                        manifest = manifest
                    )
                )
            }
        }
    }

    /** 关掉插件页 */
    fun closeOpened() {
        _state.update { it.copy(opened = null) }
    }

    /** 删除（唯一的管理动作；同时负责清能力、工具与提醒） */
    fun delete(entry: WorkspaceEntry) {
        viewModelScope.launch {
            when (val result = installer.delete(entry.pluginId)) {
                is PluginInstaller.Result.Err ->
                    _state.update { it.copy(errorMessage = result.message) }

                is PluginInstaller.Result.Ok -> Unit
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    /** 给页面用的宿主接口（桥在渲染层直接调用） */
    fun pluginHostApi(): PluginHostApi = hostApi

    /**
     * 插件页推上来的入口摘要
     *
     * 页面刚写完数据，它最清楚入口该显示什么 —— 直接落缓存，不走 WebView 反查。
     */
    fun pushSummary(pluginId: String, text: String) {
        summaryResolver.push(pluginId, text)
    }

    override fun onCleared() {
        pageHolder.clear()
        super.onCleared()
    }
}

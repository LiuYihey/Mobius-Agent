package com.mobius.agent.ui.workspace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.data.local.entity.AgentTimerEntity
import com.mobius.agent.data.local.entity.EventEntity
import com.mobius.agent.data.local.dao.EventDao
import com.mobius.agent.plugin.PluginDeletionConfirmer
import com.mobius.agent.plugin.PluginDeletionRequest
import com.mobius.agent.plugin.PluginHostApi
import com.mobius.agent.plugin.PluginInstaller
import com.mobius.agent.plugin.PluginManifest
import com.mobius.agent.plugin.PluginRegistry
import com.mobius.agent.plugin.PluginSummaryResolver
import com.mobius.agent.plugin.WorkspaceEntry
import com.mobius.agent.ui.plugin.PluginPageHolder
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
    /** agent 自己挂的 timer（可以同时有好几个） */
    val agentTimers: List<AgentTimerEntity> = emptyList(),
    val loading: Boolean = true,
    val errorMessage: String? = null
)

/**
 * 工作区 ViewModel
 *
 * 工作区只做三件事：把入口画出来、点进去、管理态删除。
 * 造和改都去聊天页 —— 这里没有编辑入口，也没有任何和 agent 对话的入口。
 */
@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    private val registry: PluginRegistry,
    private val installer: PluginInstaller,
    private val hostApi: PluginHostApi,
    private val deletionConfirmer: PluginDeletionConfirmer,
    private val summaryResolver: PluginSummaryResolver,
    private val eventDao: EventDao,
    private val timerScheduler: com.mobius.agent.ai.TimerScheduler
) : ViewModel() {

    /** 插件页 WebView 复用的槽：关掉页面不销毁，再点开立刻是原样 */
    val pageHolder = PluginPageHolder()

    /** 页面内业务记录的原生删除确认；与卸载整个插件的确认分开。 */
    val pendingPluginDeletion: StateFlow<PluginDeletionRequest?> = deletionConfirmer.pending

    private val _state = MutableStateFlow(WorkspaceUiState())
    val state: StateFlow<WorkspaceUiState> = _state.asStateFlow()

    /** 这个插件能不能删（待办不可删） */
    fun isDeletable(pluginId: String): Boolean = registry.isDeletable(pluginId)

    init {
        // 首启释放预装件（只释放白名单里的三件；删了不会自己回来）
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

        // agent 自己挂的 timer：全部展示（它可以同时挂好几个）
        viewModelScope.launch {
            timerScheduler.observePending().collect { timers ->
                _state.update { it.copy(agentTimers = timers) }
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

    /** 关掉插件页；若删除确认还开着，按取消处理，避免桥接线程空等。 */
    fun closeOpened() {
        _state.value.opened?.let { deletionConfirmer.dismissForPlugin(it.id) }
        _state.update { it.copy(opened = null) }
    }

    fun confirmPluginDeletion(requestId: String) = deletionConfirmer.confirm(requestId)

    fun dismissPluginDeletion(requestId: String) = deletionConfirmer.dismiss(requestId)

    /** 离开工作区组合时取消等待中的页面删除，避免请求跨页面悬挂。 */
    fun cancelPendingPluginDeletion() = deletionConfirmer.cancelAll()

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
        deletionConfirmer.cancelAll()
        pageHolder.clear()
        super.onCleared()
    }
}

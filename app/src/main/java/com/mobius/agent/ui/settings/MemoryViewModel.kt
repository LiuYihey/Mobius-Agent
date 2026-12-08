package com.mobius.agent.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.ai.MemoryEngine
import com.mobius.agent.data.local.entity.FishMemoryEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 大肥鱼记忆管理 UI 状态
 */
data class MemoryUiState(
    /** 自动记住的内容；在页面中可随时删除。 */
    val confirmed: List<FishMemoryEntity> = emptyList(),
    val isLoading: Boolean = true
)

/** 记忆管理：自动提取，页面只负责查看、置顶和逐条删除。 */
@HiltViewModel
class MemoryViewModel @Inject constructor(
    private val memoryEngine: MemoryEngine
) : ViewModel() {

    private val _uiState = MutableStateFlow(MemoryUiState())
    val uiState: StateFlow<MemoryUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch { memoryEngine.promoteLegacyCandidates() }
        viewModelScope.launch {
            memoryEngine.observeAll().collect { list ->
                _uiState.update {
                    it.copy(
                        confirmed = list.filter { m -> m.status == FishMemoryEntity.STATUS_CONFIRMED },
                        isLoading = false
                    )
                }
            }
        }
    }

    /** 用户在确认弹窗中确认后，删掉这一条记忆。 */
    fun dismiss(memory: FishMemoryEntity) {
        viewModelScope.launch { memoryEngine.dismiss(memory.id) }
    }

    /** 置顶：这条是长期事实，每轮都带着 */
    fun togglePinned(memory: FishMemoryEntity) {
        viewModelScope.launch { memoryEngine.togglePinned(memory) }
    }
}

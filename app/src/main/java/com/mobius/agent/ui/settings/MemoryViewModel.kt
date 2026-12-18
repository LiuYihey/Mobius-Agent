package com.mobius.agent.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.ai.MemoryEngine
import com.mobius.agent.ai.MemoryNoteAuthor
import com.mobius.agent.data.local.entity.FishMemoryEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 大肥鱼记忆记事本 UI 状态
 */
data class MemoryUiState(
    /** 记事本里的全部条目（人类手写 + 大肥鱼写的 + 旧版事实记忆）。 */
    val confirmed: List<FishMemoryEntity> = emptyList(),
    /** 输入框中准备写进记事本的内容 */
    val noteInput: String = ""
)

/**
 * 记忆记事本：人类可以随手写一条、删一条；大肥鱼在聊天里通过 memory_write 写。
 */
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
                        confirmed = list.filter { m -> m.status == FishMemoryEntity.STATUS_CONFIRMED }
                    )
                }
            }
        }
    }

    fun updateInput(text: String) {
        _uiState.update { it.copy(noteInput = text) }
    }

    /** 人类往记事本里写一条 */
    fun addNote() {
        val text = _uiState.value.noteInput.trim()
        if (text.isEmpty()) return
        viewModelScope.launch {
            val added = memoryEngine.writeNote(text, MemoryNoteAuthor.HUMAN)
            if (added) {
                _uiState.update { it.copy(noteInput = "") }
            }
        }
    }

    /** 从记事本里划掉一条。 */
    fun dismiss(memory: FishMemoryEntity) {
        viewModelScope.launch { memoryEngine.dismiss(memory.id) }
    }

    /** 置顶兼容旧数据（记事本条目默认全量注入） */
    fun togglePinned(memory: FishMemoryEntity) {
        viewModelScope.launch { memoryEngine.togglePinned(memory) }
    }
}

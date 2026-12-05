package com.mobius.agent.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.data.repository.FishRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 主界面初始状态
 */
sealed class MainUiState {
    /** 加载中 */
    object Loading : MainUiState()
    /** 未选择大肥鱼，需显示选择页 */
    object NeedFishSelection : MainUiState()
    /** 已有大肥鱼，显示主界面 */
    object Ready : MainUiState()
}

/**
 * 主界面 ViewModel
 * 检查用户是否已选择大肥鱼 + 是否已授予必需权限，决定显示哪个页面
 */
@HiltViewModel
class MainViewModel @Inject constructor(
    private val fishRepository: FishRepository,
    outfitStore: com.mobius.agent.data.FishOutfitStore,
    application: Application
) : AndroidViewModel(application) {

    private val _state = MutableStateFlow<MainUiState>(MainUiState.Loading)
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    /** 当前装扮 —— 注入给所有 FishCanvas，换装后全局立绘一起换 */
    val outfit: kotlinx.coroutines.flow.Flow<com.mobius.agent.data.FishOutfit> = outfitStore.outfit

    init {
        checkFishExistence()
    }

    /**
     * 检查用户是否已选择大肥鱼
     *
     * 开屏不做动画了 —— 数据一查好就进主界面，
     * 不让一段表演挡在用户和 App 之间。
     */
    fun checkFishExistence() {
        viewModelScope.launch {
            val hasFish = fishRepository.hasFish()
            _state.value = if (!hasFish) {
                MainUiState.NeedFishSelection
            } else {
                // 首启不再强制要无障碍 / 使用情况权限：
                // 这两项只在用户主动开启「专注时强制锁机」时按需申请。
                MainUiState.Ready
            }
        }
    }
}

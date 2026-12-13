package com.mobius.agent.ui.whale

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.data.FishOutfit
import com.mobius.agent.data.FishOutfits
import com.mobius.agent.data.FishOutfitStore
import com.mobius.agent.data.repository.FishRepository
import com.mobius.agent.data.repository.UserProfileRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 大肥鱼选择界面的 UI 状态
 *
 * 两步：① 选装扮 + 起名 ② 填所在城市。
 * 城市是必填 —— 没有它就算不出赛博穿越要多久。
 */
data class FishSelectionUiState(
    /** 1 = 装扮与起名，2 = 所在城市 */
    val step: Int = STEP_IDENTITY,
    /** 可选装扮 */
    val outfits: List<FishOutfit> = FishOutfits.ALL,
    /** 当前选中的装扮 id */
    val selectedOutfitId: String = FishOutfits.NORMAL_ID,
    /** 用户输入的大肥鱼名 */
    val fishName: String = "",
    /** 用户在哪个城市 */
    val city: String = "",
    /** 城市没填 */
    val cityMissing: Boolean = false,
    /** 是否正在创建 */
    val isCreating: Boolean = false,
    /** 是否创建完成 */
    val isCreated: Boolean = false,
    /** 错误提示 */
    val errorMessage: String? = null
) {
    companion object {
        const val STEP_IDENTITY = 1
        const val STEP_CITY = 2
    }
}

/**
 * 大肥鱼选择 ViewModel
 *
 * 只在首次启动时用：选装扮 + 起名 → 填城市 → 创建第一条鱼。
 * （「品种」已废弃 —— App 里只有一条大肥鱼，不引入第二个角色。）
 */
@HiltViewModel
class FishSelectionViewModel @Inject constructor(
    private val fishRepository: FishRepository,
    private val outfitStore: FishOutfitStore,
    private val userProfileRepository: UserProfileRepository
) : ViewModel() {

    private val _state = MutableStateFlow(FishSelectionUiState())
    val state: StateFlow<FishSelectionUiState> = _state.asStateFlow()

    /** 选择装扮 */
    fun selectOutfit(outfitId: String) {
        _state.update { it.copy(selectedOutfitId = outfitId, errorMessage = null) }
    }

    /** 更新大肥鱼名（限制最多 12 个字符） */
    fun updateName(name: String) {
        val trimmed = if (name.length > 12) name.take(12) else name
        _state.update { it.copy(fishName = trimmed, errorMessage = null) }
    }

    /** 更新城市（限制最多 20 个字符） */
    fun updateCity(city: String) {
        val trimmed = if (city.length > 20) city.take(20) else city
        _state.update { it.copy(city = trimmed, cityMissing = false) }
    }

    /** 第一步 → 第二步：名字没填就不让走 */
    fun goToCityStep() {
        if (_state.value.fishName.isBlank()) {
            _state.update { it.copy(errorMessage = "请给大肥鱼起个名字") }
            return
        }
        _state.update { it.copy(step = FishSelectionUiState.STEP_CITY, errorMessage = null) }
    }

    /** 第二步 → 第一步：改装扮 / 改名字 */
    fun backToIdentityStep() {
        _state.update { it.copy(step = FishSelectionUiState.STEP_IDENTITY, cityMissing = false) }
    }

    /**
     * 创建新大肥鱼（首次选择）
     *
     * 品种固定 `bigfatfish` —— 只有这一条鱼；
     * 装扮单独存进 [FishOutfitStore]，不进数据库；
     * 城市写进 `user_profile`（后面算赛博旅游距离要读它）。
     */
    fun createFish() {
        val currentState = _state.value
        // 重入保护：正在创建时再点一次直接忽略，别建出两条鱼
        if (currentState.isCreating) return
        if (currentState.fishName.isBlank()) {
            _state.update { it.copy(errorMessage = "请给大肥鱼起个名字") }
            return
        }
        if (currentState.city.isBlank()) {
            _state.update { it.copy(cityMissing = true) }
            return
        }

        _state.update { it.copy(isCreating = true) }
        viewModelScope.launch {
            try {
                // 品种固定 bigfatfish —— fish_catalog 里只有这一条；
                // 装扮是另一套概念，单独存在 FishOutfitStore，不进品种表。
                fishRepository.createFish(
                    breedId = "bigfatfish",
                    name = currentState.fishName.trim()
                )
                outfitStore.set(currentState.selectedOutfitId)
                userProfileRepository.setCity(currentState.city.trim())
                _state.update { it.copy(isCreating = false, isCreated = true) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(isCreating = false, errorMessage = "创建失败，请重试")
                }
            }
        }
    }
}

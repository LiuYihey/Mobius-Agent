package com.deepfocus.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deepfocus.app.data.repository.UserProfileRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 「关于我」页面状态
 *
 * 生日用两个文本框而不是日期选择器：年份是选填的，
 * 而 Android 的 DatePicker 强制带年，用户会被逼着填一个不想给的年份。
 */
data class AboutMeUiState(
    val city: String = "",
    val nickname: String = "",
    val aboutMe: String = "",
    val birthdayMonth: String = "",
    val birthdayDay: String = "",
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
    val successMessage: String? = null
)

/**
 * 用户画像设置（引导之后唯一能改的地方）
 */
@HiltViewModel
class AboutMeViewModel @Inject constructor(
    private val userProfileRepository: UserProfileRepository,
    private val wakeSchedule: com.deepfocus.app.ai.WakeSchedule
) : ViewModel() {

    private val _uiState = MutableStateFlow(AboutMeUiState())
    val uiState: StateFlow<AboutMeUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val profile = userProfileRepository.get()
            _uiState.update {
                it.copy(
                    city = profile?.city.orEmpty(),
                    nickname = profile?.nickname.orEmpty(),
                    aboutMe = profile?.aboutMe.orEmpty(),
                    birthdayMonth = profile?.birthdayMonth?.toString().orEmpty(),
                    birthdayDay = profile?.birthdayDay?.toString().orEmpty(),
                    isLoading = false
                )
            }
        }
    }

    fun updateCity(value: String) {
        _uiState.update { it.copy(city = value, errorMessage = null) }
    }

    fun updateNickname(value: String) {
        _uiState.update { it.copy(nickname = value.take(20), errorMessage = null) }
    }

    fun updateAboutMe(value: String) {
        _uiState.update { it.copy(aboutMe = value.take(500), errorMessage = null) }
    }

    fun updateBirthdayMonth(value: String) {
        _uiState.update { it.copy(birthdayMonth = value.filter { c -> c.isDigit() }.take(2), errorMessage = null) }
    }

    fun updateBirthdayDay(value: String) {
        _uiState.update { it.copy(birthdayDay = value.filter { c -> c.isDigit() }.take(2), errorMessage = null) }
    }

    /**
     * 保存
     *
     * 生日要么都填、要么都空 —— 只填一半在后面所有用到生日的逻辑里都是坏数据。
     */
    fun save() {
        val state = _uiState.value
        val city = state.city.trim()
        if (city.isBlank()) {
            _uiState.update { it.copy(errorMessage = "城市不能为空") }
            return
        }

        val hasMonth = state.birthdayMonth.isNotBlank()
        val hasDay = state.birthdayDay.isNotBlank()
        if (hasMonth != hasDay) {
            _uiState.update { it.copy(errorMessage = "生日要么都填，要么都空着") }
            return
        }

        val month = state.birthdayMonth.toIntOrNull()
        val day = state.birthdayDay.toIntOrNull()
        if (hasMonth && (month == null || month !in 1..12)) {
            _uiState.update { it.copy(errorMessage = "月份填 1~12") }
            return
        }
        if (hasDay && (day == null || day !in 1..31)) {
            _uiState.update { it.copy(errorMessage = "日期填 1~31") }
            return
        }

        _uiState.update { it.copy(isSaving = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                // 改称呼时，把它已经排好的 timer 文本里的旧称呼一起换掉
                val oldNickname = userProfileRepository.get()?.nickname.orEmpty()
                userProfileRepository.saveAboutMe(
                    city = city,
                    nickname = state.nickname,
                    aboutMe = state.aboutMe,
                    birthdayMonth = if (hasMonth) month else null,
                    birthdayDay = if (hasDay) day else null
                )
                if (oldNickname.isNotBlank() && oldNickname != state.nickname) {
                    wakeSchedule.renameAlias(oldNickname, state.nickname)
                }
                _uiState.update {
                    it.copy(isSaving = false, successMessage = "已保存")
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isSaving = false, errorMessage = "保存失败，请重试")
                }
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null) }
    }
}

package com.mobius.agent.ai

import com.mobius.agent.data.PersonaProfile
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaPromptBuilderTest {

    private fun persona() = PersonaProfile(
        name = "大肥鱼",
        identity = "住在手机里的伙伴",
        traits = "俏皮,嘴硬心软",
        speechStyle = "像朋友一样聊天",
        catchphrases = "哼",
        backstory = "来自海里",
        taboos = "",
        userAlias = "老大",
        proactiveMotivation = "",
        temperature = 0.8f
    )

    @Test
    fun `prompt states 大肥鱼 is a name and appearance is humanoid via reference mirror`() {
        val prompt = PersonaPromptBuilder.build(persona())
        assertTrue(prompt.contains("大肥鱼是你的名字"))
        assertTrue(prompt.contains("人形角色"))
        assertTrue(prompt.contains("look_in_mirror"))
        assertTrue(prompt.contains("参考图"))
    }

    @Test
    fun `prompt includes notebook memory context verbatim`() {
        val memory = "【记忆记事本】\n- 老大下周三有考试"
        val prompt = PersonaPromptBuilder.build(persona(), memoryContext = memory)
        assertTrue(prompt.contains("【记忆记事本】"))
        assertTrue(prompt.contains("- 老大下周三有考试"))
    }

    @Test
    fun `time of day hint gives period context without hardcoded greeting or eating lines`() {
        fun at(hour: Int, minute: Int = 0): Long {
            val cal = java.util.Calendar.getInstance().apply {
                set(2026, java.util.Calendar.DECEMBER, 24, hour, minute, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }
        val morning = PersonaPromptBuilder.timeOfDayHint(at(7, 30))
        assertTrue(morning.contains("清晨"))
        assertTrue(!morning.contains("早安"))

        val noon = PersonaPromptBuilder.timeOfDayHint(at(12, 30))
        assertTrue(noon.contains("中午"))
        assertTrue(!noon.contains("午饭"))
        assertTrue(!noon.contains("吃了没"))
    }
}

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
}

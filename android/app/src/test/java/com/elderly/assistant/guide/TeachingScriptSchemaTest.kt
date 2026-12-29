package com.elderly.assistant.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TeachingScriptSchemaTest {

    private fun resolveScriptsDir(): File {
        val candidates = listOf(
            File("src/main/assets/scripts"),
            File("app/src/main/assets/scripts"),
            File("android/app/src/main/assets/scripts"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate assets/scripts directory from ${File(".").absolutePath}")
    }

    @Test
    fun allFourPresetScriptsParseAndPassSchemaValidation() {
        val dir = resolveScriptsDir()
        val expectedFiles = mapOf(
            "wx_scan.json" to TeachingScriptRepository.SCRIPT_WX_SCAN,
            "wx_red_packet.json" to TeachingScriptRepository.SCRIPT_WX_RED_PACKET,
            "wx_video_call.json" to TeachingScriptRepository.SCRIPT_WX_VIDEO_CALL,
            "hospital_register.json" to TeachingScriptRepository.SCRIPT_HOSPITAL_REGISTER,
        )

        val parsedScripts = mutableListOf<TeachingScript>()
        for ((filename, expectedId) in expectedFiles) {
            val file = File(dir, filename)
            assertTrue("Missing script asset: ${file.path}", file.isFile)
            val script = TeachingScriptRepository.parseScript(file.readText(Charsets.UTF_8))
            val errors = TeachingScriptRepository.validateScript(script)
            assertTrue("Script $filename validation errors: $errors", errors.isEmpty())
            assertEquals(expectedId, script.scriptId)
            assertEquals("com.tencent.mm", script.targetPackage)
            assertTrue(script.keywords.isNotEmpty())
            assertTrue(script.steps.last().isTerminal)
            parsedScripts.add(script)
        }

        val repo = TeachingScriptRepository.fromScripts(parsedScripts)
        assertEquals(4, repo.getAllScripts().size)
        assertNotNull(repo.findByKeyword("帮我微信扫一扫二维码"))
        assertNotNull(repo.findByKeyword("我要给孙子发红包"))
        assertNotNull(repo.findByKeyword("我想给女儿打视频"))
        assertNotNull(repo.findByKeyword("教我手机预约挂号"))
    }

    @Test
    fun redPacketScriptEnforcesPaymentSensitiveStopPagesAndPrivacyNarration() {
        val file = File(resolveScriptsDir(), "wx_red_packet.json")
        val script = TeachingScriptRepository.parseScript(file.readText(Charsets.UTF_8))

        assertTrue(script.sensitiveStopPages.contains("WalletPayUI"))
        assertTrue(script.sensitiveStopPages.contains("RemittanceUI"))
        assertTrue(script.sensitiveStopPages.contains("WalletPayPwdUI"))
        val terminalNarration = script.steps.last().narration
        assertTrue(terminalNarration.contains("密码"))
        assertTrue(terminalNarration.contains("隐私"))
    }

    @Test
    fun hospitalRegisterScriptLocksFixedWeChatHealthPathAndAllowsSomFallbackOnMissingNodes() {
        val file = File(resolveScriptsDir(), "hospital_register.json")
        val script = TeachingScriptRepository.parseScript(file.readText(Charsets.UTF_8))

        assertEquals(5, script.steps.size)
        assertTrue(script.steps[0].locators.any { it.value == "我" })
        assertTrue(script.steps[1].locators.any { it.value == "服务" })
        assertTrue(script.steps[2].locators.any { it.value == "医疗健康" })
        assertTrue(script.steps[3].locators.any { it.value == "预约挂号" })
        // Step 4 intentionally uses semantic locators without region fallback so missing WebView nodes trigger SoM seamlessly
        assertTrue(script.steps[3].locators.none { it.type == "REGION_FALLBACK" })
    }

    @Test
    fun validatorRejectsMalformedScript() {
        val invalid = TeachingScript(
            scriptId = "",
            title = "",
            targetPackage = "",
            steps = listOf(
                TeachingStep(
                    stepId = 1,
                    narration = "",
                    locators = listOf(
                        ElementLocator(type = "REGION_FALLBACK", rectRatio = listOf(0.8f, 0.5f, 0.2f, 0.9f)),
                    ),
                    timeoutMs = 0L,
                    isTerminal = false,
                ),
            ),
        )
        val errors = TeachingScriptRepository.validateScript(invalid)
        assertTrue(errors.size >= 5)
    }
}

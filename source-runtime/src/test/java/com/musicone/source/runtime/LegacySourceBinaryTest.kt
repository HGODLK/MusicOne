package com.musicone.source.runtime

import com.musicone.source.sdk.SourceEntry
import com.musicone.source.sdk.SourcePlayerCatalogAccess
import com.musicone.source.sdk.SourcePlayerOpening
import com.musicone.source.sdk.SourcePlayerSharedElement
import com.musicone.source.sdk.SourcePlayerSharedScale
import com.musicone.source.sdk.SourcePlayerUiDeclaration
import com.musicone.source.sdk.SourcePlayerUiProviderAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier
import java.net.URLClassLoader

/**
 * 旧音源包二进制兼容核对：
 * 1. 用从旧 QQ 自建播放器包 classes*.dex 提取的全部 com/musicone/source/sdk 引用清单，
 *    逐项核对新 SDK 与 source-runtime 空壳中的类、字段、方法（含构造器、默认参数合成方法与默认方法类）。
 * 2. 加载并构造真用旧 SDK 编译的夹具入口（测试资源 legacy-player-fixture.jar），
 *    断言旧播放页被宿主忽略而描述信息与其它能力仍可用。
 */
class LegacySourceBinaryTest {
    @Test fun oldPackageSdkReferencesAllResolveAgainstSdkAndShells() {
        val lines = javaClass.classLoader!!.getResourceAsStream("legacy-qq-sdk-refs.txt")!!
            .bufferedReader(Charsets.UTF_8).use { it.readLines() }.filter { it.isNotBlank() }
        val loader = javaClass.classLoader!!
        var section = ""
        var checked = 0
        for (line in lines) {
            when {
                line.startsWith("=== SDK types") -> { section = "types"; continue }
                line.startsWith("=== SDK fields") -> { section = "fields"; continue }
                line.startsWith("=== SDK methods") -> { section = "methods"; continue }
            }
            when (section) {
                "types" -> {
                    val name = binaryName(line.trimEnd(';'))
                    Class.forName(name, false, loader)
                    checked++
                }
                "fields" -> {
                    val parts = line.split(' ')
                    val owner = Class.forName(binaryName(parts[0].trimEnd(';')), false, loader)
                    val fieldName = parts[1]
                    val descriptor = parts[2]
                    val field = owner.declaredFields.firstOrNull {
                        it.name == fieldName && descriptorOf(it.type) == descriptor && Modifier.isPublic(it.modifiers)
                    }
                    assertNotNull("缺少旧字段：$line", field)
                    checked++
                }
                "methods" -> {
                    val space = line.indexOf(' ')
                    val owner = Class.forName(binaryName(line.substring(0, space).trimEnd(';')), false, loader)
                    val signature = line.substring(space + 1)
                    val name = signature.substringBefore('(')
                    val descriptor = ("(" + signature.substringAfter('(')).replace(",", "")
                    val method = if (name == "<init>") {
                        owner.declaredConstructors.firstOrNull {
                            Modifier.isPublic(it.modifiers) && constructorDescriptor(it) == descriptor
                        }
                    } else {
                        owner.methods.firstOrNull {
                            it.name == name && methodDescriptor(it) == descriptor
                        }
                    }
                    assertNotNull("缺少旧方法：$line", method)
                    checked++
                }
            }
        }
        val expected = lines.count { !it.startsWith("===") }
        assertTrue("旧包 SDK 引用清单异常", expected > 400)
        assertEquals("逐项核对数量与清单不一致", expected, checked)
    }

    @Test fun oldEntryConstructsAndPlayerPageIsIgnoredByHost() {
        val jar = File.createTempFile("legacy-player-fixture", ".jar")
        try {
            javaClass.classLoader!!.getResourceAsStream("legacy-player-fixture.jar")!!.use { input ->
                jar.outputStream().use { input.copyTo(it) }
            }
            URLClassLoader(arrayOf(jar.toURI().toURL()), javaClass.classLoader).use { loader ->
                val type = Class.forName("org.example.legacy.LegacyPlayerSourceEntry", true, loader)
                val entry = type.getDeclaredConstructor().newInstance() as SourceEntry
                assertEquals("org.example.legacy", entry.descriptor.id)
                assertEquals("旧播放页夹具", entry.descriptor.name)
                assertEquals(7L, entry.descriptor.versionCode)
                assertTrue(entry.implementedCapabilities.isEmpty())
                assertEquals("pong", type.getMethod("ping").invoke(entry))
                assertNotNull(type.getMethod("getPlayerUiProvider").invoke(entry))
                val access = entry as SourcePlayerUiProviderAccess
                val provider = requireNotNull(access.playerUiProvider)
                val declaration: SourcePlayerUiDeclaration = provider.playerUiDeclaration
                assertTrue(declaration.supportsPhone && declaration.supportsTablet)
                val opening: SourcePlayerOpening = declaration.opening
                assertEquals(480, opening.durationMillis)
                assertTrue(opening.barParticipates && opening.sharedOnClose && !opening.pageFade)
                assertEquals(setOf(SourcePlayerSharedElement.ARTWORK, SourcePlayerSharedElement.TITLE,
                    SourcePlayerSharedElement.ARTIST, SourcePlayerSharedElement.PLAY_PAUSE), opening.sharedElements)
                assertEquals(SourcePlayerSharedScale.UNIFORM, opening.sharedScale[SourcePlayerSharedElement.TITLE])
                val providerPlayer = provider.javaClass.declaredMethods
                    .firstOrNull { it.name == "Player" }
                assertNotNull("旧播放页类应能加载并保留旧签名", providerPlayer)

                // 宿主守卫层不再暴露旧播放页能力，校验也忽略旧接口，其它能力仍可访问。
                val guarded = SourceGuardedEntry(entry, SourceOperationLease {})
                assertFalse(SourcePlayerUiProviderAccess::class.java.isInstance(guarded))
                assertFalse(SourcePlayerCatalogAccess::class.java.isInstance(guarded))
                SourceOptionalContractValidator.check(guarded)
                assertEquals("org.example.legacy", guarded.descriptor.id)
                assertEquals("pong", type.getMethod("ping").invoke(entry))
            }
        } finally {
            jar.delete()
        }
    }

    private fun binaryName(descriptor: String): String =
        descriptor.removePrefix("L").replace('/', '.')

    private fun descriptorOf(type: Class<*>): String = when {
        type == java.lang.Void.TYPE -> "V"
        type == java.lang.Boolean.TYPE -> "Z"
        type == java.lang.Byte.TYPE -> "B"
        type == java.lang.Character.TYPE -> "C"
        type == java.lang.Short.TYPE -> "S"
        type == java.lang.Integer.TYPE -> "I"
        type == java.lang.Long.TYPE -> "J"
        type == java.lang.Float.TYPE -> "F"
        type == java.lang.Double.TYPE -> "D"
        type.isArray -> "[" + descriptorOf(requireNotNull(type.componentType))
        else -> "L${type.name.replace('.', '/')};"
    }

    private fun methodDescriptor(method: java.lang.reflect.Method): String =
        "(" + method.parameterTypes.joinToString("") { descriptorOf(it) } + ")" + descriptorOf(method.returnType)

    private fun constructorDescriptor(constructor: java.lang.reflect.Constructor<*>): String =
        "(" + constructor.parameterTypes.joinToString("") { descriptorOf(it) } + ")V"
}

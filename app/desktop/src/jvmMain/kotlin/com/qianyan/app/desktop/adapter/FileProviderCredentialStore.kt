package com.qianyan.app.desktop.adapter

import com.qianyan.provider.ProviderCredentialStore
import com.qianyan.provider.ProviderType
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * PC 凭证存储（Desktop Adapter）：以本地文件持有各 Provider 的 API Key。
 *
 * 对应 Android 的 AndroidKeystoreProviderCredentialStore（P12.5-M02）桌面侧等价物。
 * MVP 取舍：单用户桌面场景，明文落盘于应用数据目录（%APPDATA%/Qianyan/credentials.properties），
 * 文件权限交给 OS 用户隔离；升级为 DPAPI/Keystore 加密属后续阶段（PC-8）。
 */
class FileProviderCredentialStore(appDir: Path) : ProviderCredentialStore {

    private val file: Path = appDir.resolve("credentials.properties")

    private fun load(): Properties = Properties().apply {
        if (Files.exists(file)) file.toFile().inputStream().use { load(it) }
    }

    private fun store(p: Properties) {
        file.toFile().outputStream().use { p.store(it, "Qianyan Desktop provider credentials (local only)") }
    }

    override fun getApiKey(provider: ProviderType): String? = getApiKey(provider.name)

    override fun setApiKey(provider: ProviderType, apiKey: String) = setApiKey(provider.name, apiKey)

    override fun clearApiKey(provider: ProviderType) = clearApiKey(provider.name)

    override fun getApiKey(key: String): String? = load().getProperty(key)

    override fun setApiKey(key: String, apiKey: String) {
        val p = load().apply { setProperty(key, apiKey) }
        store(p)
    }

    override fun clearApiKey(key: String) {
        val p = load().apply { remove(key) }
        store(p)
    }
}
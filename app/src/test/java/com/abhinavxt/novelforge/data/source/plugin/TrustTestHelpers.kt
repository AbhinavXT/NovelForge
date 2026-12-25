package com.abhinavxt.novelforge.data.source.plugin

/** Installs from a repository the way a user who approves the trust dialog would. */
internal suspend fun installApproved(entry: RepoPlugin): Result<InstalledPlugin> {
    val result = PluginManager.install(entry)
    val ex = result.exceptionOrNull()
    return if (ex is ApprovalRequiredException) PluginManager.confirm(ex.pending) else result
}

/** Installs a .js file and approves it. */
internal suspend fun installFileApproved(script: String, fileName: String = "plugin.js"): Result<InstalledPlugin> {
    val pending = PluginManager.prepareFromFile(script.toByteArray(Charsets.UTF_8), fileName).getOrElse { return Result.failure(it) }
    return PluginManager.confirm(pending)
}

/** Installs one of the plugins shipped in the APK, as "Available → Install" does. */
internal suspend fun installBundled(id: String): InstalledPlugin =
    PluginManager.install(PluginManager.available.value.single { it.id == id && it.repo == PluginManager.BUNDLED }).getOrThrow()

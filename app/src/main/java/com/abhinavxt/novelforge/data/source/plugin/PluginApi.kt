package com.abhinavxt.novelforge.data.source.plugin

/**
 * Version of the host API that source plugins are written against.
 *
 * One integer, raised by one for every additive change; nothing is ever removed.
 * Plugins written before versioning existed count as API 1. A plugin (or its index
 * entry) may declare `api: N`, meaning it needs host API N or newer; the app refuses
 * to install or load a plugin whose `api` is above [PLUGIN_API].
 *
 * History:
 * - 1: the original runtime (fetch, html, module.exports source object).
 * - 2: plugin settings (`preferences` export, read-only `prefs.get`), `api` export,
 *      index fields nsfw / api / sha256.
 * - 3: manga sources (`contentType: "manga"`; requires `api: 3`).
 * - 4: chapter `date` and decimal `number`. Both are additive; plugins must not declare api 4 just to send them.
 * - 5: `parseNovel` may return `genres` (string[]) and a plugin may export `relatedNovels(novelUrl)`. Both are additive and
 *      ignored by older apps; plugins must not declare api 5 just to send them.
 * - 6: a plugin may export `browserFetch: true` (the site only works through the built-in browser, so "Load through
 *      browser" starts on). Additive and ignored by older apps; plugins must not declare api 6 just to send it.
 * - 7: list items (search, popular, browse) may carry `status` (string), `chapterCount` (number) and `genres` (string[]).
 *      Additive and ignored by older apps; plugins must not declare api 7 just to send them.
 */
const val PLUGIN_API = 7

/** API level assumed for a plugin or index entry that declares none. */
const val PLUGIN_API_DEFAULT = 1

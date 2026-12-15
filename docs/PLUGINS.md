# Source plugins

NovelForge can load novel sources as JavaScript plugins, in the spirit of
LNReader. You can add a source without an app release: write a `.js` file,
host it in a repository (or install it straight from a file), and it shows
up in Search and Browse next to the built-in sources.

- Manage plugins in **Settings → Extensions**.
- A complete, tested example: [`plugins/example-plugin.js`](plugins/example-plugin.js).
- A sample repository index: [`plugins/index.json`](plugins/index.json).

## Writing a plugin

A plugin is one file that assigns an object to `module.exports`:

```js
module.exports = {
  id: "my-site",              // stable and unique; never change it once published
  name: "My Site",
  version: "1.0.0",           // bump on every release; drives "Update" in the app
  site: "https://my-site.com",
  lang: "en",                 // optional, default "en"
  icon: "https://…/icon.png", // optional

  popularNovels: function (page) { /* → [NovelItem] */ },
  searchNovels: function (query, page) { /* → [NovelItem] */ },
  parseNovel: function (url) { /* → NovelDetails */ },
  parseChapter: function (url) { /* → HTML string */ }
};
```

`page` starts at 1. Return an empty array when there are no more results.

**NovelItem**: `{ name, url | path, cover?, author?, summary? }`

**NovelDetails**: `{ name, cover?, author?, summary?, status?, chapters: [{ name, url | path, number?, date? }] }`

`number` is the chapter number the source declares: a number or a numeric
string (`12`, `"12.5"`), finite and not negative; anything else is ignored.
Decimals are shown as given (12.5). When every chapter declares a number and
their whole parts are all different, the app keeps those whole parts as its
internal chapter order (gaps are kept). If two chapters share a whole part
(for example 1 and 1.5) or a missing number collides, the app orders the whole
list by position instead. Without `number`, the chapter's position (1-based)
is used. Manga always use the position.

`date` is when the chapter was uploaded. Accepted: a number of epoch
milliseconds (values below 100 000 000 000 count as epoch seconds), a JS
`Date`, or a string: `yyyy-MM-dd` (midnight UTC), `yyyy-MM-ddTHH:mm[:ss[.SSS]]`
with `Z`, an offset, or no zone (read as UTC), or a numeric string. Anything
else is ignored without an error, including relative ("2 days ago") and
locale ("May 3, 2024") dates: the app does not parse those, so convert them in
the plugin. Dates before 1990 or more than a day in the future are dropped.

Use `url` for absolute links, or `path` for links relative to `site`
(LNReader style). Chapters go in reading order. `parseChapter` returns the
chapter's HTML; the app turns `<p>` paragraphs into reader text. Return
HTML even when you build the text yourself (one `<p>` per paragraph): plain
newlines are not preserved.

### Optional exports

```js
  // A filterable catalog for the Browse screen.
  filters: {
    categories: [{ label: "All", value: "" }, { label: "Fantasy", value: "fantasy" }],
    orderBys:   [{ label: "Popular", value: "popular" }],
    tags:       []
  },
  browseNovels: function (page, f) { /* f.category, f.orderBy, f.tag: a value or null */ },

  // Wait this long before each call, one call at a time (max 10 000).
  rateLimitMs: 500,

  // Keep "Translator: … Editor: …" lines and author-note containers (see below).
  stripCredits: false,
```

Any of the three filter lists may be empty or missing; the Browse screen
hides empty ones.

### Host API level

```js
  api: 2,
```

The host API level the plugin needs (an integer; see `PLUGIN_API` in the app).
A plugin that declares nothing counts as API 1. If `api` is higher than what
the app supports, the plugin is listed as "Needs a newer NovelForge" and cannot
be installed; the user has to update NovelForge first. Settings (`preferences`, `prefs.get`) need API 2, and manga sources (`contentType: "manga"`, see
[Manga sources](#manga-sources)) need API 3.

API history: 1 the original runtime; 2 settings, the `api` export and index
fields `nsfw`, `api`, `sha256`; 3 manga sources; 4 chapter `date` and decimal
`number`.

**Do not declare `api: 4` just to send `date` or decimal `number`.** Both are
additive: an older app ignores `date` and truncates `number`, exactly as before.
Declaring api 4 would hide the plugin from users who have not updated yet.

### Browser fetch (API 6)

```js
  browserFetch: true,
```

For a site that blocks the app's HTTP client but opens in a normal browser. It
makes the per-source **Load through browser** setting start on (the user can
still turn it off), so `fetch()` goes through the built-in browser. Additive:
an older app ignores it, so **do not declare `api: 6` just to send it.**
Setting keys starting with `__` are reserved by the app; such `preferences`
entries are skipped.

### Settings

A plugin can declare settings the user edits on the source's settings page:

```js
  preferences: [
    { key: "domain", type: "text", title: "Mirror domain",
      summary: "Use another host if the main one is blocked", default: "https://example.com" },
    { key: "adult", type: "switch", title: "Show adult novels", default: false },
    { key: "quality", type: "select", title: "Cover quality", default: "hi",
      options: [{ label: "Low", value: "lo" }, { label: "High", value: "hi" }] }
  ],
```

`type` is `text`, `switch` (boolean) or `select` (`options` required; `default`
must be one of its values, otherwise the first option is used). Invalid
entries (missing `key`/`type`, unknown type, select without options,
duplicate `key`) are skipped and logged; they never stop the plugin loading.

Read a value with `prefs.get(key, fallback?)`. It returns the stored value,
else the declared default, else `fallback`, else `null`. It is read-only:
plugins cannot change settings. Text and select values are strings, switches
booleans. A stored value is returned only if it is a string or a boolean (and, for a declared
preference, matches the declared type); anything else is ignored.

**Top-level caveat:** the declared defaults are only known after the script
has run, so `prefs.get` at the top level (e.g. `const BASE = prefs.get("domain", SITE)`)
sees only a stored value or your `fallback`. The script is re-run after the
user changes a setting, so top-level reads do pick up new values. Reading
inside `popularNovels`, `parseNovel` etc. always sees the defaults too.

**Mirror pattern:** keep `site` (and the URLs you return) canonical so novel
IDs in users' libraries don't change when they switch mirror. Swap the host
only inside your fetch calls:

```js
function host(url) { return url.replace(SITE, prefs.get("domain", SITE)); }
function parseChapter(url) { return fetchHtml(host(url)).selectFirst("#content").html(); }
```

> ⚠️ The `id` becomes part of every novel ID saved in users' libraries.
> If you rename it, those novels lose their source.

## Manga sources

A plugin can serve manga or other image-based comics instead of text. Declare
it and the app reads the chapter as pages, not HTML:

```js
  api: 3,
  contentType: "manga",       // "novel" (default) or "manga"; manga needs api 3
```

`contentType` must be `"novel"` or `"manga"`; anything else, or `"manga"`
with an `api` below 3, is rejected. Everything else (`popularNovels`,
`searchNovels`, `parseNovel`, filters, settings) works as for novels. Covers
and chapter lists come from the same shapes.

`parseChapter` returns an object instead of HTML:

```js
  parseChapter: function (url) {
    return {
      headers: { "Referer": "https://my-site.com/" },   // optional, sent with every page
      pages: [
        "https://img.my-site.com/c1/001.jpg",           // a plain URL
        { url: "/c1/002.jpg", headers: { "X-Token": "…" } }   // or an object; its headers win
      ]
    };
  }
```

Pages are in reading order. Relative URLs resolve against `site`. Only
`http` and `https` URLs are kept; `file:`, `content:` and `data:` entries
are dropped, as is anything else that is not a URL. A chapter is capped at
1000 pages. Return an object with no usable pages (or throw) and the chapter
fails to load; returning a string from a manga plugin does the same.

The plugin only names the images. The app downloads them itself, with the
headers you gave plus a default User-Agent when you give none, three at a
time (at most 4 at once per image host), and checks each file: it must really be a JPEG, PNG, WebP, GIF or
AVIF (the file's first bytes are checked, not the extension or
`Content-Type`), at most 25 MB, and a chapter at most 500 MB. A page that
fails the check fails the chapter, and nothing partial is kept.

**Expiring URLs.** Many hosts sign image links for a few minutes. If a page
answers 403, 404 or 410, the app calls `parseChapter` once more for fresh
links and restarts that chapter's downloads; if the new links expire too, the
chapter fails and can be retried. So `parseChapter` should be cheap to call
twice and return the same number of pages each time.

**Rate limiting.** `rateLimitMs` paces your plugin's own `fetch` calls
(search, details, `parseChapter`), not the image downloads. Set it to what the
site asks for. Image hosts are the app's concern, so a plugin that needs a
slower image host should say so in its description.

**User-Agent.** Be honest. If the site's terms ask for an identifying
User-Agent (MangaDex does), send one that names the app, such as
`"User-Agent": "NovelForge"`, on your `fetch` calls and in `headers`. Do not
pretend to be a browser to get around a rule the site states. Respect any
request limits and credit the site and scanlators where it asks.

A complete example with a fictional site:
[`plugins/example-manga-plugin.js`](plugins/example-manga-plugin.js).

## What a plugin can use

Plugin code is **synchronous**. There is no `async`/`await` and no Promises:
call `fetch` and use the result directly. The engine is Rhino with ES6
support: `let`/`const`, arrow functions, template literals and
`Array.prototype.map`/`filter`/`forEach` work. Classes, `async` and ES
modules do not.

| Global | Description |
|---|---|
| `fetch(url, init?)` | `init`: `{ method, headers, body }`. If `body` is an object it is form-encoded. Returns `{ status, ok, url, headers.get(name), text(), json() }`. Only `http(s)` URLs are allowed. Network failures throw an `Error` whose `name` is `"NetworkError"`. |
| `fetchText(url, init?)` | `fetch(...).text()`, but throws on a non-2xx status. |
| `fetchHtml(url, init?)` | Fetches and parses the page, with relative links resolved against the final URL. Throws on a non-2xx status. |
| `parseHtml(html, baseUrl?)` | Returns a **Node** for the document. |
| `encodeForm(obj)` | `a=1&b=2` encoding. |
| `escapeHtml(s)` | Escapes `& < > "`. |
| `paragraphsToHtml(list)` | `["a", "b"]` → `<p>a</p><p>b</p>` (escaped): return this from `parseChapter` when you build the text yourself. |
| `aesGcmDecrypt(key, iv, tag, data)` | AES-GCM decryption for sites that ship encrypted chapters. `key` is a UTF-8 string (16, 24 or 32 bytes), the rest base64. Returns the UTF-8 plaintext; throws on a bad key or tag. |
| `prefs.get(key, fallback?)` | Read-only access to the plugin's settings (see Settings above). |
| `console.log/info/warn/error` | Shows up in logcat (tag `JsPlugin`) in debug builds. |

**Node** methods (backed by jsoup, CSS selectors):
`select(css)` → array of Node, `selectFirst(css)` → Node or `null`,
`text()`, `ownText()`, `wholeText()`, `html()`, `outerHtml()`, `tagName()`,
`attr(name)` → string or `null` (`attr(name, value)` sets it), `absUrl(name)` → absolute URL or `null`,
`hasClass(name)`, `children()`, `parent()`, `next()`, `prev()`, `remove()`,
`replaceWith(node)` (moves `node` into this one's place).

Requests go through the app's shared HTTP client: a browser User-Agent is
added if you don't set one, and requests are retried on 5xx and network
errors (GET only). Cloudflare challenges are solved automatically in a
hidden WebView, and the request is replayed with the clearance cookies.

Chapter HTML is cleaned up before it reaches the reader: author-note
containers (`div.qnauthornotecontainer`) and "Translator: … Editor: …"
credit lines are removed, unless the plugin exports `stripCredits: false`.

## Limits and sandbox

- No access to Java, files or Android APIs. The only ways out are the
  globals above.
- Each call has a 90-second budget (10 seconds to load the script). An
  infinite loop is stopped, and so is a call whose screen has closed.
- Scripts are capped at 2 MB and HTTP responses at 10 MB.
- Calls into the same plugin run one at a time; different plugins run in
  parallel.
- In a search across all sources, `searchNovels` gets 10 seconds, and a
  Cloudflare challenge is reported to the user rather than solved, so keep
  search to one or two requests.
- Avoid regular expressions that can backtrack catastrophically (like
  `/(a+)+$/` on long input): Rhino's regex engine doesn't check the time
  budget, so such a match can't be stopped.

Plugins still run code from the internet on the user's device and can make
requests to any site, so only add repositories you trust.

## Repositories

NovelForge lists its official repository by default:
`https://raw.githubusercontent.com/AbhinavXT/NovelForge-plugins/main/index.json`
([github.com/AbhinavXT/NovelForge-plugins](https://github.com/AbhinavXT/NovelForge-plugins)).
The app's own plugins (bundled or not) update themselves from it, at most
every 12 hours and only to a higher version. Plugins from other repositories are
only updated when the user taps **Update**. Removing the official
repository turns the automatic updates off.

The bundled plugins are published there with
`python3 scripts/publish-plugins.py <checkout of NovelForge-plugins>`,
which refuses to lower a version or to change a script without bumping it,
and leaves the repository's other plugins alone.

A repository is any URL that serves a JSON array (the same fields as
LNReader's `plugins.json`):

```json
[
  {
    "id": "my-site",
    "name": "My Site",
    "site": "https://my-site.com",
    "lang": "en",
    "version": "1.0.0",
    "url": "my-site.js",
    "iconUrl": "icons/my-site.png"
  }
]
```

A relative `url` or `iconUrl` is resolved against the index URL, so a GitHub
repo served through `raw.githubusercontent.com` or GitHub Pages works as-is.
The `id` in the index must match the `id` the script exports. When the
index's `version` is higher than the installed one, the app offers an update.

### Index fields the app reads

Besides the fields above, an entry may carry:

- `sha256`: lowercase hex SHA-256 of the script. Without it (or when the index is
  served over plain `http`) the install is shown as "not verified against a
  repository checksum". With it, a download that does not match is rejected.
- `nsfw`: `true` hides the plugin until the user turns on **Show NSFW**.
- `api`: the host API level the plugin needs (an integer, as in the script).
  An entry that needs a newer level than the app supports is still listed under
  Available, but its button reads "Needs a newer NovelForge" and is disabled, so
  it cannot be installed. A newer version of an installed plugin that needs a
  newer level is not offered as an update and is not counted in the Updates badge.

Other fields are ignored.

## Trust and approval

Plugins run code, so NovelForge decides per origin whether to run one.

- **Trusted without asking:** plugins bundled with the app and plugins from the
  official repository.
- **Needs the user's approval:** anything from another repository, and any `.js`
  file installed by hand. Before it is installed, a dialog shows where it comes
  from and its SHA-256. Nothing of the script runs until the user accepts.
- **A changed file stops running.** The approved SHA-256 is remembered; if the
  file on disk no longer matches, the plugin is disabled until it is
  reinstalled. A hand-installed file that changed cannot be re-trusted, only
  reinstalled or removed.
- **Third-party updates are never automatic.** The background check only
  notifies; the user taps **Update**. A same-origin, https, hash-verified update of a plugin
  the user already approved needs no new approval; any other update asks.
- **Switching origin asks first.** An update or reinstall that would replace a
  plugin with the same `id` from a different repository (or from a file) needs
  an explicit confirmation. Third-party repositories cannot take the `id` of a
  bundled plugin or of an official one, except that a plugin whose id is only
  in the official index keeps updating from the third-party repository it is
  already installed from.

As an author, publish `sha256` for every entry and bump `version` whenever the
script changes, so users see a verified install and a normal update.

## Bundled plugins

The app's own sources ship as plugins in `app/src/main/assets/plugins/`,
listed in an `index.json` there. They install on first start and update
whenever the app ships a newer `version`. If the user removes one, it isn't
reinstalled, but it stays under "Available".

A bundled plugin that replaces a former built-in Kotlin source sets
`"sourceId"` in the bundled index to that source's id. It then registers
under that id, and may return `id` on list items, on the `parseNovel`
result and on chapters, so novels already in users' libraries keep their
ids (`rr_12345`, `rr_12345_67890`, …). An `id` is accepted only if it starts
with that source's prefix (`PluginManager.LEGACY_SOURCES`); otherwise it is
ignored and the default id is used. Downloaded repositories can't set
`sourceId`.

`BundledPluginsTest` checks that each bundled script loads and matches its
index entry.

Bundled: Royal Road, Primordial Translation, WTR-Lab and WuxiaClick. Their
scripts are the best reference for writing new ones.

NovelForge's other first-party plugins (ReadNovelFull, FanMTL, Ranobes,
Wattpad and the rest) are maintained only in the official repository. They
are listed in `PluginManager.OFFICIAL_ONLY` with the source id each one had
when it was bundled, and installing one from the official repository gives
it that id again, so novels already in a library (or in a restored backup)
resolve.

The ids of first-party plugins (bundled or in `OFFICIAL_ONLY`) are
reserved: only the bundle and the official repository can install a plugin
with one of them. A script installed from a
file or another repository with such an id is rejected, and entries in
other repositories that use one are ignored. (To test a change to a
built-in plugin, give your copy a different id.)

## Developing

1. Copy `plugins/example-plugin.js` and adapt the selectors.
2. Push it to your phone and install it with the file button in
   **Settings → Extensions**. Reinstalling the same `id` replaces it.
3. Check logcat for `JsPlugin` lines: script errors are logged with the
   file name and line number.

The runtime is covered by `JsPluginTest`, which also loads the example
plugin against canned HTML. That is a quick way to test a plugin's
selectors on the JVM before going near a device.

**Live check.** To run a plugin file against the real site, through the same
runtime and host functions the app uses, pass it to `PluginLiveCheck`:

```
./gradlew :app:testDebugUnitTest --tests '*PluginLiveCheck*' \
  -DpluginLive=/abs/path/plugin.js [-DpluginQuery=solo] -i
```

It prints popular, search, details, the chapter list, the page list of the
first and last chapter, and the status, content type and size of the first
page image fetched with the headers the plugin returned. It fails at the first
step that throws or returns nothing, and is skipped when `pluginLive` is not
set. There is no Cloudflare solver on the JVM, so a challenged site fails here
but may work on a phone.

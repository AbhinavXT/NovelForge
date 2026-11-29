// MangaDex (https://mangadex.org), via its public API (https://api.mangadex.org/docs/).
// Needs NovelForge plugin API 3 (manga sources).
//
// Terms of use (https://api.mangadex.org/docs/): credit MangaDex and the scanlation groups
// (group names are part of every chapter title), no ads or paid services, honest User-Agent,
// about 5 requests/s per IP and 40 /at-home/server calls per minute. Chapter images are
// fetched by the app from the MangaDex@Home server this plugin names. The optional image
// "report" call is deliberately not made: nothing is sent to MangaDex but the reading requests.

var SITE = "https://mangadex.org";
var API = "https://api.mangadex.org";
var COVERS = "https://uploads.mangadex.org/covers/";
var UA = { "User-Agent": "NovelForge", "Accept": "application/json" };
var PAGE_SIZE = 20;     // list endpoints
var FEED_SIZE = 500;    // feed maximum

// [name, tag id] from GET /manga/tag, sorted by group (content, format, genre, theme).
var TAGS = [
  ["Gore", "b29d6a3d-1569-4e7a-8caf-7557bc92cd5d"],
  ["Sexual Violence", "97893a4c-12af-4dac-b6be-0dffb353568e"],
  ["4-Koma", "b11fda93-8f1d-4bef-b2ed-8803d3733170"],
  ["Adaptation", "f4122d1c-3b44-44d0-9936-ff7502c39ad3"],
  ["Anthology", "51d83883-4103-437c-b4b1-731cb73d786c"],
  ["Award Winning", "0a39b5a1-b235-4886-a747-1d05d216532d"],
  ["Doujinshi", "b13b2a48-c720-44a9-9c77-39c9979373fb"],
  ["Fan Colored", "7b2ce280-79ef-4c09-9b58-12b7c23a9b78"],
  ["Full Color", "f5ba408b-0e7a-484d-8d49-4e9125ac96de"],
  ["Long Strip", "3e2b8dae-350e-4ab8-a8ce-016e844b9f0d"],
  ["Official Colored", "320831a8-4026-470b-94f6-8353740e6f04"],
  ["Oneshot", "0234a31e-a729-4e28-9d6a-3f87c4966b9e"],
  ["Self-Published", "891cf039-b895-47f0-9229-bef4c96eccd4"],
  ["Web Comic", "e197df38-d0e7-43b5-9b09-2842d0c326dd"],
  ["Action", "391b0423-d847-456f-aff0-8b0cfc03066b"],
  ["Adventure", "87cc87cd-a395-47af-b27a-93258283bbc6"],
  ["Boys' Love", "5920b825-4181-4a17-beeb-9918b0ff7a30"],
  ["Comedy", "4d32cc48-9f00-4cca-9b5a-a839f0764984"],
  ["Crime", "5ca48985-9a9d-4bd8-be29-80dc0303db72"],
  ["Drama", "b9af3a63-f058-46de-a9a0-e0c13906197a"],
  ["Fantasy", "cdc58593-87dd-415e-bbc0-2ec27bf404cc"],
  ["Girls' Love", "a3c67850-4684-404e-9b7f-c69850ee5da6"],
  ["Historical", "33771934-028e-4cb3-8744-691e866a923e"],
  ["Horror", "cdad7e68-1419-41dd-bdce-27753074a640"],
  ["Isekai", "ace04997-f6bd-436e-b261-779182193d3d"],
  ["Magical Girls", "81c836c9-914a-4eca-981a-560dad663e73"],
  ["Mecha", "50880a9d-5440-4732-9afb-8f457127e836"],
  ["Medical", "c8cbe35b-1b2b-4a3f-9c37-db84c4514856"],
  ["Mystery", "ee968100-4191-4968-93d3-f82d72be7e46"],
  ["Philosophical", "b1e97889-25b4-4258-b28b-cd7f4d28ea9b"],
  ["Psychological", "3b60b75c-a2d7-4860-ab56-05f391bb889c"],
  ["Romance", "423e2eae-a7a2-4a8b-ac03-a8351462d71d"],
  ["Sci-Fi", "256c8bd9-4904-4360-bf4f-508a76d67183"],
  ["Slice of Life", "e5301a23-ebd9-49dd-a0cb-2add944c7fe9"],
  ["Sports", "69964a64-2f90-4d33-beeb-f3ed2875eb4c"],
  ["Superhero", "7064a261-a137-4d3a-8848-2d385de3a99c"],
  ["Thriller", "07251805-a27e-4d59-b488-f0bfbec15168"],
  ["Tragedy", "f8f62932-27da-4fe4-8ee1-6779a8c5edba"],
  ["Wuxia", "acc803a4-c95a-4c22-86fc-eb6b582d82a2"],
  ["Aliens", "e64f6742-c834-471d-8d72-dd51fc02b835"],
  ["Animals", "3de8c75d-8ee3-48ff-98ee-e20a65c86451"],
  ["Cooking", "ea2bc92d-1c26-4930-9b7c-d5c0dc1b6869"],
  ["Crossdressing", "9ab53f92-3eed-4e9b-903a-917c86035ee3"],
  ["Delinquents", "da2d50ca-3018-4cc0-ac7a-6b7d472a29ea"],
  ["Demons", "39730448-9a5f-48a2-85b0-a70db87b1233"],
  ["Genderswap", "2bd2e8d0-f146-434a-9b51-fc9ff2c5fe6a"],
  ["Ghosts", "3bb26d85-09d5-4d2e-880c-c34b974339e9"],
  ["Gyaru", "fad12b5e-68ba-460e-b933-9ae8318f5b65"],
  ["Harem", "aafb99c1-7f60-43fa-b75f-fc9502ce29c7"],
  ["Incest", "5bd0e105-4481-44ca-b6e7-7544da56b1a3"],
  ["Loli", "2d1f5d56-a1e5-4d0d-a961-2193588b08ec"],
  ["Mafia", "85daba54-a71c-4554-8a28-9901a8b0afad"],
  ["Magic", "a1f53773-c69a-4ce5-8cab-fffcd90b1565"],
  ["Mahjong", "cb562697-929f-4d28-9d66-6d3995bf2592"],
  ["Martial Arts", "799c202e-7daa-44eb-9cf7-8a3c0441531e"],
  ["Military", "ac72833b-c4e9-4878-b9db-6c8a4a99444a"],
  ["Monster Girls", "dd1f77c5-dea9-4e2b-97ae-224af09caf99"],
  ["Monsters", "36fd93ea-e8b8-445e-b836-358f02b3d33d"],
  ["Music", "f42fbf9e-188a-447b-9fdc-f19dc1e4d685"],
  ["Ninja", "489dd859-9b61-4c37-af75-5b18e88daafc"],
  ["Office Workers", "92d6d951-ca5e-429c-ac78-451071cbf064"],
  ["Police", "df33b754-73a3-4c54-80e6-1a74a8058539"],
  ["Post-Apocalyptic", "9467335a-1b83-4497-9231-765337a00b96"],
  ["Reincarnation", "0bc90acb-ccc1-44ca-a34a-b9f3a73259d0"],
  ["Reverse Harem", "65761a2a-415e-47f3-bef2-a9dababba7a6"],
  ["Samurai", "81183756-1453-4c81-aa9e-f6e1b63be016"],
  ["School Life", "caaa44eb-cd40-4177-b930-79d3ef2afe87"],
  ["Shota", "ddefd648-5140-4e5f-ba18-4eca4071d19b"],
  ["Supernatural", "eabc5b4c-6aff-42f3-b657-3e90cbd00b75"],
  ["Survival", "5fff9cde-849c-4d78-aab0-0d52b2ee1d25"],
  ["Time Travel", "292e862b-2d17-4062-90a2-0356caa4ae27"],
  ["Traditional Games", "31932a7e-5b8e-49a6-9f12-2afa39dc544c"],
  ["Vampires", "d7d1730f-6eb0-4ba6-9437-602cac38664c"],
  ["Video Games", "9438db5a-7e2a-4ac0-b39e-e0d95a34b8a8"],
  ["Villainess", "d14322ac-4d6f-4e9b-afd9-629d5f4d8a41"],
  ["Virtual Reality", "8c86611e-fab7-4986-9dec-d1a2f44acdd5"],
  ["Zombies", "631ef465-9aba-4afb-b0fc-ea10efe274a8"]
];

var STATUS = { ongoing: "Ongoing", completed: "Completed", hiatus: "Hiatus", cancelled: "Dropped" };

var LANGS = [
  ["English", "en"], ["Spanish", "es"], ["Spanish (Latin America)", "es-la"], ["French", "fr"],
  ["Portuguese (Brazil)", "pt-br"], ["Portuguese", "pt"], ["German", "de"], ["Italian", "it"],
  ["Russian", "ru"], ["Indonesian", "id"], ["Vietnamese", "vi"], ["Turkish", "tr"], ["Polish", "pl"],
  ["Arabic", "ar"], ["Thai", "th"], ["Chinese (Simplified)", "zh"], ["Chinese (Traditional)", "zh-hk"],
  ["Japanese", "ja"], ["Korean", "ko"], ["Ukrainian", "uk"]
];

function opts(list) { return list.map(function (p) { return { label: p[0], value: p[1] }; }); }

// ---- request helpers -------------------------------------------------------

// params: { key: value | [values] }; array keys get "[]" (MangaDex's list syntax).
function qs(params) {
  var out = [];
  Object.keys(params).forEach(function (k) {
    var v = params[k];
    if (v == null || v === "") return;
    if (Array.isArray(v)) {
      v.forEach(function (x) { out.push(encodeURIComponent(k + "[]") + "=" + encodeURIComponent(x)); });
    } else {
      out.push(encodeURIComponent(k) + "=" + encodeURIComponent(v));
    }
  });
  return out.join("&");
}

function api(path, params) {
  var r = fetch(API + path + (params ? "?" + qs(params) : ""), { headers: UA });
  if (r.status === 429) throw new Error("MangaDex is rate limiting this connection (HTTP 429). Wait a minute and retry.");
  if (!r.ok) throw new Error("MangaDex HTTP " + r.status + " for " + path);
  return r.json();
}

function ratings() {
  var r = ["safe", "suggestive"];
  if (prefs.get("allowErotica", false)) r.push("erotica");
  if (prefs.get("allowPornographic", false)) r.push("pornographic");
  return r;
}

function lang() { return String(prefs.get("language", "en") || "en"); }

function idOf(url) {
  var m = /([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})/i.exec(String(url));
  if (!m) throw new Error("not a MangaDex URL: " + url);
  return m[1].toLowerCase();
}

// ---- mapping ---------------------------------------------------------------

function pick(map) {
  if (!map) return "";
  if (map.en) return map.en;
  var k = Object.keys(map);
  return k.length ? map[k[0]] : "";
}

function title(attrs) {
  if (attrs.title && attrs.title.en) return attrs.title.en;
  var alts = attrs.altTitles || [];
  for (var i = 0; i < alts.length; i++) if (alts[i].en) return alts[i].en;
  return pick(attrs.title);
}

function rel(m, type) {
  return (m.relationships || []).filter(function (r) { return r.type === type; });
}

function cover(m, size) {
  var c = rel(m, "cover_art")[0];
  return c && c.attributes && c.attributes.fileName ? COVERS + m.id + "/" + c.attributes.fileName + "." + size + ".jpg" : null;
}

function item(m) {
  return { name: title(m.attributes), url: SITE + "/title/" + m.id, cover: cover(m, 256) };
}

// ---- catalog ---------------------------------------------------------------

function list(page, extra) {
  var offset = (page - 1) * PAGE_SIZE;
  if (offset + PAGE_SIZE > 10000) return []; // MangaDex rejects offset + limit > 10000
  var p = {
    limit: PAGE_SIZE, offset: offset, "includes": ["cover_art"],
    contentRating: ratings(), hasAvailableChapters: "true", availableTranslatedLanguage: [lang()]
  };
  Object.keys(extra).forEach(function (k) { p[k] = extra[k]; });
  return (api("/manga", p).data || []).map(item);
}

module.exports = {
  id: "mangadex",
  name: "MangaDex",
  version: "1.0.0",
  site: SITE,
  lang: "en",
  api: 3,
  contentType: "manga",
  rateLimitMs: 250,

  preferences: [
    { key: "language", type: "select", title: "Chapter language", default: "en", options: opts(LANGS) },
    { key: "dataSaver", type: "switch", title: "Data saver", summary: "Smaller, compressed pages", default: false },
    { key: "allowErotica", type: "switch", title: "Allow erotica", summary: "Show titles rated erotica (18+)", default: false },
    { key: "allowPornographic", type: "switch", title: "Allow pornographic", summary: "Show titles rated pornographic (18+)", default: false }
  ],

  // The host offers one list each for category, order and tag; demographic and
  // origin share "category", status shares "tag".
  filters: {
    categories: [
      { label: "Any", value: "" },
      { label: "Shounen", value: "demo:shounen" }, { label: "Shoujo", value: "demo:shoujo" },
      { label: "Seinen", value: "demo:seinen" }, { label: "Josei", value: "demo:josei" },
      { label: "Manga (Japan)", value: "lang:ja" }, { label: "Manhwa (Korea)", value: "lang:ko" },
      { label: "Manhua (China)", value: "lang:zh" }
    ],
    orderBys: [
      { label: "Most followed", value: "followedCount" }, { label: "Top rated", value: "rating" },
      { label: "Latest update", value: "latestUploadedChapter" }, { label: "Newest", value: "createdAt" },
      { label: "Title", value: "title" }
    ],
    tags: [{ label: "Any", value: "" },
      { label: "Status: Ongoing", value: "status:ongoing" }, { label: "Status: Completed", value: "status:completed" },
      { label: "Status: Hiatus", value: "status:hiatus" }, { label: "Status: Cancelled", value: "status:cancelled" }
    ].concat(opts(TAGS))
  },

  browseNovels: function (page, f) {
    f = f || {};
    var x = {};
    x["order[" + (f.orderBy || "followedCount") + "]"] = f.orderBy === "title" ? "asc" : "desc";
    var c = String(f.category || "");
    if (c.indexOf("demo:") === 0) x.publicationDemographic = [c.substring(5)];
    if (c.indexOf("lang:") === 0) x.originalLanguage = [c.substring(5)];
    var t = String(f.tag || "");
    if (t.indexOf("status:") === 0) x.status = [t.substring(7)];
    else if (t) x.includedTags = [t];
    return list(page, x);
  },

  popularNovels: function (page) {
    return list(page, { "order[followedCount]": "desc" });
  },

  searchNovels: function (query, page) {
    // Live check: order[relevance] ranks doujinshi above the main series; followers put the real one first.
    return list(page, { title: query, "order[followedCount]": "desc" });
  },

  parseNovel: function (url) {
    var id = idOf(url);
    var m = api("/manga/" + id, { includes: ["cover_art", "author", "artist"] }).data;
    var a = m.attributes;
    var names = [];
    rel(m, "author").concat(rel(m, "artist")).forEach(function (r) {
      var n = r.attributes && r.attributes.name;
      if (n && names.indexOf(n) < 0) names.push(n);
    });

    // Chapters with no pages or only an external link can't be read here: filtered server side.
    var chapters = [], offset = 0, total = 1;
    while (offset < total && offset + FEED_SIZE <= 10000) {
      var feed = api("/manga/" + id + "/feed", {
        limit: FEED_SIZE, offset: offset, translatedLanguage: [lang()], contentRating: ratings(),
        "order[volume]": "asc", "order[chapter]": "asc", includes: ["scanlation_group"],
        includeEmptyPages: 0, includeExternalUrl: 0, includeFutureUpdates: 0
      });
      total = feed.total || 0;
      offset += FEED_SIZE;
      (feed.data || []).forEach(function (c) {
        var at = c.attributes;
        if (at.externalUrl || !at.pages || at.isUnavailable) return;
        var g = rel(c, "scanlation_group")[0];
        var n = parseFloat(at.chapter);
        var name = at.chapter ? "Ch. " + at.chapter : "Oneshot";
        if (at.volume) name = "Vol. " + at.volume + " " + name;
        if (at.title) name += " - " + at.title;
        if (g && g.attributes && g.attributes.name) name += " [" + g.attributes.name + "]";
        var ch = { name: name, url: SITE + "/chapter/" + c.id };
        if (!isNaN(n)) ch.number = n;
        chapters.push({ ch: ch, n: isNaN(n) ? -1 : n, g: g && g.attributes && g.attributes.name || "", i: chapters.length });
      });
    }
    // Several groups can share a number: keep all, ordered by number then group, stable.
    chapters.sort(function (a, b) { return a.n - b.n || (a.g < b.g ? -1 : a.g > b.g ? 1 : 0) || a.i - b.i; });
    chapters = chapters.map(function (x) { return x.ch; });

    return {
      name: title(a),
      cover: cover(m, 512),
      author: names.join(", "),
      summary: pick(a.description),
      status: STATUS[a.status] || "Unknown",
      chapters: chapters
    };
  },

  parseChapter: function (url) {
    var d = api("/at-home/server/" + idOf(url));
    var files = (prefs.get("dataSaver", false) ? d.chapter.dataSaver : d.chapter.data) || [];
    if (!files.length) throw new Error("MangaDex returned no pages for this chapter");
    var dir = d.baseUrl + (prefs.get("dataSaver", false) ? "/data-saver/" : "/data/") + d.chapter.hash + "/";
    // The at-home URL is valid ~15 minutes; the host downloads right away. No Referer needed.
    return { headers: { "User-Agent": "NovelForge" }, pages: files.map(function (f) { return dir + f; }) };
  }
};

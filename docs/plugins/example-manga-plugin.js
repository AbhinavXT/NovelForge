// Example NovelForge manga plugin.
//
// Same shape as example-plugin.js, with two differences: it declares
// `contentType: "manga"` (which needs `api: 3`), and parseChapter returns the
// chapter's image URLs instead of HTML. See "Manga sources" in docs/PLUGINS.md.
//
// The site below is fictional; its HTML shape is what the selectors expect:
//   list pages:   <div class="series"><a href="/series/slug"><img src="..."></a><h3>Name</h3></div>
//   series page:  h1.title, .author, .summary, ul.chapters li a
//   chapter page: <div id="reader"><img data-src="https://img.example.com/c1/001.jpg"> ...</div>

var SITE = "https://manga.example.com";

function parseList(doc) {
  return doc.select(".series").map(function (item) {
    var img = item.selectFirst("img");
    return {
      name: item.selectFirst("h3").text(),
      path: item.selectFirst("a").attr("href"),
      cover: img ? img.absUrl("src") : null
    };
  });
}

module.exports = {
  id: "example-manga",
  name: "Example Manga",
  version: "1.0.0",
  site: SITE,
  lang: "en",
  api: 3,                    // manga sources need API 3
  contentType: "manga",
  rateLimitMs: 500,          // paces this plugin's fetch calls, one at a time

  popularNovels: function (page) {
    return parseList(fetchHtml(SITE + "/popular?page=" + page));
  },

  searchNovels: function (query, page) {
    return parseList(fetchHtml(SITE + "/search?q=" + encodeURIComponent(query) + "&page=" + page));
  },

  parseNovel: function (url) {
    var doc = fetchHtml(url);
    var author = doc.selectFirst(".author");
    var cover = doc.selectFirst(".cover img");
    return {
      name: doc.selectFirst("h1.title").text(),
      cover: cover ? cover.absUrl("src") : null,
      author: author ? author.text() : "",
      summary: doc.selectFirst(".summary").text(),
      chapters: doc.select("ul.chapters li a").map(function (a) {
        return { name: a.text(), url: a.absUrl("href") };
      })
    };
  },

  // Return the pages in reading order. This may be called a second time for the
  // same chapter if the image links expire mid-download, so keep it cheap and
  // make it return the same number of pages.
  parseChapter: function (url) {
    var imgs = fetchHtml(url).select("#reader img");
    if (!imgs.length) throw new Error("no pages at " + url);
    return {
      // Sent with every image request. Many hosts check the Referer.
      headers: { "Referer": SITE + "/" },
      pages: imgs.map(function (img) {
        // A string is enough; use { url, headers } for a page that needs its own.
        return img.attr("data-src") || img.attr("src");
      })
    };
  }
};

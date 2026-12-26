package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.nicehttp.JsonAsString
import java.net.URLEncoder
import java.security.MessageDigest

class MovieBox : MainAPI() {
    override var mainUrl = "https://sflix.film"
    private val playHost = "https://favmovie.xyz"
    private val apiBase = "https://h5-api.aoneroom.com"

    override var name = "MovieBox"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    private var cachedToken: String? = null

    override val mainPage = mainPageOf(
        "rank:4123278689004061520" to "Trending Movies",
        "rank:6766346312503248424" to "Trending Drama",
        "rank:4019055174353407000" to "Baru Ditambahkan",
        "rank:4380734070238626200" to "K-Drama: New Release",
        "rank:6528093688173053896" to "Trending Film Indonesia",
        "rank:8617025562613270856" to "Into Animeverse",
        "filter:5|Korea|Drama|Latest|All|2" to "Drakor Terbaru",
        "filter:5|China|Drama|Latest|All|2" to "Drachin Terbaru",
        "filter:5|Indonesia|Drama|Latest|All|2" to "Series Indonesia Terbaru",
        "filter:2|Indonesia|All|Hottest|All|1" to "Film Indonesia"
    )

    private val defaultHeaders = mapOf(
        "Accept" to "application/json, text/plain, */*",
        "User-Agent" to USER_AGENT,
        "X-Client-Info" to """{"timezone":"Asia/Jakarta"}""",
        "X-Request-Lang" to "id"
    )

    private fun clientToken(): String {
        val ts = (System.currentTimeMillis() / 1000L).toInt()
        val rev = ts.toString().reversed()
        val md5 = MessageDigest.getInstance("MD5")
            .digest(rev.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "$ts,$md5"
    }

    private suspend fun ensureToken(): String {
        cachedToken?.takeIf { it.isNotBlank() }?.let { return it }
        val headers = defaultHeaders + mapOf(
            "X-Client-Token" to clientToken(),
            "Referer" to "$mainUrl/",
            "Origin" to mainUrl
        )
        val resp = app.get("$apiBase/wefeed-h5api-bff/home?host=sflix.film", headers = headers)
        val token = resp.headers["x-user"]
            ?.let { tryParseJson<Map<String, Any?>>(it)?.get("token")?.toString() }
            .orEmpty()
        if (token.isNotBlank()) cachedToken = token
        return token
    }

    private fun apiHeaders(referer: String = "$mainUrl/", includeAuth: Boolean = true): Map<String, String> {
        val map = linkedMapOf<String, String>()
        map.putAll(defaultHeaders)
        map["X-Client-Token"] = clientToken()
        map["Referer"] = referer
        map["Origin"] = referer.substringBefore("/", referer).let {
            if (it.startsWith("http")) it else mainUrl
        }
        val tok = cachedToken
        if (includeAuth && !tok.isNullOrBlank()) {
            map["Authorization"] = "Bearer $tok"
        }
        return map
    }

    private fun toInt(v: Any?): Int? = when (v) {
        is Int -> v
        is Long -> v.toInt()
        is Double -> v.toInt()
        is Float -> v.toInt()
        is String -> v.toIntOrNull()
        else -> null
    }

    private fun mapTvType(subjectType: Int?): TvType = when (subjectType) {
        2 -> TvType.Anime
        3 -> TvType.TvSeries
        else -> TvType.Movie
    }

    private fun extractSubjects(raw: String): List<Map<String, Any?>> {
        val root = tryParseJson<Map<String, Any?>>(raw) ?: return emptyList()
        val data = root["data"] as? Map<*, *> ?: return emptyList()
        val list = (data["subjectList"] ?: data["items"]) as? List<*> ?: return emptyList()
        return list.mapNotNull { it as? Map<String, Any?> }
    }

    private fun buildDetailUrl(
        detailPath: String,
        subjectId: String,
        tvType: TvType,
        se: Int = 0,
        ep: Int = 0
    ): String {
        val typePath = if (tvType == TvType.Movie) "%2Fmovie%2Fdetail" else "%2Fseries%2Fdetail"
        val base = "$mainUrl/id/detail/$detailPath?id=$subjectId&scene=&page_from=home&type=$typePath"
        return if (se > 0 || ep > 0) "$base&se=$se&ep=$ep" else base
    }

    private fun buildPlayPageUrl(
        detailPath: String,
        subjectId: String,
        tvType: TvType,
        se: Int = 0,
        ep: Int = 0
    ): String {
        val kind = if (tvType == TvType.Movie) "movies" else "series"
        val typeParam = if (tvType == TvType.Movie) "/movie/detail" else "/series/detail"
        val encodedType = URLEncoder.encode(typeParam, "UTF-8")
        return if (se > 0 || ep > 0) {
            "$playHost/spa/videoPlayPage/$kind/$detailPath?id=$subjectId&type=$encodedType&detailSe=$se&detailEp=$ep&lang=id"
        } else {
            "$playHost/spa/videoPlayPage/$kind/$detailPath?id=$subjectId&type=$encodedType&lang=id"
        }
    }

    private fun toSearchItem(s: Map<String, Any?>): SearchResponse? {
        val detailPath = s["detailPath"]?.toString()?.takeIf { it.isNotBlank() } ?: return null
        val title = s["title"]?.toString()?.takeIf { it.isNotBlank() } ?: return null
        val subjectId = s["subjectId"]?.toString().orEmpty()
        val tvType = mapTvType(toInt(s["subjectType"]))
        val cover = (s["cover"] as? Map<*, *>)?.get("url")?.toString()
        val rating = s["imdbRatingValue"]?.toString()?.toDoubleOrNull()
        val url = buildDetailUrl(detailPath, subjectId, tvType)

        return when (tvType) {
            TvType.TvSeries -> newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                posterUrl = cover
                score = Score.from10(rating)
            }
            TvType.Anime -> newAnimeSearchResponse(title, url, TvType.Anime) {
                posterUrl = cover
                score = Score.from10(rating)
            }
            else -> newMovieSearchResponse(title, url, TvType.Movie) {
                posterUrl = cover
                score = Score.from10(rating)
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        ensureToken()
        val subjects = if (request.data.startsWith("filter:")) {
            val parts = request.data.removePrefix("filter:").split("|")
            val tabId = parts.getOrElse(0) { "2" }
            val country = parts.getOrElse(1) { "All" }
            val genre = parts.getOrElse(2) { "All" }
            val sort = parts.getOrElse(3) { "Hottest" }
            val yearRaw = parts.getOrElse(4) { "All" }
            val allowed = parts.getOrElse(5) { "1,2" }
                .split(",")
                .mapNotNull { it.trim().toIntOrNull() }
                .toSet()
            val year = if (yearRaw == "now") {
                java.util.Calendar.getInstance().get(java.util.Calendar.YEAR).toString()
            } else {
                yearRaw
            }
            val body = """{"tabId":$tabId,"classify":"All","country":"$country","genre":"$genre","sort":"$sort","year":"$year","page":$page,"perPage":24}"""
            val raw = app.post(
                "$apiBase/wefeed-h5api-bff/subject/filter",
                json = JsonAsString(body),
                headers = apiHeaders() + mapOf("Content-Type" to "application/json")
            ).text
            extractSubjects(raw).filter { toInt(it["subjectType"]) in allowed }
        } else {
            val rankId = request.data.removePrefix("rank:")
            val raw = app.get(
                "$apiBase/wefeed-h5api-bff/ranking-list/content?id=$rankId&page=$page&perPage=12",
                headers = apiHeaders()
            ).text
            extractSubjects(raw)
        }

        val items = subjects.mapNotNull(::toSearchItem).distinctBy { it.url }
        return newHomePageResponse(request.name, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val token = ensureToken()
        if (token.isNotBlank()) {
            val collected = mutableListOf<Map<String, Any?>>()
            var page = 1
            while (page <= 5) {
                val body = """{"keyword":"$query","page":$page,"perPage":24,"subjectType":0}"""
                val raw = app.post(
                    "$apiBase/wefeed-h5api-bff/subject/search",
                    json = JsonAsString(body),
                    headers = apiHeaders() + mapOf("Content-Type" to "application/json")
                ).text
                val root = tryParseJson<Map<String, Any?>>(raw) ?: break
                val data = root["data"] as? Map<*, *> ?: break
                val items = (data["items"] as? List<*>)?.mapNotNull { it as? Map<String, Any?> }.orEmpty()
                if (items.isEmpty()) break
                collected.addAll(items)
                val hasMore = (data["pager"] as? Map<*, *>)?.get("hasMore") as? Boolean ?: false
                if (!hasMore) break
                page++
            }
            if (collected.isNotEmpty()) {
                return collected.distinctBy { it["detailPath"]?.toString() }.mapNotNull(::toSearchItem)
            }
        }
        return emptyList()
    }

    override suspend fun load(url: String): LoadResponse {
        ensureToken()
        val detailPath = url.substringBefore("?").substringAfterLast("/")
        val idFromUrl = Regex("""[?&]id=([^&]+)""").find(url)?.groupValues?.getOrNull(1).orEmpty()

        val raw = app.get(
            "$apiBase/wefeed-h5api-bff/detail?detailPath=$detailPath",
            headers = apiHeaders(referer = url)
        ).text
        val root = tryParseJson<Map<String, Any?>>(raw)
        val data = root?.get("data") as? Map<*, *>
        val subject = data?.get("subject") as? Map<*, *>

        val title = subject?.get("title")?.toString()?.takeIf { it.isNotBlank() }
            ?: detailPath.replace("-", " ")
        val subjectId = subject?.get("subjectId")?.toString()?.takeIf { it.isNotBlank() } ?: idFromUrl
        val tvType = mapTvType(toInt(subject?.get("subjectType")))
        val poster = (subject?.get("cover") as? Map<*, *>)?.get("url")?.toString()
        val plot = subject?.get("description")?.toString()
        val year = subject?.get("releaseDate")?.toString()?.take(4)?.toIntOrNull()
        val rating = subject?.get("imdbRatingValue")?.toString()?.toDoubleOrNull()
        val tags = subject?.get("genre")?.toString()
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            .orEmpty()

        val resource = data?.get("resource") as? Map<*, *>
        val seasons = (resource?.get("seasons") as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
        val isSeries = seasons.isNotEmpty() && (toInt(seasons.first()["maxEp"]) ?: 0) > 1

        if (isSeries) {
            val episodes = mutableListOf<Episode>()
            seasons.forEach { s ->
                val se = toInt(s["se"]) ?: return@forEach
                val allEp = s["allEp"]?.toString()
                val epList = if (!allEp.isNullOrBlank()) {
                    allEp.split(",").mapNotNull { it.trim().toIntOrNull() }
                } else {
                    (1..(toInt(s["maxEp"]) ?: 0)).toList()
                }
                epList.forEach { ep ->
                    episodes.add(
                        newEpisode(buildPlayPageUrl(detailPath, subjectId, tvType, se, ep)) {
                            season = se
                            episode = ep
                            name = "Episode $ep"
                        }
                    )
                }
            }
            return newTvSeriesLoadResponse(title, url, tvType, episodes) {
                posterUrl = poster
                this.plot = plot
                this.tags = tags
                this.year = year
                score = Score.from10(rating)
            }
        }

        val firstSeason = seasons.firstOrNull()
        val defaultSe = toInt(firstSeason?.get("se")) ?: 0
        val defaultEp = if ((toInt(firstSeason?.get("maxEp")) ?: 0) >= 1) 1 else 0
        val playDataUrl = buildPlayPageUrl(detailPath, subjectId, tvType, defaultSe, defaultEp)

        return newMovieLoadResponse(title, url, tvType, playDataUrl) {
            posterUrl = poster
            this.plot = plot
            this.tags = tags
            this.year = year
            score = Score.from10(rating)
        }
    }

    private fun isAdOrPromo(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("/other/") || u.contains("/ads/") || u.contains("promo")
    }

    private fun qualityFrom(resolution: String?, url: String): Int {
        val src = "${resolution.orEmpty()} $url"
        return when {
            src.contains("1080", true) -> Qualities.P1080.value
            src.contains("720", true) -> Qualities.P720.value
            src.contains("480", true) -> Qualities.P480.value
            src.contains("360", true) -> Qualities.P360.value
            else -> Qualities.Unknown.value
        }
    }

    private fun collectStreamUrls(node: Any?, out: MutableList<Pair<String, String?>>) {
        when (node) {
            is Map<*, *> -> {
                val res = node["resolutions"]?.toString() ?: node["resolution"]?.toString()
                val directUrl = (node["url"] ?: node["streamUrl"] ?: node["playUrl"])?.toString()
                if (!directUrl.isNullOrBlank() && directUrl.startsWith("http")) {
                    out.add(directUrl to res)
                }
                node.values.forEach { collectStreamUrls(it, out) }
            }
            is List<*> -> node.forEach { collectStreamUrls(it, out) }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        ensureToken()
        val detailPath = data.substringBefore("?").substringAfterLast("/")
        val subjectId = Regex("""[?&]id=([^&]+)""").find(data)?.groupValues?.getOrNull(1).orEmpty()
        val se = Regex("""[?&]detailSe=(\d+)""").find(data)?.groupValues?.getOrNull(1) ?: "0"
        val ep = Regex("""[?&]detailEp=(\d+)""").find(data)?.groupValues?.getOrNull(1) ?: "0"

        val playPageUrl = if (data.startsWith("$playHost/")) {
            data
        } else {
            val isMovie = data.contains("movie", true)
            buildPlayPageUrl(
                detailPath = detailPath,
                subjectId = subjectId,
                tvType = if (isMovie) TvType.Movie else TvType.TvSeries,
                se = se.toIntOrNull() ?: 0,
                ep = ep.toIntOrNull() ?: 0
            )
        }

        val candidates = mutableListOf<Pair<String, String?>>()
        val seen = mutableSetOf<String>()

        // 1. Coba ambil stream langsung dari halaman SPA favmovie.xyz jika tersedia
        val spaHtml = app.get(
            playPageUrl,
            headers = mapOf(
                "User-Agent" to USER_AGENT,
                "Referer" to "$mainUrl/",
                "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8"
            )
        ).text

        Regex("""https?://[^\s"'<>\\]+(?:\.m3u8|\.mp4)[^\s"'<>\\]*""", RegexOption.IGNORE_CASE)
            .findAll(spaHtml)
            .forEach { m ->
                val u = m.value.replace("\\u002F", "/")
                if (!isAdOrPromo(u) && seen.add(u)) {
                    candidates.add(u to null)
                }
            }

        // 2. Coba endpoint BFF play jika tersedia
        val effectiveSubjectId = if (subjectId.isNotBlank()) {
            subjectId
        } else {
            val detRaw = app.get(
                "$apiBase/wefeed-h5api-bff/detail?detailPath=$detailPath",
                headers = apiHeaders(referer = playPageUrl)
            ).text
            val detSubject = (tryParseJson<Map<String, Any?>>(detRaw)?.get("data") as? Map<*, *>)
                ?.get("subject") as? Map<*, *>
            detSubject?.get("subjectId")?.toString().orEmpty()
        }

        if (effectiveSubjectId.isNotBlank()) {
            val paths = listOf(
                "$apiBase/wefeed-h5-bff/web/subject/play?subjectId=$effectiveSubjectId&se=$se&ep=$ep&detailPath=$detailPath",
                "$apiBase/wefeed-h5api-bff/subject/play?subjectId=$effectiveSubjectId&se=$se&ep=$ep&detailPath=$detailPath"
            )
            for (endpoint in paths) {
                val raw = app.get(endpoint, headers = apiHeaders(referer = playPageUrl)).text
                val root = tryParseJson<Map<String, Any?>>(raw) ?: continue
                val dataMap = root["data"] as? Map<*, *> ?: continue
                val foundPairs = mutableListOf<Pair<String, String?>>()
                collectStreamUrls(dataMap["streams"], foundPairs)
                collectStreamUrls(dataMap["hls"], foundPairs)
                collectStreamUrls(dataMap["dash"], foundPairs)
                foundPairs.forEach { (u, res) ->
                    if (!isAdOrPromo(u) && seen.add(u)) {
                        candidates.add(u to res)
                    }
                }
            }
        }

        if (candidates.isEmpty()) return false

        candidates.forEach { (u, res) ->
            callback(
                newExtractorLink(name, "$name ${res ?: "HD"}", u) {
                    quality = qualityFrom(res, u)
                    referer = playPageUrl
                }
            )
        }

        return true
    }
}
import Foundation

// MARK: - Safe decoding helpers (server uses Go omitempty extensively)

extension KeyedDecodingContainer {
    func d<T: Decodable>(_ key: Key, _ def: T) -> T {
        return (try? decodeIfPresent(T.self, forKey: key)) ?? def
    }

    func o<T: Decodable>(_ key: Key) -> T? {
        return try? decodeIfPresent(T.self, forKey: key)
    }

    /// Decodes a string that may arrive as a JSON string or number.
    func strLoose(_ key: Key, _ def: String = "") -> String {
        if let s = try? decodeIfPresent(String.self, forKey: key) { return s }
        if let i = try? decodeIfPresent(Int64.self, forKey: key) { return String(i) }
        if let d = try? decodeIfPresent(Double.self, forKey: key) { return String(d) }
        return def
    }

    func intLoose(_ key: Key, _ def: Int = 0) -> Int {
        if let i = try? decodeIfPresent(Int.self, forKey: key) { return i }
        if let s = try? decodeIfPresent(String.self, forKey: key), let v = Int(s) { return v }
        return def
    }
}

// MARK: - UI / Auth / Users

struct UIState: Codable {
    var theme: String = "dark"
    var accent: String = "#00c8a0"
    var bgColor: String = ""
    var bgImage: String = ""
}

struct UserView: Codable, Identifiable {
    var id: String = ""
    var username: String = ""
    var role: String = ""
    var isAdmin: Bool = false
    var canPlay: Bool = false
    var canDirect: Bool = false
    var canAdd: Bool = false
    var canRelay: Bool = false
    var playMode: String = "302"
    var expireAt: String?
    var neverExpires: Bool = false
    var expired: Bool = false
    var disabled: Bool = false
    var isSelf: Bool = false
    var createdAt: String?
    var lastLoginAt: String?

    enum CodingKeys: String, CodingKey {
        case id, username, role, isAdmin, canPlay, canDirect, canAdd, canRelay, playMode
        case expireAt, neverExpires, expired, disabled, isSelf, createdAt, lastLoginAt
    }

    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.strLoose(.id)
        username = c.d(.username, "")
        role = c.d(.role, "")
        isAdmin = c.d(.isAdmin, false)
        canPlay = c.d(.canPlay, false)
        canDirect = c.d(.canDirect, false)
        canAdd = c.d(.canAdd, false)
        canRelay = c.d(.canRelay, false)
        playMode = c.d(.playMode, "302")
        expireAt = c.o(.expireAt)
        neverExpires = c.d(.neverExpires, false)
        expired = c.d(.expired, false)
        disabled = c.d(.disabled, false)
        isSelf = c.d(.isSelf, false)
        createdAt = c.o(.createdAt)
        lastLoginAt = c.o(.lastLoginAt)
    }
}

struct AuthStatus: Codable {
    var configured: Bool = false
    var authenticated: Bool = false
    var setupRequired: Bool = false
    var ui: UIState?
    var user: UserView?
}

struct LoginResponse: Codable {
    var ok: Bool = false
    var authenticated: Bool = false
    var user: UserView?
}

struct QRLoginStart: Codable {
    var token: String = ""
    var payload: String = ""
    var expiresIn: Int = 0
}

struct QRLoginStatus: Codable {
    var status: String = ""
    var expiresIn: Int = 0
    var username: String = ""
    var role: String = ""
}

struct QRLoginApprove: Codable {
    var ok: Bool = false
    var username: String = ""
    var role: String = ""
}

// MARK: - Settings / Config

struct TMDBConfig: Codable {
    var apiKey: String = ""
    var accessToken: String = ""
    var proxy: String = ""
    var apiBase: String = ""
    var imageBase: String = ""
    var language: String = "zh-CN"
}

struct JYingConfig: Codable {
    var baseUrl: String = "https://www.jying.top"
    var username: String = ""
    var password: String = ""
    var hasPassword: Bool = false
}

struct Account115: Codable {
    var userId: String = ""
    var userName: String = ""
    var face: String = ""
    var vip: Int = 0
    var forever: Bool = false
    var expire: Int64 = 0
    var spaceTotal: Int64 = 0
    var spaceUse: Int64 = 0
    var spaceRemain: Int64 = 0
    var updatedAt: String?

    enum CodingKeys: String, CodingKey {
        case userId, userName, face, vip, forever, expire, spaceTotal, spaceUse, spaceRemain, updatedAt
    }

    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        userId = c.strLoose(.userId)
        userName = c.d(.userName, "")
        face = c.d(.face, "")
        vip = c.intLoose(.vip, 0)
        forever = c.d(.forever, false)
        if let n = try? c.decodeIfPresent(Int64.self, forKey: .expire) { expire = n }
        else { expire = Int64(c.d(.expire, 0.0 as Double)) }
        spaceTotal = c.intLoose(.spaceTotal, 0).toInt64
        spaceUse = c.intLoose(.spaceUse, 0).toInt64
        spaceRemain = c.intLoose(.spaceRemain, 0).toInt64
        updatedAt = c.o(.updatedAt)
    }
}

private extension Int {
    var toInt64: Int64 { Int64(self) }
}


struct Pan115Info: Codable {
    var hasCookie: Bool = false
    var account: Account115?
    var cookie: String?
}

struct GPUInfo: Codable {
    var name: String = ""
    var vendor: String = ""
    var kind: String = ""
    var vram: Int64 = 0
    var driver: String?

    enum CodingKeys: String, CodingKey { case name, vendor, kind, vram, driver }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        name = c.d(.name, ""); vendor = c.d(.vendor, ""); kind = c.d(.kind, "")
        vram = Int64(c.intLoose(.vram, 0))
        if let v64 = try? c.decodeIfPresent(Int64.self, forKey: .vram) { vram = v64 }
        driver = c.o(.driver)
    }
}

struct HWCache: Codable {
    var checkedAt: String?
    var ffmpegPath: String?
    var ffmpegVersion: String?
    var ffmpegOk: Bool = false
    var gpus: [GPUInfo]?
    var encoders: [String: Bool]?
    var encodersHevc: [String: Bool]?
    var hwaccels: [String]?
    var recommended: String?
    var message: String?
    var platform: String?
    var qsvDevice: String?
}

struct PlayConfig: Codable {
    var ffmpeg: String = ""
    var ffprobe: String = ""
    var encoder: String = "auto"
    var quality: String = "1080"
    var strmDir: String = "./data/strm"
    var cacheDir: String = "./data/cache"
    var publicUrl: String = ""
    var directFallback: Bool = false
    var subKey: String = ""
    var hwCache: HWCache?
}

struct AutoPriority: Codable {
    var enabled: Bool = true
    var resolution: String = "2160p"
    var minResolution: String = "any"
    var format: String = "any"
    var disc: String = "any"
    var audio: String = "any"
    var kind: String = "any"
    var prefer115: Bool = true
}

struct AutoPlanRule: Codable, Identifiable {
    var id: String = ""
    var name: String = ""
    var enabled: Bool = true
    var source: String = "tmdb"
    var mediaType: String = "movie"
    var category: String = "all"
    var year: String = ""
    var genre: String = ""
    var region: String = ""
    var rating: String = ""
    var sort: String = ""
    var maxItems: Int = 0
    var kind: String = "any"
}

struct AutoPlanConfig: Codable {
    var enabled: Bool = false
    var intervalSec: Int = 60
    var scanIntervalSec: Int = 600
    var maxPerRun: Int = 3
    var onlyMissing: Bool = true
    var dryRun: Bool = false
    var rules: [AutoPlanRule] = []
    var priority: AutoPriority = AutoPriority()
}

struct Bootstrap: Codable {
    var version: String = ""
    var ui: UIState = UIState()
    var tmdb: TMDBConfig = TMDBConfig()
    var jying: JYingConfig = JYingConfig()
    var pan115: Pan115Info = Pan115Info()
    var play: PlayConfig = PlayConfig()
    var mount: String = "MetaStream"
    var categoryMode: String = "moviepilot"
    var hw: HWCache?
    var libraryCount: Int = 0
    var autoPlan: AutoPlanConfig = AutoPlanConfig()

    enum CodingKeys: String, CodingKey {
        case version, ui, tmdb, jying, pan115, play, mount, categoryMode, hw, libraryCount, autoPlan
    }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        version = c.d(.version, "")
        ui = c.d(.ui, UIState())
        tmdb = c.d(.tmdb, TMDBConfig())
        jying = c.d(.jying, JYingConfig())
        pan115 = c.d(.pan115, Pan115Info())
        play = c.d(.play, PlayConfig())
        mount = c.d(.mount, "MetaStream")
        categoryMode = c.d(.categoryMode, "moviepilot")
        hw = c.o(.hw)
        libraryCount = c.intLoose(.libraryCount, 0)
        autoPlan = c.d(.autoPlan, AutoPlanConfig())
    }
}

// MARK: - Meta / Discover / Search / Detail

struct MetaOption: Codable {
    var key: String = ""
    var label: String = ""
}

struct DoubanCategory: Codable {
    var key: String = ""
    var label: String = ""
    var tag: String = ""
    var sort: String = ""
}

struct MetaData: Codable {
    var tmdb: [String: [MetaOption]]?
    var douban: [String: [DoubanCategory]]?
    var genres: [String: [MetaOption]]?
    var years: [MetaOption]?
    var sorts: [String: [MetaOption]]?
    var ratings: [MetaOption]?
    var regions: [MetaOption]?
}

struct UnifiedItem: Codable, Identifiable, Hashable {
    var id: Int = 0
    var source: String = "tmdb"
    var mediaType: String = "movie"
    var title: String = ""
    var originalTitle: String?
    var overview: String?
    var poster: String?
    var backdrop: String?
    var date: String?
    var year: String?
    var vote: Double = 0
    var voteCount: Int = 0
    var episodes: String?
    var genreIds: [Int]?
    var inLibrary: Bool = false

    var key: String { "\(source)|\(mediaType)|\(id)" }

    enum CodingKeys: String, CodingKey {
        case id, source, mediaType, title, originalTitle, overview, poster, backdrop
        case date, year, vote, voteCount, episodes, genreIds, inLibrary
    }

    init() {}
    init(id: Int, source: String, mediaType: String, title: String, poster: String?, year: String?) {
        self.id = id; self.source = source; self.mediaType = mediaType
        self.title = title; self.poster = poster; self.year = year
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.intLoose(.id, 0)
        source = c.d(.source, "tmdb")
        mediaType = c.d(.mediaType, "movie")
        title = c.d(.title, "")
        originalTitle = c.o(.originalTitle)
        overview = c.o(.overview)
        poster = c.o(.poster)
        backdrop = c.o(.backdrop)
        date = c.o(.date)
        year = c.o(.year)
        vote = (try? c.decodeIfPresent(Double.self, forKey: .vote)) ?? 0
        voteCount = c.intLoose(.voteCount, 0)
        if let s = try? c.decodeIfPresent(String.self, forKey: .episodes) {
            episodes = s
        } else if let n = try? c.decodeIfPresent(Int.self, forKey: .episodes) {
            episodes = String(n)
        } else {
            episodes = nil
        }
        genreIds = c.o(.genreIds)
        inLibrary = c.d(.inLibrary, false)
    }
}

struct CastMember: Codable {
    var id: Int = 0
    var name: String = ""
    var character: String = ""
    var profile: String?
}

struct SeasonInfo: Codable {
    var number: Int = 0
    var name: String = ""
    var episodes: Int = 0
    var airDate: String?
    var poster: String?
    var overview: String?
}

struct Detail: Codable {
    var id: String = ""
    var source: String = "tmdb"
    var mediaType: String = "movie"
    var title: String = ""
    var originalTitle: String?
    var overview: String = ""
    var poster: String?
    var backdrop: String?
    var date: String?
    var year: String?
    var vote: Double = 0
    var voteCount: Int = 0
    var popularity: Double = 0
    var tagline: String?
    var runtime: Int = 0
    var status: String?
    var genres: [String]?
    var countries: [String]?
    var genreIds: [Int]?
    var originalLanguage: String?
    var originCountry: [String]?
    var directors: [String]?
    var cast: [CastMember]?
    var seasons: [SeasonInfo]?
    var episodes: Int = 0
    var imdbId: String?
    var similar: [UnifiedItem]?

    enum CodingKeys: String, CodingKey {
        case id, source, mediaType, title, originalTitle, overview, poster, backdrop, date, year
        case vote, voteCount, popularity, tagline, runtime, status, genres, countries, genreIds
        case originalLanguage, originCountry, directors, cast, seasons, episodes, imdbId, similar
    }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.strLoose(.id)
        source = c.d(.source, "tmdb")
        mediaType = c.d(.mediaType, "movie")
        title = c.d(.title, "")
        originalTitle = c.o(.originalTitle)
        overview = c.d(.overview, "")
        poster = c.o(.poster)
        backdrop = c.o(.backdrop)
        date = c.o(.date)
        year = c.o(.year)
        vote = (try? c.decodeIfPresent(Double.self, forKey: .vote)) ?? 0
        voteCount = c.intLoose(.voteCount, 0)
        popularity = (try? c.decodeIfPresent(Double.self, forKey: .popularity)) ?? 0
        tagline = c.o(.tagline)
        runtime = c.intLoose(.runtime, 0)
        status = c.o(.status)
        genres = c.o(.genres)
        countries = c.o(.countries)
        genreIds = c.o(.genreIds)
        originalLanguage = c.o(.originalLanguage)
        originCountry = c.o(.originCountry)
        directors = c.o(.directors)
        cast = c.o(.cast)
        seasons = c.o(.seasons)
        episodes = c.intLoose(.episodes, 0)
        imdbId = c.o(.imdbId)
        similar = c.o(.similar)
    }
}

struct DiscoverResponse: Codable {
    var source: String = ""
    var type: String = ""
    var category: String = ""
    var page: Int = 1
    var totalPages: Int = 1
    var total: Int = 0
    var items: [UnifiedItem] = []
}

struct SearchSection: Codable {
    var items: [UnifiedItem] = []
    var total: Int = 0
    var error: String?
}

struct SearchResponse: Codable {
    var q: String = ""
    var tmdb: SearchSection = SearchSection()
    var douban: SearchSection = SearchSection()
}

// MARK: - Resources / Transfer

struct PriorityInfo: Codable {
    var resolution: String?
    var format: String?
    var disc: String?
    var audio: String?
    var tags: [String]?
    var score: Int = 0
}

struct ResourceItem: Codable, Identifiable {
    var id: Int = 0
    var resourceType: String = ""
    var resourceTypeDisplay: String = ""
    var shareLink: String = ""
    var extractionCode: String = ""
    var description: String = ""
    var fileSize: String = ""
    var resolution: String = ""
    var linkExposed: Bool = false
    var addedBy: String?
    var addedAt: String?
    var inLibrary: Bool = false
    var inLibraryExact: Bool = false
    var inLibraryNote: String?
    var priority: PriorityInfo?

    enum CodingKeys: String, CodingKey {
        case id
        case resourceType = "resource_type"
        case resourceTypeDisplay = "resource_type_display"
        case shareLink = "share_link"
        case extractionCode = "extraction_code"
        case description
        case fileSize = "file_size"
        case resolution
        case linkExposed = "link_exposed"
        case addedBy = "added_by"
        case addedAt = "added_at"
        case inLibrary = "in_library"
        case inLibraryExact = "in_library_exact"
        case inLibraryNote = "in_library_note"
        case priority
    }

    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.intLoose(.id, 0)
        resourceType = c.d(.resourceType, "")
        resourceTypeDisplay = c.d(.resourceTypeDisplay, "")
        shareLink = c.d(.shareLink, "")
        extractionCode = c.d(.extractionCode, "")
        description = c.d(.description, "")
        fileSize = c.strLoose(.fileSize, "")
        resolution = c.d(.resolution, "")
        linkExposed = c.d(.linkExposed, false)
        addedBy = c.o(.addedBy)
        addedAt = c.o(.addedAt)
        inLibrary = c.d(.inLibrary, false)
        inLibraryExact = c.d(.inLibraryExact, false)
        inLibraryNote = c.o(.inLibraryNote)
        priority = c.o(.priority)
    }

    var isMagnet: Bool {
        let sl = shareLink.trimmingCharacters(in: .whitespaces).lowercased()
        if sl.hasPrefix("magnet:") { return true }
        let t = (resourceType + " " + resourceTypeDisplay).lowercased()
        return t.contains("magnet") || t.contains("磁力")
    }

    var isEd2k: Bool {
        let sl = shareLink.trimmingCharacters(in: .whitespaces).lowercased()
        if sl.hasPrefix("ed2k://") { return true }
        let t = (resourceType + " " + resourceTypeDisplay).lowercased()
        return t.contains("ed2k") || t.contains("电驴") || t.contains("emule")
    }

    var kind: String { isMagnet ? "magnet" : (isEd2k ? "ed2k" : "115") }
}

struct JYMovie: Codable {
    var id: Int = 0
    var title: String = ""
    var description: String = ""
    var cover: String = ""
    var backdropUrl: String = ""
    var movieType: String = ""
    var movieTypeDisplay: String = ""
    var tmdbId: String = ""
    var releaseYear: Int = 0
    var year: Int = 0
    var region: String?

    enum CodingKeys: String, CodingKey {
        case id, title, description, cover
        case backdropUrl = "backdrop_url"
        case movieType = "movie_type"
        case movieTypeDisplay = "movie_type_display"
        case tmdbId = "tmdb_id"
        case releaseYear = "release_year"
        case year, region
    }

    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.intLoose(.id, 0)
        title = c.d(.title, "")
        description = c.d(.description, "")
        cover = c.d(.cover, "")
        backdropUrl = c.d(.backdropUrl, "")
        movieType = c.d(.movieType, "")
        movieTypeDisplay = c.d(.movieTypeDisplay, "")
        tmdbId = c.strLoose(.tmdbId, "")
        releaseYear = c.intLoose(.releaseYear, 0)
        year = c.intLoose(.year, 0)
        region = c.o(.region)
    }
}

struct ResourceCandidate: Codable {
    var movie: JYMovie = JYMovie()
    var score: Double = 0
    var resources: [ResourceItem] = []
    var allCount: Int = 0
    var total115: Int = 0
    var totalMagnet: Int = 0
    var totalEd2k: Int = 0
    var checked: Bool = false

    enum CodingKeys: String, CodingKey {
        case movie, score, resources, allCount, total115, totalMagnet, totalEd2k, checked
    }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        movie = (try? c.decode(JYMovie.self, forKey: .movie)) ?? JYMovie()
        score = (try? c.decodeIfPresent(Double.self, forKey: .score)) ?? 0
        resources = (try? c.decodeIfPresent([ResourceItem].self, forKey: .resources)) ?? []
        allCount = c.intLoose(.allCount, 0)
        total115 = c.intLoose(.total115, 0)
        totalMagnet = c.intLoose(.totalMagnet, 0)
        totalEd2k = c.intLoose(.totalEd2k, 0)
        checked = c.d(.checked, false)
    }
}

struct RequestStats: Codable {
    var search: Int = 0
    var resources: Int = 0
    var access: Int = 0
    var login: Int = 0
    var total: Int { search + resources + access + login }
}

struct FindResult: Codable {
    var title: String?
    var query: String?
    var candidates: [ResourceCandidate] = []
    var firstResourceId: Int = 0
    var requests: RequestStats = RequestStats()
    var cached: Bool = false
}

struct LinkResponse: Codable {
    var ok: Bool = false
    var link: String = ""
    var extractionCode: String = ""
    var access: Int = 0
}

struct TransferItem: Codable {
    var id: String = ""
    var fileName: String = ""
    var size: Int64 = 0
    var season: Int = 0
    var episode: Int = 0
    var strmPath: String?
    var title: String?

    enum CodingKeys: String, CodingKey { case id, fileName, size, season, episode, strmPath, title }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.strLoose(.id)
        fileName = c.d(.fileName, "")
        if let n = try? c.decodeIfPresent(Int64.self, forKey: .size) { size = n } else { size = Int64(c.intLoose(.size, 0)) }
        season = c.intLoose(.season, 0)
        episode = c.intLoose(.episode, 0)
        strmPath = c.o(.strmPath)
        title = c.o(.title)
    }
}

struct TransferResponse: Codable {
    var ok: Bool = false
    var folder: String = ""
    var panPath: String = ""
    var category: String = ""
    var mount: String = "MetaStream"
    var message: String?
    var completed: Bool = false
    var watching: Bool = false
    var items: [TransferItem] = []
    var count: Int = 0
    var updated: Int = 0
    var mergedGroups: Int = 0
    var versionFiles: Int = 0
}

// MARK: - Library

struct LibItemBase: Codable {
    var id: String = ""
    var pickCode: String?
    var fileName: String = ""
    var size: Int64 = 0
    var title: String = ""
    var mediaType: String = "movie"
    var tmdbId: Int = 0
    var season: Int = 0
    var episode: Int = 0
    var poster: String?
    var backdrop: String?
    var shareLink: String?
    var resourceId: Int = 0
    var sourceName: String?
    var cid: String?
    var strmPath: String?
    var category: String?
    var panDir: String?
    var addedAt: String?
    var lastPlayed: String?
    var playPos: Double = 0
    var duration: Double = 0
    var originalTitle: String?
    var overview: String?
    var releaseDate: String?
    var year: Int = 0
    var runtime: Int = 0
    var genres: [String]?
    var countries: [String]?
    var vote: Double = 0
    var voteCount: Int = 0
    var popularity: Double = 0
}

struct LibVersion: Codable {
    var id: String = ""
    var fileName: String = ""
    var size: Int64 = 0
    var resolution: String?
    var format: String?
    var disc: String?
    var audio: String?
    var tags: [String]?
    var sourceName: String?
    var addedAt: String?
    var playPos: Double = 0
    var duration: Double = 0
    var lastPlayed: String?
    var strmPath: String?
    var score: Int = 0

    enum CodingKeys: String, CodingKey {
        case id, fileName, size, resolution, format, disc, audio, tags, sourceName, addedAt, playPos, duration, lastPlayed, strmPath, score
    }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.strLoose(.id)
        fileName = c.d(.fileName, "")
        size = (try? c.decodeIfPresent(Int64.self, forKey: .size)) ?? Int64(c.intLoose(.size, 0))
        resolution = c.o(.resolution); format = c.o(.format); disc = c.o(.disc); audio = c.o(.audio)
        tags = c.o(.tags); sourceName = c.o(.sourceName); addedAt = c.o(.addedAt)
        playPos = (try? c.decodeIfPresent(Double.self, forKey: .playPos)) ?? 0
        duration = (try? c.decodeIfPresent(Double.self, forKey: .duration)) ?? 0
        lastPlayed = c.o(.lastPlayed); strmPath = c.o(.strmPath); score = c.intLoose(.score, 0)
    }
}

struct LibCard: Codable, Identifiable {
    var id: String = ""
    var pickCode: String?
    var fileName: String = ""
    var size: Int64 = 0
    var title: String = ""
    var mediaType: String = "movie"
    var tmdbId: Int = 0
    var season: Int = 0
    var episode: Int = 0
    var poster: String?
    var backdrop: String?
    var shareLink: String?
    var resourceId: Int = 0
    var sourceName: String?
    var cid: String?
    var strmPath: String?
    var category: String?
    var panDir: String?
    var addedAt: String?
    var lastPlayed: String?
    var playPos: Double = 0
    var duration: Double = 0
    var originalTitle: String?
    var overview: String?
    var releaseDate: String?
    var year: Int = 0
    var runtime: Int = 0
    var genres: [String]?
    var countries: [String]?
    var vote: Double = 0
    var voteCount: Int = 0
    var popularity: Double = 0
    var episodeCount: Int = 0
    var episodeIds: [String]?
    var watchedCount: Int = 0
    var seriesPct: Int = 0
    var versionCount: Int = 0
    var versionIds: [String]?
    var versions: [LibVersion]?

    enum CodingKeys: String, CodingKey {
        case id, pickCode, fileName, size, title, mediaType, tmdbId, season, episode, poster, backdrop
        case shareLink, resourceId, sourceName, cid, strmPath, category, panDir, addedAt, lastPlayed
        case playPos, duration, originalTitle, overview, releaseDate, year, runtime, genres, countries
        case vote, voteCount, popularity, episodeCount, episodeIds, watchedCount, seriesPct
        case versionCount, versionIds, versions
    }

    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.strLoose(.id)
        pickCode = c.o(.pickCode)
        fileName = c.d(.fileName, "")
        size = (try? c.decodeIfPresent(Int64.self, forKey: .size)) ?? Int64(c.intLoose(.size, 0))
        title = c.d(.title, "")
        mediaType = c.d(.mediaType, "movie")
        tmdbId = c.intLoose(.tmdbId, 0)
        season = c.intLoose(.season, 0)
        episode = c.intLoose(.episode, 0)
        poster = c.o(.poster); backdrop = c.o(.backdrop); shareLink = c.o(.shareLink)
        resourceId = c.intLoose(.resourceId, 0)
        sourceName = c.o(.sourceName); cid = c.o(.cid); strmPath = c.o(.strmPath)
        category = c.o(.category); panDir = c.o(.panDir); addedAt = c.o(.addedAt); lastPlayed = c.o(.lastPlayed)
        playPos = (try? c.decodeIfPresent(Double.self, forKey: .playPos)) ?? 0
        duration = (try? c.decodeIfPresent(Double.self, forKey: .duration)) ?? 0
        originalTitle = c.o(.originalTitle); overview = c.o(.overview); releaseDate = c.o(.releaseDate)
        year = c.intLoose(.year, 0); runtime = c.intLoose(.runtime, 0)
        genres = c.o(.genres); countries = c.o(.countries)
        vote = (try? c.decodeIfPresent(Double.self, forKey: .vote)) ?? 0
        voteCount = c.intLoose(.voteCount, 0)
        popularity = (try? c.decodeIfPresent(Double.self, forKey: .popularity)) ?? 0
        episodeCount = c.intLoose(.episodeCount, 0)
        episodeIds = c.o(.episodeIds)
        watchedCount = c.intLoose(.watchedCount, 0)
        seriesPct = c.intLoose(.seriesPct, 0)
        versionCount = c.intLoose(.versionCount, 0)
        versionIds = c.o(.versionIds)
        versions = c.o(.versions)
    }

    var progressRatio: Double {
        guard duration > 0, playPos > 0 else { return 0 }
        return min(1, max(0, playPos / duration))
    }
}

struct LibraryResponse: Codable {
    var items: [LibCard] = []
    var total: Int = 0
    var page: Int = 1
    var pageSize: Int = 30
    var totalPages: Int = 1
    var counts: [String: Int]?
    var strmDir: String?
    var metaPending: Bool = false
}

struct LibStatus: Codable {
    var tmdb: [String] = []
    var titles: [String] = []
    var titleYears: [String] = []
}

// MARK: - Playback

struct StreamInfo: Codable {
    var index: Int = 0
    var codecType: String?
    var codecName: String?
    var codecTag: String?
    var profile: String?
    var width: Int = 0
    var height: Int = 0
    var pixFmt: String?
    var bitDepth: Int = 0
    var fps: Double = 0
    var channels: Int = 0
    var channelLayout: String?
    var language: String?
    var title: String?
    var hdrType: String?
    var dvProfile: Int = 0
    var dvBlCompatId: Int = 0
    var colorPrimaries: String?
    var colorTransfer: String?
    var colorSpace: String?
    var colorRange: String?
}

struct ProbeInfo: Codable {
    var duration: Double = 0
    var format: String?
    var formatLong: String?
    var size: Int64 = 0
    var bitRate: Int64 = 0
    var video: StreamInfo?
    var audios: [StreamInfo]?
    var subtitles: [StreamInfo]?

    enum CodingKeys: String, CodingKey { case duration, format, formatLong, size, bitRate, video, audios, subtitles }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        duration = (try? c.decodeIfPresent(Double.self, forKey: .duration)) ?? 0
        format = c.o(.format); formatLong = c.o(.formatLong)
        size = (try? c.decodeIfPresent(Int64.self, forKey: .size)) ?? Int64(c.intLoose(.size, 0))
        bitRate = (try? c.decodeIfPresent(Int64.self, forKey: .bitRate)) ?? Int64(c.intLoose(.bitRate, 0))
        video = c.o(.video); audios = c.o(.audios); subtitles = c.o(.subtitles)
    }
}

struct EpisodeItem: Codable, Identifiable {
    var id: String = ""
    var season: Int = 0
    var episode: Int = 0
    var fileName: String = ""
    var title: String?
    var size: Int64 = 0
    var duration: Double = 0
    var playPos: Double = 0
    var label: String = ""

    enum CodingKeys: String, CodingKey { case id, season, episode, fileName, title, size, duration, playPos, label }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.strLoose(.id)
        season = c.intLoose(.season, 0); episode = c.intLoose(.episode, 0)
        fileName = c.d(.fileName, ""); title = c.o(.title)
        size = (try? c.decodeIfPresent(Int64.self, forKey: .size)) ?? Int64(c.intLoose(.size, 0))
        duration = (try? c.decodeIfPresent(Double.self, forKey: .duration)) ?? 0
        playPos = (try? c.decodeIfPresent(Double.self, forKey: .playPos)) ?? 0
        label = c.d(.label, "")
    }
}

struct IsoState: Codable {
    var path: String?
    var cached: Bool = false
    var downloading: Bool = false
    var downloaded: Int64 = 0
    var total: Int64 = 0
    var error: String?
}

struct ISOPlanRange: Codable {
    var virtualOffset: Int64 = 0
    var isoOffset: Int64 = 0
    var length: Int64 = 0
    var hole: Bool = false
}

struct ISOClientPlan: Codable {
    var version: Int = 1
    var itemId: String = ""
    var title: String = ""
    var mimeType: String = "video/mp2t"
    var size: Int64 = 0
    var isoSize: Int64 = 0
    var url: String = ""
    var userAgent: String = ""
    var refreshUrl: String = ""
    var ranges: [ISOPlanRange] = []
}

struct PlayInfo: Codable {
    var id: String = ""
    var title: String = ""
    var fileName: String = ""
    var mediaType: String = "movie"
    var season: Int = 0
    var episode: Int = 0
    var size: Int64 = 0
    var poster: String?
    var backdrop: String?
    var mode: String = "direct"
    var reason: String?
    var fallbackMode: String?
    var compatMode: String?
    var autoFallback: Bool = false
    var encoder: String?
    var encoderLabel: String?
    var quality: String?
    var iso: Bool = false
    var isoDirect: Bool = false
    var isoTitle: String?
    var isoPlanUrl: String?
    var isoState: IsoState?
    var duration: Double = 0
    var position: Double = 0
    var directUrl: String?
    var externalDirectUrl: String?
    var streamUrl: String?
    var proxyUrl: String?
    var strm: String?
    var canRelay: Bool = false
    var canDirect: Bool = true
    var playMode: String = "302"
    var versions: [LibVersion]?
    var versionCount: Int = 0
    var episodes: [EpisodeItem]?
    var prevId: String?
    var nextId: String?
    var episodeIndex: Int = -1
    var episodeCount: Int = 0
    var probe: ProbeInfo?
    var preferredAudioIndex: Int = 0
    var probePending: Bool = false
    var durationPending: Bool = false
    var hdr: String?
    var toneMap: Bool = false
    var audioDirect: Bool = false

    enum CodingKeys: String, CodingKey {
        case id, title, fileName, mediaType, season, episode, size, poster, backdrop, mode, reason
        case fallbackMode, compatMode, autoFallback, encoder, encoderLabel, quality, iso, isoDirect
        case isoTitle, isoPlanUrl, isoState, duration, position, directUrl, externalDirectUrl, streamUrl, proxyUrl
        case strm, canRelay, canDirect, playMode, versions, versionCount, episodes, prevId, nextId
        case episodeIndex, episodeCount, probe, preferredAudioIndex, probePending, durationPending
        case hdr, toneMap, audioDirect
    }

    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.strLoose(.id)
        title = c.d(.title, ""); fileName = c.d(.fileName, "")
        mediaType = c.d(.mediaType, "movie")
        season = c.intLoose(.season, 0); episode = c.intLoose(.episode, 0)
        size = (try? c.decodeIfPresent(Int64.self, forKey: .size)) ?? Int64(c.intLoose(.size, 0))
        poster = c.o(.poster); backdrop = c.o(.backdrop)
        mode = c.d(.mode, "direct"); reason = c.o(.reason)
        fallbackMode = c.o(.fallbackMode); compatMode = c.o(.compatMode)
        autoFallback = c.d(.autoFallback, false)
        encoder = c.o(.encoder); encoderLabel = c.o(.encoderLabel); quality = c.o(.quality)
        iso = c.d(.iso, false); isoDirect = c.d(.isoDirect, false); isoTitle = c.o(.isoTitle); isoPlanUrl = c.o(.isoPlanUrl); isoState = c.o(.isoState)
        duration = (try? c.decodeIfPresent(Double.self, forKey: .duration)) ?? 0
        position = (try? c.decodeIfPresent(Double.self, forKey: .position)) ?? 0
        directUrl = c.o(.directUrl); externalDirectUrl = c.o(.externalDirectUrl)
        streamUrl = c.o(.streamUrl); proxyUrl = c.o(.proxyUrl); strm = c.o(.strm)
        canRelay = c.d(.canRelay, false); canDirect = c.d(.canDirect, true); playMode = c.d(.playMode, "302")
        versions = c.o(.versions); versionCount = c.intLoose(.versionCount, 0)
        episodes = c.o(.episodes); prevId = c.o(.prevId); nextId = c.o(.nextId)
        episodeIndex = c.intLoose(.episodeIndex, -1); episodeCount = c.intLoose(.episodeCount, 0)
        probe = c.o(.probe); preferredAudioIndex = c.intLoose(.preferredAudioIndex, 0)
        probePending = c.d(.probePending, false); durationPending = c.d(.durationPending, false)
        hdr = c.o(.hdr); toneMap = c.d(.toneMap, false); audioDirect = c.d(.audioDirect, false)
    }
}

struct SubSearchResponse: Codable {
    var keyConfigured: Bool = false
    var results: [SubResult] = []
    var total: Int = 0
    var message: String?
}

struct SubTrack: Codable, Identifiable {
    var index: Int = 0
    var codec: String?
    var lang: String?
    var title: String?
    var usable: Bool = true
    var id: Int { index }

    var display: String {
        var bits: [String] = []
        if let l = lang, !l.isEmpty { bits.append(l) }
        if let t = title, !t.isEmpty { bits.append(t) }
        if bits.isEmpty, let c = codec, !c.isEmpty { bits.append(c) }
        return bits.isEmpty ? "字幕轨 \(index + 1)" : bits.joined(separator: " · ")
    }
}

struct SubTrackList: Codable {
    var tracks: [SubTrack] = []
    var probing: Bool = false
}

struct SubResult: Codable, Identifiable {
    var fileId: Int64 = 0
    var fileName: String = ""
    var release: String = ""
    var lang: String = ""
    var langLabel: String = ""
    var downloads: Int = 0
    var ratings: Double = 0
    var fps: Double = 0
    var hd: Bool = false
    var title: String?
    var year: Int = 0
    var id: Int64 { fileId }

    enum CodingKeys: String, CodingKey { case fileId, fileName, release, lang, langLabel, downloads, ratings, fps, hd, title, year }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        fileId = (try? c.decodeIfPresent(Int64.self, forKey: .fileId)) ?? Int64(c.intLoose(.fileId, 0))
        fileName = c.d(.fileName, ""); release = c.d(.release, ""); lang = c.d(.lang, ""); langLabel = c.d(.langLabel, "")
        downloads = c.intLoose(.downloads, 0)
        ratings = (try? c.decodeIfPresent(Double.self, forKey: .ratings)) ?? 0
        fps = (try? c.decodeIfPresent(Double.self, forKey: .fps)) ?? 0
        hd = c.d(.hd, false); title = c.o(.title); year = c.intLoose(.year, 0)
    }
}

struct SubtitleData: Codable {
    var fileName: String = ""
    var data: String = ""
    var remaining: Int = 0
    var cached: Bool = false
}

// MARK: - AutoPlan / Logs / Accounts / About / 115

struct AutoPlanHistoryItem: Codable {
    var title: String = ""
    var ruleName: String = ""
    var action: String = ""
    var reason: String = ""
    var resourceId: Int = 0
    var kind: String?
    var priority: String?
    var at: String?
}

struct AutoPlanStatus: Codable {
    var running: Bool = false
    var stage: String?
    var current: String?
    var scanRules: Int = 0
    var scanRuleTotal: Int = 0
    var queueLen: Int = 0
    var total: Int = 0
    var processed: Int = 0
    var lastRunAt: String?
    var nextRunAt: String?
    var lastResult: String?
    var scanned: Int = 0
    var transferred: Int = 0
    var skipped: Int = 0
    var failed: Int = 0
    var cachedSkip: Int = 0
    var history: [AutoPlanHistoryItem] = []
}

struct AutoPlanGet: Codable {
    var config: AutoPlanConfig = AutoPlanConfig()
    var status: AutoPlanStatus = AutoPlanStatus()
    var seenCount: Int = 0
}

struct LogRow: Codable, Identifiable {
    var id: Int64 = 0
    var time: String?
    var level: String?
    var category: String?
    var message: String?
    var requestId: String?
    var method: String?
    var path: String?
    var status: Int = 0
    var durationMs: Int64 = 0
    var ip: String?
    var error: String?
    var trace: String?

    enum CodingKeys: String, CodingKey {
        case id, time, level, category, message, requestId, method, path, status, durationMs, ip, error, trace
    }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = (try? c.decodeIfPresent(Int64.self, forKey: .id)) ?? Int64(c.intLoose(.id, 0))
        time = c.o(.time); level = c.o(.level); category = c.o(.category); message = c.o(.message)
        requestId = c.o(.requestId); method = c.o(.method); path = c.o(.path)
        status = c.intLoose(.status, 0)
        durationMs = (try? c.decodeIfPresent(Int64.self, forKey: .durationMs)) ?? Int64(c.intLoose(.durationMs, 0))
        ip = c.o(.ip); error = c.o(.error); trace = c.o(.trace)
    }
}

struct LogStats: Codable {
    var total: Int = 0
    var byLevel: [String: Int]?
    var byCategory: [String: Int]?
    var error24h: Int = 0
    var requests24h: Int = 0
    var avgMs24h: Int64 = 0
}

struct LogFileInfo: Codable {
    var name: String = ""
    var size: Int64 = 0
    var modifiedAt: String?

    enum CodingKeys: String, CodingKey { case name, size, modifiedAt }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        name = c.d(.name, "")
        size = (try? c.decodeIfPresent(Int64.self, forKey: .size)) ?? Int64(c.intLoose(.size, 0))
        modifiedAt = c.o(.modifiedAt)
    }
}

struct LogFiles: Codable {
    var enabled: Bool = false
    var dir: String = ""
    var totalBytes: Int64 = 0
    var fileCount: Int = 0
    var files: [LogFileInfo] = []
}

struct LogConfig: Codable {
    var level: String = "info"
    var console: Bool = true
    var file: Bool = true
    var retainDays: Int = 30
    var maxFileMB: Int = 20
    var maxRecords: Int = 20000
}

struct LogsResponse: Codable {
    var items: [LogRow] = []
    var total: Int = 0
    var limit: Int = 50
    var offset: Int = 0
    var stats: LogStats = LogStats()
    var files: LogFiles = LogFiles()
    var config: LogConfig = LogConfig()
}

struct AccountList: Codable {
    var users: [UserView] = []
    var selfId: String = ""
}

struct DatabaseStats: Codable {
    var engine: String = "SQLite"
    var path: String = ""
    var sizeBytes: Int64 = 0
    var libraryCount: Int = 0
    var transferCount: Int = 0
    var schemaVersion: Int = 0
    var journalMode: String = "WAL"

    enum CodingKeys: String, CodingKey { case engine, path, sizeBytes, libraryCount, transferCount, schemaVersion, journalMode }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        engine = c.d(.engine, "SQLite"); path = c.d(.path, "")
        sizeBytes = (try? c.decodeIfPresent(Int64.self, forKey: .sizeBytes)) ?? Int64(c.intLoose(.sizeBytes, 0))
        libraryCount = c.intLoose(.libraryCount, 0); transferCount = c.intLoose(.transferCount, 0)
        schemaVersion = c.intLoose(.schemaVersion, 0); journalMode = c.d(.journalMode, "WAL")
    }
}

struct TransferRecord: Codable, Identifiable {
    var id: Int64 = 0
    var kind: String?
    var title: String?
    var mediaType: String?
    var category: String?
    var panPath: String?
    var status: String?
    var itemCount: Int = 0
    var message: String?
    var createdAt: String?

    enum CodingKeys: String, CodingKey { case id, kind, title, mediaType, category, panPath, status, itemCount, message, createdAt }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = (try? c.decodeIfPresent(Int64.self, forKey: .id)) ?? Int64(c.intLoose(.id, 0))
        kind = c.o(.kind); title = c.o(.title); mediaType = c.o(.mediaType); category = c.o(.category)
        panPath = c.o(.panPath); status = c.o(.status); itemCount = c.intLoose(.itemCount, 0)
        message = c.o(.message); createdAt = c.o(.createdAt)
    }
}

struct AboutInfo: Codable {
    var version: String = ""
    var goVersion: String = ""
    var platform: String = ""
    var repo: String = "https://github.com/cvpia/MetaStream"
    var database: DatabaseStats = DatabaseStats()
    var mount: String = "MetaStream"
    var categoryMode: String = "moviepilot"
    var strmDir: String = ""
    var libraryCount: Int = 0
    var recentTransfers: [TransferRecord] = []

    enum CodingKeys: String, CodingKey {
        case version, goVersion, platform, repo, database, mount, categoryMode, strmDir, libraryCount, recentTransfers
    }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        version = c.d(.version, ""); goVersion = c.d(.goVersion, ""); platform = c.d(.platform, "")
        repo = c.d(.repo, "https://github.com/cvpia/MetaStream")
        database = (try? c.decode(DatabaseStats.self, forKey: .database)) ?? DatabaseStats()
        mount = c.d(.mount, "MetaStream"); categoryMode = c.d(.categoryMode, "moviepilot")
        strmDir = c.d(.strmDir, ""); libraryCount = c.intLoose(.libraryCount, 0)
        recentTransfers = (try? c.decodeIfPresent([TransferRecord].self, forKey: .recentTransfers)) ?? []
    }
}

struct UpdateInfo: Codable {
    var current: String?
    var latest: String?
    var hasUpdate: Bool?
    var publishedAt: String?
    var releaseName: String?
    var notes: String?
    var htmlUrl: String?
    var checkedAt: String?
    var error: String?
    var checkEnabled: Bool?
    var repo: String?
}

struct QRChannel: Codable {
    var key: String = ""
    var label: String = ""
}

struct QRChannels: Codable {
    var channels: [QRChannel] = []
}

struct QRStart: Codable {
    var uid: String = ""
    var app: String = ""
    var image: String = ""
    var qrcode: String = ""
    var channels: [QRChannel] = []
}

struct QRStatus: Codable {
    var status: Int = 0
    var msg: String?
    var done: Bool = false
    var cookieSaved: Bool = false
    var retry: Bool = false
    var account: Account115?
}

struct AccountResponse: Codable {
    var account: Account115?
    var stale: Bool = false
    var warning: String?
}

struct TMDBCheck: Codable {
    var ok: Bool = false
    var latencyMs: Int64 = 0
    var message: String?
    var error: String?

    enum CodingKeys: String, CodingKey { case ok, latencyMs, message, error }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ok = c.d(.ok, false)
        latencyMs = (try? c.decodeIfPresent(Int64.self, forKey: .latencyMs)) ?? Int64(c.intLoose(.latencyMs, 0))
        message = c.o(.message); error = c.o(.error)
    }
}

struct OrganizeResult: Codable {
    var ok: Bool = false
    var updated: Int = 0
    var root: String = ""
}

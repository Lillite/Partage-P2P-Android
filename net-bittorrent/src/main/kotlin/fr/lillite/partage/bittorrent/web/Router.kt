package fr.lillite.partage.bittorrent.web

/** One route (LE-2): its methods, its path (or path prefix), the right it needs. */
class Route(
    val methods: Set<String>,
    val path: String,
    val right: Right,
    val prefix: Boolean = false,
    /** LE-35: answered to an address outside the allowed networks too (the route checks it itself). */
    val outside: Boolean = false,
    val handler: (HttpRequest, Caller?) -> HttpResponse,
)

/** Finds the route of a request: 404 when no path matches, 405 when the path exists for other methods. */
class Router(routes: List<Route>) {
    private val exact = routes.filter { !it.prefix }.groupBy { it.path }
    private val prefixes = routes.filter { it.prefix }.sortedByDescending { it.path.length }

    val all: List<Route> = routes

    sealed interface Match {
        data class Found(val route: Route) : Match
        data class WrongMethod(val allowed: Set<String>) : Match
        data object Missing : Match
    }

    fun match(method: String, path: String): Match {
        val candidates = exact[path] ?: prefixes.filter { path.startsWith(it.path) }.takeIf { it.isNotEmpty() }?.let { list ->
            list.filter { it.path == list.first().path }
        } ?: return Match.Missing
        // HEAD is answered by the GET route, without the body
        val m = if (method == "HEAD") "GET" else method
        candidates.firstOrNull { m in it.methods }?.let { return Match.Found(it) }
        return Match.WrongMethod(candidates.flatMap { it.methods }.toSet() + if (candidates.any { "GET" in it.methods }) setOf("HEAD") else emptySet())
    }

    companion object {
        val GET = setOf("GET")
        val POST = setOf("POST")
        val GET_POST = setOf("GET", "POST")
    }
}

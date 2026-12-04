package no.nav.helsearbeidsgiver.brreg

import io.ktor.client.call.body
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.ServerResponseException
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import no.nav.helsearbeidsgiver.utils.cache.LocalCache
import no.nav.helsearbeidsgiver.utils.wrapper.Orgnr
import org.slf4j.LoggerFactory
import java.io.IOException
import kotlin.collections.joinToString
import kotlin.coroutines.cancellation.CancellationException

class BrregClient(
    url: String,
    cacheConfig: LocalCache.Config,
) {
    private val flereOrgnrUrl = url.trimEnd('/') + "?size=100&"
    private val enkeltOrgnrUrl = url.trimEnd('/') + "/"
    private val httpClient = createHttpClient()
    private val cache = LocalCache<Organisasjon>(cacheConfig)
    private val logger = LoggerFactory.getLogger(BrregClient::class.java)

    suspend fun hentOrganisasjonNavn(orgnr: Set<String>): Map<Orgnr, String> =
        hentOrganisasjoner(orgnr)
            .mapKeys { Orgnr(it.key) }
            .mapValues { it.value.navn }

    /*
    NB: Bruker ikke cache!
     */
    suspend fun hentOrganisasjonNavnEllerKastExceptionHvisSlettet(orgnr: String): String {
        val organisasjon =
            try {
                httpClient
                    .get(enkeltOrgnrUrl + orgnr)
                    .body<Organisasjon>()
            } catch (e: Exception) {
                logger.warn("Feil ved henting av organisasjon $orgnr", e)
                when (e) {
                    is ServerResponseException -> {
                        logger.error("Http-kode: " + e.response.status)
                    }

                    is CancellationException -> {
                        throw e
                    }
                }
                throw IOException("Feil ved henting av organisasjon $orgnr", e)
            }
        if (
            organisasjon.slettedato.isNullOrBlank()
        ) {
            return organisasjon.navn
        } else {
            throw OrgErSlettetException(orgnr)
        }
    }

    suspend fun erOrganisasjon(orgnr: String): Boolean =
        hentOrganisasjoner(setOf(orgnr))
            .values
            .firstOrNull()
            // Kompilatoren mener at 'let' er redundant. Den lyver.
            ?.let { it.slettedato.isNullOrEmpty() }
            ?: false

    private suspend fun hentOrganisasjoner(orgnr: Set<String>): Map<String, Organisasjon> =
        cache.getOrPut(orgnr) {
            val organisasjoner =
                try {
                    val orgnrKommaSeparert = orgnr.joinToString(separator = ",")
                    httpClient
                        .get(flereOrgnrUrl + "organisasjonsnummer=$orgnrKommaSeparert")
                        .body<Respons>()
                        ._embedded
                        ?.underenheter
                        .orEmpty()
                } catch (e: ClientRequestException) {
                    if (e.response.status == HttpStatusCode.NotFound) {
                        emptyList()
                    } else {
                        throw e
                    }
                }

            organisasjoner.associateBy { it.organisasjonsnummer }
        }
}

@Serializable
private data class Respons(
    val _embedded: Organisasjoner? = null,
)

@Serializable
private data class Organisasjoner(
    val underenheter: List<Organisasjon>? = null,
)

@Serializable
private data class Organisasjon(
    val navn: String,
    val organisasjonsnummer: String,
    val slettedato: String? = null,
)

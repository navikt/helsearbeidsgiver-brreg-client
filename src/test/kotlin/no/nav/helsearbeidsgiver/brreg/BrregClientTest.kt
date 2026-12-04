package no.nav.helsearbeidsgiver.brreg

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.testCoroutineScheduler
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.ServerResponseException
import io.ktor.http.HttpStatusCode
import io.mockk.every
import kotlinx.coroutines.CancellationException
import no.nav.helsearbeidsgiver.utils.cache.LocalCache
import no.nav.helsearbeidsgiver.utils.test.mock.mockStatic
import no.nav.helsearbeidsgiver.utils.test.resource.readResource
import no.nav.helsearbeidsgiver.utils.wrapper.Orgnr
import java.io.IOException
import kotlin.time.Duration

private const val ORGNR_1 = "115232541"
private const val ORGNR_2 = "609959703"
private const val ORGNR_3 = "530940357"
private const val ORGNR_SLETTET = "419741485"

private val orgMedNavnJson = "orgMedNavn.json".readResource()
private val orgSlettetJson = "orgSlettet.json".readResource()
private val enkelOrgJson = "enkelOrg.json".readResource()
private val slettetJson = "slettetOrg.json".readResource()

class BrregClientTest :
    FunSpec({

        context(BrregClient::hentOrganisasjonNavnEllerKastExceptionHvisSlettet.name) {
            coroutineTestScope = true
            test("henter OK") {
                mockBrregClient(HttpStatusCode.OK to enkelOrgJson)
                    .hentOrganisasjonNavnEllerKastExceptionHvisSlettet(ORGNR_1) shouldBe "Min Organisasjon"
            }
            test("Slettet firma gir OrgErSlettetException") {
                shouldThrowExactly<OrgErSlettetException> {
                    mockBrregClient(HttpStatusCode.OK to slettetJson)
                        .hentOrganisasjonNavnEllerKastExceptionHvisSlettet(ORGNR_SLETTET)
                }
            }
            test("Serverfeil kaster IOexception videre") {
                val mockBrregClient =
                    mockBrregClient(
                        HttpStatusCode.InternalServerError to "",
                        HttpStatusCode.InternalServerError to "",
                        HttpStatusCode.InternalServerError to "",
                        HttpStatusCode.InternalServerError to "",
                        HttpStatusCode.InternalServerError to "",
                        HttpStatusCode.InternalServerError to "",
                    )
                val exception =
                    shouldThrowExactly<IOException> {
                        mockBrregClient
                            .hentOrganisasjonNavnEllerKastExceptionHvisSlettet(ORGNR_1)
                    }

                exception.cause
                    .shouldBeInstanceOf<ServerResponseException>()
                    .response.status shouldBe HttpStatusCode.InternalServerError
            }
            test("Klientfeil kaster IOexception videre") {
                val exception =
                    shouldThrowExactly<IOException> {
                        mockBrregClient(HttpStatusCode.NotFound to "Uffda, noe gikk galt")
                            .hentOrganisasjonNavnEllerKastExceptionHvisSlettet(ORGNR_SLETTET)
                    }

                exception.cause
                    .shouldBeInstanceOf<ClientRequestException>()
                    .response.status shouldBe HttpStatusCode.NotFound
            }
            test("CancellationException kaster bare videre") {
                val cancellation = CancellationException("Avbrutt")

                // må overstyre vanlig mock for å kunne treffe cancellation
                val engine = MockEngine { throw cancellation }
                val httpClient = HttpClient(engine) { configure() }

                try {
                    val client =
                        mockStatic(::createHttpClient) {
                            every { createHttpClient() } returns httpClient
                            BrregClient(
                                url = "https://example.test/underenheter",
                                cacheConfig = LocalCache.Config(Duration.ZERO, 1),
                            )
                        }

                    val exception =
                        shouldThrowExactly<CancellationException> {
                            client.hentOrganisasjonNavnEllerKastExceptionHvisSlettet(ORGNR_1)
                        }

                    exception shouldBe cancellation
                } finally {
                    httpClient.close()
                }
            }
            test("200 OK med Ugyldig JSON kaster IOexception videre") {
                shouldThrowExactly<IOException> {
                    mockBrregClient(HttpStatusCode.OK to "Ikke json som jeg forventet")
                        .hentOrganisasjonNavnEllerKastExceptionHvisSlettet(ORGNR_SLETTET)
                }
            }
        }
        context(BrregClient::hentOrganisasjonNavn.name) {
            test("henter organisasjonsnavn") {
                val navnByOrgnr =
                    mockBrregClient(HttpStatusCode.OK to orgMedNavnJson)
                        .hentOrganisasjonNavn(setOf(ORGNR_1, ORGNR_2, ORGNR_3))

                navnByOrgnr shouldContainExactly
                    mapOf(
                        Orgnr(ORGNR_1) to "Kopper og krus AS",
                        Orgnr(ORGNR_2) to "Boller og brus AS",
                        Orgnr(ORGNR_3) to "Gråstein og grus AS",
                    )
            }

            // Skal ikke få 404 ved bruk av nytt kall, men beholder foreløpig
            test("gir 'null' ved HTTP-status '404 Not Found'") {
                mockBrregClient(HttpStatusCode.NotFound to "")
                    .hentOrganisasjonNavn(setOf(ORGNR_1, ORGNR_2, ORGNR_3))
                    .shouldBeEmpty()
            }

            test("gir 'null' dersom organisasjon ikke er tilstede i respons") {
                mockBrregClient(HttpStatusCode.OK to "{}")
                    .hentOrganisasjonNavn(setOf(ORGNR_1, ORGNR_2, ORGNR_3))
                    .shouldBeEmpty()
            }
        }

        context(BrregClient::erOrganisasjon.name) {
            test("organisasjon uten slettedato bekrefter eksistens") {
                mockBrregClient(HttpStatusCode.OK to orgMedNavnJson)
                    .erOrganisasjon(ORGNR_3)
                    .shouldBeTrue()
            }

            test("organisasjon med slettedato avkrefter eksistens") {
                mockBrregClient(HttpStatusCode.OK to orgSlettetJson)
                    .erOrganisasjon(ORGNR_SLETTET)
                    .shouldBeFalse()
            }

            // Skal ikke få 404 ved bruk av nytt kall, men beholder foreløpig
            test("organisasjon avkreftes eksistens ved HTTP-status '404 Not Found'") {
                mockBrregClient(HttpStatusCode.NotFound to "")
                    .erOrganisasjon(ORGNR_3)
                    .shouldBeFalse()
            }
        }

        listOf<Pair<String, suspend BrregClient.() -> Unit>>(
            BrregClient::hentOrganisasjonNavn.name to { hentOrganisasjonNavn(setOf(ORGNR_1, ORGNR_2, ORGNR_3)) },
            BrregClient::erOrganisasjon.name to { erOrganisasjon(ORGNR_3) },
        ).forEach { (testFnName, testFn) ->
            context(testFnName) {
                // Unngår venting på delay-funksjonen
                coroutineTestScope = true

                test("feiler ved 4xx-feil utenom 404") {
                    val mockBrregClient = mockBrregClient(HttpStatusCode.BadRequest to "")

                    val e =
                        shouldThrowExactly<ClientRequestException> {
                            mockBrregClient.testFn()
                        }

                    e.response.status shouldBe HttpStatusCode.BadRequest
                }

                test("lykkes ved færre 5xx-feil enn max retries (5)") {
                    val mockBrregClient =
                        mockBrregClient(
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.OK to orgMedNavnJson,
                        )

                    shouldNotThrowAny {
                        mockBrregClient.testFn()
                    }
                }

                test("feiler ved flere 5xx-feil enn max retries (5)") {
                    val mockBrregClient =
                        mockBrregClient(
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.InternalServerError to "",
                            HttpStatusCode.InternalServerError to "",
                        )

                    val e =
                        shouldThrowExactly<ServerResponseException> {
                            mockBrregClient.testFn()
                        }

                    e.response.status shouldBe HttpStatusCode.InternalServerError
                }

                test("kall feiler og prøver på nytt ved timeout") {
                    val mockBrregClient =
                        mockBrregClient(
                            HttpStatusCode.OK to "timeout",
                            HttpStatusCode.OK to "timeout",
                            HttpStatusCode.OK to "timeout",
                            HttpStatusCode.OK to "timeout",
                            HttpStatusCode.OK to "timeout",
                            HttpStatusCode.OK to orgMedNavnJson,
                            scheduler = testCoroutineScheduler,
                        )

                    shouldNotThrowAny {
                        mockBrregClient.testFn()
                    }
                }
            }
        }
    })

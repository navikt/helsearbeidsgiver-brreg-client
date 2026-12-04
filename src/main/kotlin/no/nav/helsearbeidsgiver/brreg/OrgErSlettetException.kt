package no.nav.helsearbeidsgiver.brreg

class OrgErSlettetException(
    orgnr: String,
) : RuntimeException("Organisasjon $orgnr er slettet")

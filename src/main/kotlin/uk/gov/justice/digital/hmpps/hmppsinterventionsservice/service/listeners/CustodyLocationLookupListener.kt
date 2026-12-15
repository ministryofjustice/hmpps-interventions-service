package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.listeners

import com.microsoft.applicationinsights.TelemetryClient
import org.springframework.context.ApplicationListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import reactor.core.publisher.Mono
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.events.ReferralEvent
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.events.ReferralEventType
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.PersonCurrentLocationType
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.repository.ReferralLocationRepository
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.CommunityAPIOffenderService
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.Prisoner
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.PrisonerOffenderSearchService
import java.util.UUID

@Service
class CustodyLocationLookupListener(
  val communityAPIOffenderService: CommunityAPIOffenderService,
  val prisonerOffenderSearchService: PrisonerOffenderSearchService,
  val custodyLocationWriter: CustodyLocationWriter,
  val telemetryClient: TelemetryClient,
) : ApplicationListener<ReferralEvent> {
  override fun onApplicationEvent(event: ReferralEvent) {
    if (event.type != ReferralEventType.SENT || event.referral.referralLocation?.type != PersonCurrentLocationType.CUSTODY
    ) {
      return
    }
    val eventName = "CustodyLocationLookup"
    var errorProperties: Map<String, String> = emptyMap()
    val serviceUserCRN = event.referral.serviceUserCRN
    val referralId = event.referral.id

    val offenderNomsId = communityAPIOffenderService.getOffenderIdentifiers(serviceUserCRN)
      .onErrorResume { e: Throwable ->
        errorProperties = mapOf("result" to "noms lookup failed", "exception" to e.toString(), "crn" to serviceUserCRN)
        Mono.empty()
      }
      .block()?.primaryIdentifiers?.nomsNumber

    if (offenderNomsId == null) {
      if (errorProperties.isEmpty()) {
        telemetryClient.trackEvent(eventName, mapOf("result" to "noms not found", "crn" to serviceUserCRN), null)
      } else {
        telemetryClient.trackEvent(eventName, errorProperties, null)
      }
      return
    }

    val prisoner = prisonerOffenderSearchService.getPrisonerById(offenderNomsId)
      .onErrorResume { e: Throwable ->
        errorProperties = mapOf("result" to "prisoner search failed", "exception" to e.toString(), "crn" to serviceUserCRN)
        Mono.empty()
      }
      .block()

    if (prisoner == null) {
      if (errorProperties.isEmpty()) {
        telemetryClient.trackEvent(eventName, mapOf("result" to "prisoner not found", "noms" to offenderNomsId, "crn" to serviceUserCRN), null)
      } else {
        telemetryClient.trackEvent(eventName, errorProperties, null)
      }
      return
    }

    custodyLocationWriter.update(referralId, prisoner)?.let { matches ->
      telemetryClient.trackEvent(
        eventName,
        mapOf("result" to if (matches) "match" else "no match", "crn" to serviceUserCRN),
        null,
      )
    }
  }
}

@Service
class CustodyLocationWriter(private val referralLocationRepository: ReferralLocationRepository) {
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  fun update(referralId: UUID, prisoner: Prisoner): Boolean? {
    val location = referralLocationRepository.findByReferralId(referralId) ?: return null
    location.nomisPrisonId = prisoner.prisonId
    location.nomisReleaseDate = prisoner.releaseDate
    location.nomisConfirmedReleaseDate = prisoner.confirmedReleaseDate
    location.nomisNonDtoReleaseDate = prisoner.nonDtoReleaseDate
    location.nomisAutomaticReleaseDate = prisoner.automaticReleaseDate
    location.nomisPostRecallReleaseDate = prisoner.postRecallReleaseDate
    location.nomisConditionalReleaseDate = prisoner.conditionalReleaseDate
    location.nomisActualParoleDate = prisoner.actualParoleDate
    location.nomisDischargeDate = prisoner.dischargeDate
    referralLocationRepository.save(location)
    return location.nomisPrisonId == location.prisonId
  }
}

package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.dto.ProbationCaseReferralDTO
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.dto.ProbationCaseReferralSnapshot
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.Appointment
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.AuthUser
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.Referral
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.repository.ReferralRepository

@Service
class ProbationCaseService(
  val referralRepository: ReferralRepository,
  val referralService: ReferralService,
  val hmppsAuthService: HMPPSAuthService,
  val deliverySessionService: DeliverySessionService,
  val referralLoader: ProbationCaseReferralLoader,
) {

  fun getProbationCaseDetails(
    crn: String,
  ): List<ProbationCaseReferralDTO> {
    val sentReferrals = referralLoader.load(crn)
    val probationCaseDetails: MutableList<ProbationCaseReferralDTO> = mutableListOf()
    val userDetails = mutableMapOf<Pair<String, String>, UserDetail>()
    fun getUserDetail(user: AuthUser): UserDetail = userDetails.getOrPut(user.userName to user.authSource) {
      hmppsAuthService.getUserDetail(user)
    }

    sentReferrals.forEach { referral ->
      val responsibleOfficer = referralService.getResponsibleProbationPractitioner(referral.crn, referral.sentBy, referral.createdBy, ::getUserDetail)
      val referringOfficerDetails = getUserDetail(referral.createdBy)
      val serviceProviderUser = referral.currentAssignee?.let(::getUserDetail)
      probationCaseDetails.add(
        ProbationCaseReferralDTO.from(
          referral,
          responsibleOfficer,
          serviceProviderUser,
          referringOfficerDetails,
        ),
      )
    }

    return probationCaseDetails
  }

  @Transactional
  fun getAppointmentLocationDetails(crn: String): List<ReferralAppointmentLocationDetails> {
    val sentReferrals = referralRepository.findByServiceUserCRN(crn)
    return sentReferrals.map {
      val deliverySessions = deliverySessionService.getSessions(it.id)
      val appointments = deliverySessions.flatMap { ds -> ds.appointments }
      ReferralAppointmentLocationDetails(it, appointments)
    }
  }
}

@Service
class ProbationCaseReferralLoader(private val referralRepository: ReferralRepository) {
  @Transactional(readOnly = true)
  fun load(crn: String): List<ProbationCaseReferralSnapshot> = referralRepository.findByServiceUserCRN(crn).map(ProbationCaseReferralSnapshot::from)
}

data class ReferralAppointmentLocationDetails(
  val referral: Referral,
  val appointments: List<Appointment>,
)

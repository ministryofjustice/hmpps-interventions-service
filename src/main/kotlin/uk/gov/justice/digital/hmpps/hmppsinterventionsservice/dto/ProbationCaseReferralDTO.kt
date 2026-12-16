package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.dto

import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.AuthUser
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.DraftReferral
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.Referral
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.ResponsibleProbationPractitioner
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.UserDetail
import java.time.OffsetDateTime

data class ProbationCaseReferralDTO(
  val id: String,
  val referenceNumber: String?,
  val serviceCategories: List<String>?,
  val contractType: String,
  val referralCreatedAt: OffsetDateTime?,
  val referralSentAt: OffsetDateTime?,
  val referralConcludedAt: OffsetDateTime?,
  val interventionTitle: String,
  val referringOfficer: String,
  val responsibleOfficer: String?,
  val serviceProviderUser: String?,
  val serviceProviderLocation: String?,
  val serviceProviderName: String?,
  val isDraft: Boolean,
) {
  companion object {
    fun from(referral: Referral, responsibleOfficer: ResponsibleProbationPractitioner, serviceProviderUser: UserDetail?, referringOfficer: UserDetail): ProbationCaseReferralDTO = from(ProbationCaseReferralSnapshot.from(referral), responsibleOfficer, serviceProviderUser, referringOfficer)

    fun from(referral: ProbationCaseReferralSnapshot, responsibleOfficer: ResponsibleProbationPractitioner, serviceProviderUser: UserDetail?, referringOfficer: UserDetail): ProbationCaseReferralDTO = ProbationCaseReferralDTO(
      id = referral.id,
      referenceNumber = referral.referenceNumber,
      serviceCategories = referral.serviceCategories,
      contractType = referral.contractType,
      referralCreatedAt = referral.createdAt,
      referralSentAt = referral.sentAt,
      referralConcludedAt = referral.concludedAt,
      interventionTitle = referral.interventionTitle,
      referringOfficer = "${referringOfficer.firstName} ${referringOfficer.lastName}",
      responsibleOfficer = "${responsibleOfficer.firstName} ${responsibleOfficer.lastName}",
      serviceProviderUser = serviceProviderUser?.let { "${serviceProviderUser.firstName} ${serviceProviderUser.lastName}" },
      serviceProviderLocation = referral.serviceProviderLocation,
      serviceProviderName = referral.serviceProviderName,
      isDraft = false,
    )

    fun from(referral: DraftReferral, referringOfficer: UserDetail): ProbationCaseReferralDTO = ProbationCaseReferralDTO(
      id = referral.id.toString(),
      referenceNumber = null,
      serviceCategories = referral.selectedServiceCategories?.map { it.name },
      contractType = referral.intervention.dynamicFrameworkContract.contractType.name,
      referralCreatedAt = referral.createdAt,
      referralConcludedAt = null,
      referralSentAt = null,
      interventionTitle = referral.intervention.title,
      referringOfficer = "${referringOfficer.firstName} ${referringOfficer.lastName}",
      responsibleOfficer = null,
      serviceProviderUser = null,
      serviceProviderLocation = null,
      serviceProviderName = null,
      isDraft = true,
    )
  }
}

data class ProbationCaseReferralSnapshot(
  val id: String,
  val referenceNumber: String?,
  val serviceCategories: List<String>?,
  val contractType: String,
  val createdAt: OffsetDateTime,
  val sentAt: OffsetDateTime?,
  val concludedAt: OffsetDateTime?,
  val interventionTitle: String,
  val serviceProviderLocation: String?,
  val serviceProviderName: String,
  val crn: String,
  val createdBy: AuthUser,
  val sentBy: AuthUser?,
  val currentAssignee: AuthUser?,
) {
  companion object {
    fun from(referral: Referral): ProbationCaseReferralSnapshot {
      val contract = referral.intervention.dynamicFrameworkContract
      return ProbationCaseReferralSnapshot(
        id = referral.id.toString(),
        referenceNumber = referral.referenceNumber,
        serviceCategories = referral.selectedServiceCategories?.map { it.name },
        contractType = contract.contractType.name,
        createdAt = referral.createdAt,
        sentAt = referral.sentAt,
        concludedAt = referral.concludedAt,
        interventionTitle = referral.intervention.title,
        serviceProviderLocation = if (contract.pccRegion != null) contract.pccRegion?.name else contract.npsRegion!!.name,
        serviceProviderName = contract.primeProvider.name,
        crn = referral.serviceUserCRN,
        createdBy = referral.createdBy.copy(),
        sentBy = referral.sentBy?.copy(),
        currentAssignee = referral.currentAssignee?.copy(),
      )
    }
  }
}

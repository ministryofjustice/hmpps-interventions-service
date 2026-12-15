package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.notifications

import org.hibernate.Hibernate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.authorization.ReferralAccessChecker
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.events.initializeReferral
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.AuthUser
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.Referral
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.repository.ReferralRepository
import java.util.UUID

@Service
class CaseNoteReferralService(
  private val loader: CaseNoteReferralLoader,
  private val accessChecker: ReferralAccessChecker,
) {
  fun getSentReferralForUser(id: UUID, user: AuthUser): Referral? = loader.load(id)?.also {
    accessChecker.forUser(it, user)
  }
}

@Service
class CaseNoteReferralLoader(private val referralRepository: ReferralRepository) {
  @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
  fun load(id: UUID): Referral? = referralRepository.findByIdAndSentAtIsNotNull(id)?.also {
    initializeReferral(it)
    Hibernate.initialize(it.intervention.dynamicFrameworkContract.subcontractorProviders)
  }
}

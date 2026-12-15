package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.events

import jakarta.persistence.EntityManager
import org.hibernate.Hibernate
import org.springframework.context.ApplicationEvent
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.Referral

@Component
class EntityEventDispatcher(private val loader: EntityEventLoader) {
  // Caller-runs can invoke this during the publisher's afterCommit callback.
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  fun dispatch(event: EntityEvent, listener: (ApplicationEvent) -> Unit) {
    listener(loader.load(event))
  }
}

@Component
class EntityEventLoader(private val entityManager: EntityManager) {
  @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
  fun load(event: EntityEvent): ApplicationEvent {
    val loaded = event.reloadIn(entityManager)
    when (loaded) {
      is ReferralEvent -> initializeReferral(loaded.referral)
      is ReferralEndingEvent -> initializeReferral(loaded.referral)
      is ReferralConcludedEvent -> initializeReferral(loaded.referral)
      is ActionPlanEvent -> {
        Hibernate.initialize(loaded.actionPlan.referral)
        initializeReferral(loaded.actionPlan.referral)
        Hibernate.initialize(loaded.actionPlan.submittedBy)
        Hibernate.initialize(loaded.actionPlan.approvedBy)
      }
      is AppointmentEvent -> {
        Hibernate.initialize(loaded.appointment.referral)
        initializeReferral(loaded.appointment.referral)
        Hibernate.initialize(loaded.appointment.appointmentFeedbackSubmittedBy)
      }
      is EndOfServiceReportEvent -> {
        Hibernate.initialize(loaded.endOfServiceReport.referral)
        initializeReferral(loaded.endOfServiceReport.referral)
        Hibernate.initialize(loaded.endOfServiceReport.submittedBy)
      }
      is CreateCaseNoteEvent -> Hibernate.initialize(loaded.sentBy)
      else -> error("Unsupported entity event ${loaded.javaClass.name}")
    }
    return loaded
  }
}

internal fun initializeReferral(referral: Referral) {
  Hibernate.initialize(referral.intervention)
  Hibernate.initialize(referral.intervention.dynamicFrameworkContract)
  Hibernate.initialize(referral.intervention.dynamicFrameworkContract.contractType)
  Hibernate.initialize(referral.intervention.dynamicFrameworkContract.primeProvider)
  Hibernate.initialize(referral.assignments)
  referral.assignments.forEach {
    Hibernate.initialize(it.assignedTo)
    Hibernate.initialize(it.assignedBy)
  }
  Hibernate.initialize(referral.serviceUserData)
  Hibernate.initialize(referral.referralLocation)
  Hibernate.initialize(referral.sentBy)
  Hibernate.initialize(referral.createdBy)
  Hibernate.initialize(referral.endRequestedBy)
}

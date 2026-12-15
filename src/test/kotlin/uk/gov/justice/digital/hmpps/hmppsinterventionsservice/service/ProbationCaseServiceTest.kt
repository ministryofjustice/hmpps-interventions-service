package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.dto.ProbationCaseReferralDTO
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.AuthUser
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.repository.ReferralRepository
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.AssignmentsFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.DeliverySessionFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.ReferralFactory
import java.time.OffsetDateTime

internal class ProbationCaseServiceTest {
  private val referralRepository: ReferralRepository = mock()
  private val referralService: ReferralService = mock()
  private val hmppsAuthService: HMPPSAuthService = mock()
  private val deliverySessionService: DeliverySessionService = mock()
  private val deliverySessionFactory = DeliverySessionFactory()

  private val referralFactory = ReferralFactory()

  private val probationCaseService = ProbationCaseService(
    referralRepository,
    referralService,
    hmppsAuthService,
    deliverySessionService,
    ProbationCaseReferralLoader(referralRepository),
  )

  @Test
  fun `returns correct referral information`() {
    val crn = "X123456"
    val referral = referralFactory.createAssigned(serviceUserCRN = crn)
    referralFactory.createAssigned(serviceUserCRN = "ABC123")

    val responsibleOfficer = ResponsibleProbationPractitioner(firstName = "responsible", lastName = "practitioner", email = "aa", deliusStaffCode = "aa", authUser = null)
    val referringOfficerDetails = UserDetail(firstName = "referring", lastName = "officer", email = "aaa")
    val serviceProviderUser = UserDetail(firstName = "service", lastName = "provider", email = "aaa")

    whenever(referralRepository.findByServiceUserCRN(crn)).thenReturn(listOf(referral))
    whenever(referralService.getResponsibleProbationPractitioner(eq(crn), eq(referral.sentBy), eq(referral.createdBy), any())).thenReturn(responsibleOfficer)
    whenever(hmppsAuthService.getUserDetail(referral.createdBy)).thenReturn(referringOfficerDetails)
    whenever(hmppsAuthService.getUserDetail(referral.currentAssignee!!)).thenReturn(serviceProviderUser)

    val expectedResult = listOf(ProbationCaseReferralDTO.from(referral, responsibleOfficer, serviceProviderUser, referringOfficerDetails))

    val result = probationCaseService.getProbationCaseDetails(crn)

    assertThat(result).isNotNull
    assertThat(result).size().isEqualTo(1)
    assertThat(result).isEqualTo(expectedResult)
  }

  @Test
  fun `returns correct referral information for multiple referrals`() {
    val crn = "X123456"
    val referral = referralFactory.createAssigned(serviceUserCRN = crn)
    val referral2 = referralFactory.createAssigned(serviceUserCRN = crn)
    val draftReferral = referralFactory.createDraft(serviceUserCRN = crn)
    val sentReferrals = listOf(referral, referral2)

    val responsibleOfficer = ResponsibleProbationPractitioner(firstName = "responsible", lastName = "practitioner", email = "aa", deliusStaffCode = "aa", authUser = null)
    val referringOfficerDetails = UserDetail(firstName = "referring", lastName = "officer", email = "aaa")
    val serviceProviderUser = UserDetail(firstName = "service", lastName = "provider", email = "aaa")

    whenever(referralRepository.findByServiceUserCRN(crn)).thenReturn(sentReferrals)
    whenever(referralService.getResponsibleProbationPractitioner(eq(crn), eq(referral.sentBy), eq(referral.createdBy), any())).thenReturn(responsibleOfficer)
    whenever(hmppsAuthService.getUserDetail(referral.createdBy)).thenReturn(referringOfficerDetails)
    whenever(hmppsAuthService.getUserDetail(referral.currentAssignee!!)).thenReturn(serviceProviderUser)

    whenever(referralService.getResponsibleProbationPractitioner(eq(crn), eq(referral2.sentBy), eq(referral2.createdBy), any())).thenReturn(responsibleOfficer)
    whenever(hmppsAuthService.getUserDetail(referral2.createdBy)).thenReturn(referringOfficerDetails)
    whenever(hmppsAuthService.getUserDetail(referral2.currentAssignee!!)).thenReturn(serviceProviderUser)

    val expectedResult = listOf(
      ProbationCaseReferralDTO.from(referral, responsibleOfficer, serviceProviderUser, referringOfficerDetails),
      ProbationCaseReferralDTO.from(referral2, responsibleOfficer, serviceProviderUser, referringOfficerDetails),
    )

    val result = probationCaseService.getProbationCaseDetails(crn)

    assertThat(result).isNotNull
    assertThat(result).size().isEqualTo(2)
    assertThat(result).isEqualTo(expectedResult)
  }

  @Test
  fun `returns service provider user as null if there is no assignee`() {
    val crn = "X123456"
    val referral = referralFactory.createSent(serviceUserCRN = crn)

    val responsibleOfficer = ResponsibleProbationPractitioner(firstName = "responsible", lastName = "practitioner", email = "aa", deliusStaffCode = "aa", authUser = null)
    val referringOfficerDetails = UserDetail(firstName = "referring", lastName = "officer", email = "aaa")

    whenever(referralRepository.findByServiceUserCRN(crn)).thenReturn(listOf(referral))
    whenever(referralService.getResponsibleProbationPractitioner(eq(crn), eq(referral.sentBy), eq(referral.createdBy), any())).thenReturn(responsibleOfficer)
    whenever(hmppsAuthService.getUserDetail(referral.createdBy)).thenReturn(referringOfficerDetails)

    val expectedResult = listOf(ProbationCaseReferralDTO.from(referral, responsibleOfficer, null, referringOfficerDetails))

    val result = probationCaseService.getProbationCaseDetails(crn)

    assertThat(result).isNotNull
    assertThat(result).size().isEqualTo(1)
    assertThat(result).isEqualTo(expectedResult)
  }

  @Test
  fun `reuses lookups across referrals and responsible officer fallback only within each request`() {
    val crn = "X123456"
    val user = AuthUser("id-1", "delius", "shared")
    val sameUserDifferentId = AuthUser("id-2", "delius", "shared")
    val differentSource = AuthUser("id-3", "auth", "shared")
    val first = referralFactory.createAssigned(
      serviceUserCRN = crn,
      createdBy = user,
      sentBy = user,
      assignments = AssignmentsFactory().createInOrder(sameUserDifferentId),
    )
    val second = referralFactory.createAssigned(
      serviceUserCRN = crn,
      createdBy = sameUserDifferentId,
      sentBy = sameUserDifferentId,
      assignments = AssignmentsFactory().createInOrder(differentSource),
    )
    whenever(referralRepository.findByServiceUserCRN(crn)).thenReturn(listOf(first, second))
    whenever(referralService.getResponsibleProbationPractitioner(any(), anyOrNull(), any(), any())).thenAnswer {
      val sender = it.getArgument<AuthUser>(1)
      val lookup = it.getArgument<(AuthUser) -> UserDetail>(3)
      val detail = lookup(sender)
      ResponsibleProbationPractitioner(detail.firstName, detail.email, null, sender, detail.lastName)
    }
    whenever(hmppsAuthService.getUserDetail(user)).thenReturn(UserDetail("Delius", "delius@example.org", "User"))
    whenever(hmppsAuthService.getUserDetail(differentSource)).thenReturn(UserDetail("Auth", "auth@example.org", "User"))

    val result = probationCaseService.getProbationCaseDetails(crn)

    assertThat(result.map { it.referringOfficer }).containsExactly("Delius User", "Delius User")
    assertThat(result.map { it.serviceProviderUser }).containsExactly("Delius User", "Auth User")
    assertThat(result.map { it.responsibleOfficer }).containsExactly("Delius User", "Delius User")
    verify(hmppsAuthService, times(1)).getUserDetail(user)
    verify(hmppsAuthService, times(1)).getUserDetail(differentSource)

    probationCaseService.getProbationCaseDetails(crn)
    verify(hmppsAuthService, times(2)).getUserDetail(user)
    verify(hmppsAuthService, times(2)).getUserDetail(differentSource)
  }

  @Test
  fun `user lookup errors still propagate`() {
    val crn = "X123456"
    val referral = referralFactory.createSent(serviceUserCRN = crn)
    val error = IllegalStateException("user lookup failed")
    whenever(referralRepository.findByServiceUserCRN(crn)).thenReturn(listOf(referral))
    whenever(referralService.getResponsibleProbationPractitioner(any(), anyOrNull(), any(), any()))
      .thenReturn(ResponsibleProbationPractitioner("First", "email", null, null, "Last"))
    whenever(hmppsAuthService.getUserDetail(referral.createdBy)).thenThrow(error)

    assertThat(assertThrows<IllegalStateException> { probationCaseService.getProbationCaseDetails(crn) }).isSameAs(error)
  }

  @Test
  fun `returns referral with all its appointment location information`() {
    val crn = "X123456"
    val time = OffsetDateTime.now()
    val duration = 500
    val referral = referralFactory.createAssigned(serviceUserCRN = crn)
    val referral2 = referralFactory.createAssigned(serviceUserCRN = crn)
    val sentReferrals = listOf(referral, referral2)
    val referral1Session1 = deliverySessionFactory.createScheduled(sessionNumber = 1, appointmentTime = time, durationInMinutes = duration, referral = referral)
    val referral2Session1 = deliverySessionFactory.createScheduled(sessionNumber = 1, appointmentTime = time, durationInMinutes = duration, referral = referral2)

    whenever(referralRepository.findByServiceUserCRN(crn)).thenReturn(sentReferrals)
    whenever(deliverySessionService.getSessions(referral.id)).thenReturn(listOf(referral1Session1))
    whenever(deliverySessionService.getSessions(referral2.id)).thenReturn(listOf(referral2Session1))
    val expectedResult = listOf(
      ReferralAppointmentLocationDetails(referral, listOf(referral1Session1.currentAppointment!!)),
      ReferralAppointmentLocationDetails(referral2, listOf(referral2Session1.currentAppointment!!)),
    )

    val result = probationCaseService.getAppointmentLocationDetails(crn)

    assertThat(result).isNotNull
    assertThat(result).size().isEqualTo(2)
    assertThat(result[0].appointments).size().isEqualTo(1)
    assertThat(result[1].appointments).size().isEqualTo(1)
    assertThat(result).isEqualTo(expectedResult)
  }

  @Test
  fun `returns referral with multiple appointments location information`() {
    val crn = "X123456"
    val time = OffsetDateTime.now()
    val duration = 500
    val referral = referralFactory.createAssigned(serviceUserCRN = crn)
    val referral2 = referralFactory.createAssigned(serviceUserCRN = crn)
    val sentReferrals = listOf(referral, referral2)
    val referral1Session1 = deliverySessionFactory.createScheduled(sessionNumber = 1, appointmentTime = time, durationInMinutes = duration, referral = referral)
    val referral1Session2 = deliverySessionFactory.createScheduled(sessionNumber = 2, appointmentTime = time, durationInMinutes = duration, referral = referral)
    val referral2Session1 = deliverySessionFactory.createScheduled(sessionNumber = 1, appointmentTime = time, durationInMinutes = duration, referral = referral2)
    val referral2Session2 = deliverySessionFactory.createScheduled(sessionNumber = 2, appointmentTime = time, durationInMinutes = duration, referral = referral2)

    whenever(referralRepository.findByServiceUserCRN(crn)).thenReturn(sentReferrals)
    whenever(deliverySessionService.getSessions(referral.id)).thenReturn(listOf(referral1Session1, referral1Session2))
    whenever(deliverySessionService.getSessions(referral2.id)).thenReturn(listOf(referral2Session1, referral2Session2))
    val expectedResult = listOf(
      ReferralAppointmentLocationDetails(referral, listOf(referral1Session1.currentAppointment!!, referral1Session2.currentAppointment!!)),
      ReferralAppointmentLocationDetails(referral2, listOf(referral2Session1.currentAppointment!!, referral2Session2.currentAppointment!!)),
    )

    val result = probationCaseService.getAppointmentLocationDetails(crn)

    assertThat(result).isNotNull
    assertThat(result).size().isEqualTo(2)
    assertThat(result[0].appointments).size().isEqualTo(2)
    assertThat(result[1].appointments).size().isEqualTo(2)
    assertThat(result).isEqualTo(expectedResult)
  }
}

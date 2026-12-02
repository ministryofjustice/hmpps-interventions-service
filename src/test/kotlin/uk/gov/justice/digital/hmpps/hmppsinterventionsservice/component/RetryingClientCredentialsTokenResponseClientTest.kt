package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.component

import ch.qos.logback.classic.Level
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AuthorizationException
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.LoggingSpyTest
import java.util.concurrent.TimeUnit

class RetryingClientCredentialsTokenResponseClientTest : LoggingSpyTest(RetryingClientCredentialsTokenResponseClient::class, Level.INFO) {
  private val mockWebServer = MockWebServer()
  private val grantRequest = OAuth2ClientCredentialsGrantRequest(
    ClientRegistration.withRegistrationId("test-registration")
      .clientId("test-client")
      .tokenUri(mockWebServer.url("/oauth/token").toString())
      .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
      .build(),
  )
  private val tokenConfig = TokenRequestConfig(
    connectTimeoutMs = 50,
    readTimeoutMs = 100,
    retries = 3,
    retryDelayMs = 0,
  )

  @Test
  fun `client retries the correct number of times on different types of timeout`() {
    // error responses
    mockWebServer.enqueue(MockResponse().setResponseCode(500))

    // read timeouts
    mockWebServer.enqueue(MockResponse().setHeadersDelay(100, TimeUnit.MILLISECONDS))

    // success
    mockWebServer.enqueue(
      MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(
          """
        {
          "token_type": "Bearer",
          "access_token": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIiwibmFtZSI6IkpvaG4gRG9lIiwiaWF0IjoxNTE2MjM5MDIyfQ.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"
        }
       """,
        ),
    )

    val client = RetryingClientCredentialsTokenResponseClient(
      tokenConfig,
    )

    client.getTokenResponse(grantRequest)

    assertThat(logEvents.size).isEqualTo(2)

    assertThat(logEvents[0].message).isEqualTo("token request failed; retrying")
    assertThat(logEvents[0].throwableProxy.message).contains("500 Server Error")

    assertThat(logEvents[1].message).isEqualTo("token request failed; retrying")
    assertThat(logEvents[1].throwableProxy.message).contains("Read timed out")
  }

  @Test
  fun `OAuth2 400 error responses are thrown as OAuth2 exceptions once retries are exhausted`() {
    repeat(tokenConfig.retries) {
      mockWebServer.enqueue(
        MockResponse()
          .setResponseCode(400)
          .setHeader("Content-Type", "application/json")
          .setBody("""{"error": "invalid_grant", "error_description": "Bad credentials"}"""),
      )
    }

    val client = RetryingClientCredentialsTokenResponseClient(tokenConfig)

    val exception = assertThrows<OAuth2AuthorizationException> { client.getTokenResponse(grantRequest) }

    assertThat(exception.error.errorCode).isEqualTo("invalid_grant")
    assertThat(exception.error.description).isEqualTo("Bad credentials")
    assertThat(mockWebServer.requestCount).isEqualTo(tokenConfig.retries)
  }
}

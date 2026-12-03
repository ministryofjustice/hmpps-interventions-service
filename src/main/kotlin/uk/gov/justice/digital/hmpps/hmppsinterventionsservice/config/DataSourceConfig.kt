package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.config

import com.zaxxer.hikari.HikariDataSource
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.jdbc.DataSourceBuilder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.transaction.PlatformTransactionManager
import javax.sql.DataSource

@Configuration
class DataSourceConfig(
  @Value("\${spring.datasource.url}") private val dataSourceUrl: String,
  @Value("\${spring.datasource.username}") private val dataSourceUserName: String,
  @Value("\${spring.datasource.password}") private val dataSourcePassword: String,
) {

  @Bean(name = ["mainDataSource", "dataSource"])
  @Primary
  @ConfigurationProperties("spring.datasource.hikari")
  fun dataSource(): DataSource = DataSourceBuilder.create()
    .type(HikariDataSource::class.java)
    .driverClassName("org.postgresql.Driver")
    .url(dataSourceUrl)
    .username(dataSourceUserName)
    .password(dataSourcePassword)
    .build()

  @Bean("memoryDataSource")
  fun memoryDataSource(): DataSource = EmbeddedDatabaseBuilder()
    .setType(EmbeddedDatabaseType.H2)
    .addScript("/org/springframework/batch/core/schema-drop-h2.sql")
    .addScript("/org/springframework/batch/core/schema-h2.sql")
    .build()

  // spring batch metadata lives in the in-memory database, so its transactions must not use postgres connections
  @Bean("batchTransactionManager")
  fun batchTransactionManager(@Qualifier("memoryDataSource") dataSource: DataSource): PlatformTransactionManager = DataSourceTransactionManager(dataSource)

  @Bean("transactionManager")
  @Primary
  fun transactionManager(): PlatformTransactionManager = JpaTransactionManager()
}

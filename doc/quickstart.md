# Quickstart

## Requirements

- Docker
- Java

Build and test:
```
./gradlew build
```

The event dispatcher integration tests commit fixture data to verify after-commit delivery and are skipped by
default. To run them, point the local profile at a **disposable PostgreSQL database** named `interventions`:

```
EVENT_INTEGRATION_TESTS=true POSTGRES_URI=localhost:55432 POSTGRES_PASSWORD=your-password ./gradlew test --tests '*EntityEventDispatcherIntegrationTest'
```

The probation case transaction-boundary integration test also commits fixture data and requires a
disposable PostgreSQL database:

```
PROBATION_CASE_INTEGRATION_TESTS=true POSTGRES_URI=localhost:55432 POSTGRES_PASSWORD=your-password ./gradlew test --tests '*ProbationCaseServiceIntegrationTest'
```

## Investigating database connection exhaustion

When an unexpected HTTP error or entity event listener failure contains a
`CannotCreateTransactionException` or `SQLTransientConnectionException`, the service records a
rate-limited diagnostic snapshot of the main Hikari pool and selected JVM thread stacks. The capture
does not borrow a database connection. Set `diagnostics.connection-pool.enabled=false` to disable it
or `diagnostics.connection-pool.interval-seconds` to change the per-pod interval (default 60 seconds,
must be positive). `CannotCreateTransactionException` can have causes other than pool exhaustion.
Errors handled by other paths do not trigger this capture.

Search logs for `connection pool diagnostic` and the capture UUID; use `threadId` to assemble the
ordered `framesStart` chunks for a thread. The snapshot reports pool counts and configuration, thread
state and lock-owner ID, but not request data, SQL parameters or thread names. It includes HTTP,
event, blocked, and threads with database or transaction stack frames, prioritizing the latter.
Captures are capped at 160 threads and 64 frames per thread; check `matchingThreads`,
`capturedThreads` and `possiblyTruncated`. This is not a full thread dump and counts may already have
changed after the failure. Correlate timestamps and pod with Hikari leak warnings and database
`pg_stat_activity` observations; the snapshot alone does not establish which request owns a connection.

The event executor logs its effective configuration at startup and samples pool and queue details
after a rejection. These values can change between rejection and logging. `callerRuns=true` indicates
that a rejected listener is expected to run on the publisher thread; if the executor is shut down,
the standard policy discards the task instead.

Run:

First, add the following line to your `/etc/hosts` file to allow hmpps-auth interoperability with other docker services:

```127.0.0.1 hmpps-auth```

Then run:

```
docker-compose pull
docker-compose up -d
SPRING_PROFILES_ACTIVE=local ./gradlew bootRun
```

## Running with AWS LocalStack for SNS (Simple Notification Service) or S3

- Install the AWS CLI with Homebrew: `brew install awscli`
- Configure the CLI for localstack: `aws configure --profile localstack` and set `AWS Access Key ID = test`, `AWS Secret Access Key = test`, `Default region name = eu-west-2`, `Default output format = json`
- Run localstack with docker-compose: `docker-compose -f docker-compose-localstack.yml up`

### SNS

- Create an SNS topic: `aws --profile localstack --endpoint-url=http://localhost:4566 sns create-topic --name intervention-events-local`
- Validate the topic ARN matches: `arn:aws:sns:eu-west-2:000000000000:intervention-events-local`, if not modify the ARN in `application-local.yml`
- Subscribe to topic: `aws --profile localstack --endpoint-url=http://localhost:4566 sns subscribe --topic-arn arn:aws:sns:eu-west-2:000000000000:intervention-events-local --protocol http --notification-endpoint http://host.docker.internal:5000`
- Output notifications: `npx http-echo-server 5000`
- Run the application with the following environment var `AWS_SNS_ENABLED=true`

### S3

- Create new buckets on startup: Edit 'script/localstack/buckets.sh' e.g. `awslocal s3 mb s3://new-bucket-name`
- List the contents of a bucket: `aws --profile localstack --endpoint-url=http://localhost:4566 s3 ls s3://new-bucket-name --recursive`

## Connecting to local database

If you want to connect to your local interventions service database, first exec onto the postgres container with:
```
docker exec -it ${containerId} /bin/sh
```
and then run:
```
psql -h localhost -d interventions -U postgres
```

## Seeding the local database

If you want to populate your local database with seeded values from [local data setup](/src/main/resources/db/local) then run:
```
SPRING_PROFILES_ACTIVE=local,seed ./gradlew bootRun
```

## Migrating the local database

If the `hmpps-interventions-service` DB on `localhost` isn't fully migrated, run either:
- `./gradlew bootRun` or run it with local profile in IDE (the service database is migrated on startup)
- `FLYWAY_POSTGRESQL_TRANSACTIONAL_LOCK=false flyway migrate -url=jdbc:postgresql://localhost:5432/interventions -user=postgres -password=password -locations=src/main/resources/db/migration` from the service directory
# SpendTracker

A personal expense tracker that turns a photo of a receipt into a categorized expense. Amazon Textract reads the receipt, and a model on Amazon Bedrock fills in the amount, date, items and category, guided by the user's own classification rules.

It is a full-stack app built and run in production on AWS by one developer: Spring Boot backend, Next.js frontend, and an asynchronous processing pipeline over SQS.

**Live:** <https://spendtracker.arielsoto.dev> (log in with Google or GitHub, see [Try it](#try-it)).

## What this project shows

- **Asynchronous, fault-tolerant processing.** Uploads return immediately. Two background stages, each behind its own SQS queue with a dead-letter queue, do the slow work. Delivery is at-least-once, so workers claim each job atomically, resume work interrupted by a crash, and a cleanup job catches anything that gets lost.
- **AI integration with cost control.** Textract and Bedrock are paid per use. Per-user and global monthly quotas keep the whole app inside the AWS free tier, and one Bedrock call does both extraction and classification to halve cost and latency.
- **Production on AWS, operated end to end.**
  - EC2, private RDS PostgreSQL, S3 and SQS.
  - CloudWatch Logs, and alarms that email through SNS.
  - Least-privilege IAM per environment, with no static keys in production.
- **Security.**
  - OAuth2 login with Google or GitHub.
  - CSRF protection.
  - An email allowlist that can limit login to invited people.
  - Rate limiting at nginx and in the backend.
  - Receipt files validated by their content, not their declared type.
- **Delivery.** CI runs unit tests and Testcontainers integration tests on every pull request. A push to `main` builds the Docker images and deploys them.
- **Documented decisions.** Architecture decision records, plus a runbook for every piece of infrastructure set up by hand.

## Architecture

```mermaid
flowchart LR
    browser["Browser"]

    subgraph ec2["EC2 host (Docker Compose)"]
        nginx["nginx<br/>TLS, rate limits"]
        frontend["Next.js frontend"]
        backend["Spring Boot backend<br/>REST API + SQS listeners"]
    end

    oauth["Google / GitHub<br/>OAuth2"]
    rds[("PostgreSQL<br/>Amazon RDS, private")]
    s3[("S3<br/>receipt images")]
    extractionQueue[["SQS<br/>receipt-extraction"]]
    enrichmentQueue[["SQS<br/>spend-enrichment"]]
    extractionDlq[["receipt-extraction DLQ"]]
    enrichmentDlq[["spend-enrichment DLQ"]]
    textract["Amazon Textract"]
    bedrock["Amazon Bedrock"]
    logs["CloudWatch Logs"]
    alarms["CloudWatch alarms"]
    sns["SNS alerts topic<br/>email"]

    browser --> nginx
    nginx -->|"/"| frontend
    nginx -->|"/api, /oauth2"| backend
    backend <--> oauth
    backend --> rds
    backend --> s3
    backend -->|"publish, poll"| extractionQueue
    backend -->|"publish, poll"| enrichmentQueue
    extractionQueue -->|"after 3 receives"| extractionDlq
    enrichmentQueue -->|"after 3 receives"| enrichmentDlq
    backend -->|"Extraction"| textract
    backend -->|"Enrichment"| bedrock
    ec2 -.->|"container logs"| logs
    extractionDlq -.-> alarms
    enrichmentDlq -.-> alarms
    alarms --> sns
```

A receipt goes through four steps:

1. **Upload.** The image is stored in S3, and the expense is saved as `PENDING` and queued.
2. **Extraction.** Textract reads the image into text.
3. **Enrichment.** Bedrock turns that text into the amount, date, items and category.
4. **Done.** The expense is `PROCESSED`. The frontend polls its status until then.

The details are in [How it works](docs/architecture.md).

## Tech stack

| Area | Technology |
| --- | --- |
| Backend | Java 21, Spring Boot 4 (Web MVC, Security, OAuth2, Data JPA), Flyway, PostgreSQL |
| Frontend | Next.js 16, React 19, TypeScript, Tailwind CSS |
| AWS | EC2, RDS, S3, SQS, Textract, Bedrock, CloudWatch, SNS, IAM |
| Testing | JUnit 5, Testcontainers |
| Delivery | Docker, GitHub Actions, GitHub Container Registry, Terraform |

## Key decisions

- **Two SQS stages inside the existing backend, not Lambdas.** A new deployment unit was not worth it at this volume ([ADR 0001](docs/adr/0001-async-receipt-pipeline-sqs.md)).
- **No transactional outbox.** A scheduled job fails any expense stuck for 5 minutes, and the user retries it. This is simpler than an outbox, at the cost of a rare manual retry.
- **A recorded pipeline stage, so a redelivered message resumes interrupted work** instead of being dropped ([ADR 0002](docs/adr/0002-processing-stage-for-redelivery.md)).
- **Polling instead of WebSockets.** A few seconds of latency is fine for this use case.
- **Terraform, adopted step by step by importing what was created by hand** ([ADR 0003](docs/adr/0003-infrastructure-as-code-terraform.md)). Every pull request gets a `terraform plan` comment from a read-only role that CI assumes through GitHub OIDC, with no stored keys. In progress: the CI login and the dev IAM are in Terraform; the queues, buckets and production resources are still created by hand from runbooks ([what each root manages](docs/infrastructure.md#what-terraform-manages-today)).

The reasoning behind each decision is in [How it works](docs/architecture.md#key-decisions-and-trade-offs).

## Try it

Anyone with a Google or GitHub account can log in. The app calls paid AI services, so each user has a monthly quota of receipts read by AI, and a global quota keeps the whole app inside the AWS free tier.

To run it on your own machine, see [Local development](docs/local-development.md). It needs Docker, a few AWS resources and OAuth apps.

## Documentation

- [How it works](docs/architecture.md): the receipt pipeline, the decisions and trade-offs, the security model and deployment.
- [Local development](docs/local-development.md): setup, environment variables, tests and the [API docs](docs/local-development.md#api-docs) (OpenAPI spec and Swagger UI).
- [Glossary](GLOSSARY.md): the domain language.
- [Architecture decision records](docs/adr).
- Operations runbooks:
  - [AWS IAM](docs/aws-iam.md)
  - [SQS queues](docs/sqs-provisioning.md)
  - [OAuth apps](docs/oauth-apps.md)
  - [Access allowlist](docs/access-allowlist.md)
  - [nginx](docs/nginx.md)
  - [Observability](docs/observability.md)
  - [Production database access](docs/production-database-access.md)

## Author

Built by [Ariel Soto](https://github.com/arielestebansoto).

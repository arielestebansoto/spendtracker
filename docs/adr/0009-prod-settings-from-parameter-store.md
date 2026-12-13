---
status: accepted
---

# The prod settings come from Parameter Store

The prod settings lived in `/opt/spendtracker/.env` on the EC2 host. Changing one meant a shell on the host and editing the file by hand. The secrets (the RDS password and the two OAuth client secrets) sat in plain text on its disk, and nothing recorded who changed what or when. #206 moves the backend to Spring Cloud AWS wherever the library has a module. Its Parameter Store integration loads parameters into Spring's configuration when the app starts.

- **The settings that differ per environment are parameters**: the database, the OAuth apps, the URLs, the bucket and the queues, plus the few worth tuning in prod without a deploy (the allowlist switch, the upload limits, the Bedrock model). Moving the plain settings too, not only the secrets, puts every change in one place: the AWS console, with a history of each parameter's versions.
- **The rest stays in `application.yml`.** Timeouts and cleanup timings are the same in every environment and tied to the code: the AWS call timeouts must fit the claim lease, which must fit the queue's visibility timeout. A change to them goes through a pull request and the tests.
- **`.env` keeps what is needed before Parameter Store can be read**: `SPRING_PROFILES_ACTIVE` turns on the profile that imports it, `AWS_REGION` says where it is (Compose also uses it for the logs), and Compose reads `BACKEND_IMAGE` and `FRONTEND_IMAGE` to pick the images.
- **Names are a lowercase hierarchy**, `/spendtracker/prod/<group>/<name>`, such as `/spendtracker/prod/database/password`: the usual shape in Parameter Store, grouped like folders in the console, and a policy can name a whole group.
- **`application-prod.yml` maps each parameter to its setting.** It imports `aws-parameterstore:/spendtracker/prod/`: at startup the library makes one `GetParametersByPath` call (recursive, with decryption) and names each parameter after the rest of its path, with dots for slashes. `password: ${database.password}` then says which parameter fills which setting, in one file. Optional parameters carry the same default as `application.yml`.
- **`docker-compose.yml` passes `.env` to the backend only through `env_file`.** Environment variables take precedence over imported configuration, and Spring also looks up `${s3.bucket-name}` as `S3_BUCKET_NAME`. The old `NAME: ${NAME}` entries under `environment:` passed a variable missing from `.env` as an empty string, which would have hidden the parameter. Now a variable missing from `.env` is not set at all.
- **SecureString for the three secrets, String for the rest**, so the plain values show in the console. All Standard tier, which is free and holds up to 4 KB per parameter.
- **The import is not optional.** If the path cannot be read, the app does not start, instead of running with no database or login settings.
- **Only in prod.** Dev keeps its `.env`: its settings are local, and reading them from AWS would need another set of parameters and another permission for the dev user.
- **Created by hand** in the console (`docs/deploy.md`). Prod is not in Terraform yet (#153); when it is, the secrets must come in without their values in the state.

A missing required parameter is not caught at startup. Spring binds a `${database.url}` that nothing fills as that text. A missing database setting still stops the startup; most others show only when the feature that uses them runs, such as a login with one provider. The first setup lists the names the backend reads before the deploy (`docs/deploy.md`).

`ParameterStoreImportTest` starts the app's real config files with a mocked `SsmClient`. It checks that every mapped setting comes from its parameter, that the optional ones fall back to their defaults, that a leftover `.env` line wins over its parameter, that the app does not start when the path cannot be read, and that the dev profile never calls Parameter Store.

## Considered Options

- **Only the secrets in Parameter Store**: rejected. Changing a plain setting would still mean editing `.env` on the host, so two places instead of one.
- **Every setting in Parameter Store, the timeouts included**: rejected, for the reasons above.
- **Parameters named after the Spring properties** (`/spendtracker/prod/spring/datasource/password`), which the library maps with no line in `application-prod.yml`: rejected. The mapping hides in the name, and a reader of the config cannot tell where a value comes from.
- **Parameters named after the old variables** (`/spendtracker/prod/DB_PASS`), filling `application.yml`'s `${DB_PASS}` lines: rejected. Environment variable names in a path, unlike the usual shape of Parameter Store names.
- **Secrets Manager** (`spring-cloud-aws-starter-secrets-manager`) for the database password: rejected for now. It charges per secret per month; its rotation would also need the app to handle a password that changes while it runs.
- **An `optional:` import**: rejected. The app would start without its settings.

## Consequences

- A new dependency, `spring-cloud-aws-starter-parameter-store`, versioned by the same BOM as the other Spring Cloud AWS starters. It also creates an `SsmClient` bean in every environment, which nothing calls after startup; creating it calls no AWS API.
- A new IAM policy, `prod-spendtracker-parameters`, on the instance role (`docs/aws-iam.md`). The secrets use the default `aws/ssm` key, so no KMS permission.
- Prod startup depends on Parameter Store: one call per start.
- Changing a setting is editing its parameter and restarting the backend, which reads the parameters only when it starts. A new setting is a parameter plus a line in `application-prod.yml`.
- A line left in the prod `.env` can hide its parameter.
- A rollback to a version from before this change reads every setting from `.env`, so the old lines must be written back there first (`docs/deploy.md`).

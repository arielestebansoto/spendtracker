# Deploy

Production runs on one EC2 host. The [`docker.yml`](../.github/workflows/docker.yml) workflow deploys it, and each deploy runs the images built for one commit.

## Files on the host (`/opt/spendtracker`)

| File | Written by | Holds |
| --- | --- | --- |
| `docker-compose.yml`, `docker-compose.prod.yml` | The deploy job, copied from the deployed commit | The services |
| `.env` | Hand | Only the four variables needed before the settings in [Parameter Store](#settings-in-parameter-store) can be read. Never `IMAGE_TAG` |
| `deploy.env` | The deploy job | `IMAGE_TAG=<commit SHA>`, the version that is running |

`docker-compose.prod.yml` requires `IMAGE_TAG`: a command without `deploy.env` fails instead of running another version.

To see which commit is running:

```bash
cat /opt/spendtracker/deploy.env
```

## Settings in Parameter Store

In prod the backend reads its settings from AWS Systems Manager Parameter Store when it starts, and `application-prod.yml` says which parameter fills which setting (ADR 0009). Dev keeps them in its `.env`.

The parameters, all below `/spendtracker/prod/`:

| Parameter | Type | Was in `.env` as | When missing |
| --- | --- | --- | --- |
| `database/url` | String | `DB_URL` | Required |
| `database/username` | String | `DB_USER` | Required |
| `database/password` | SecureString | `DB_PASS` | Required |
| `oauth/github/client-id` | String | `OAUTH2_GITHUB_CLIENT_ID` | Required |
| `oauth/github/client-secret` | SecureString | `OAUTH2_GITHUB_CLIENT_SECRET` | Required |
| `oauth/google/client-id` | String | `OAUTH2_GOOGLE_CLIENT_ID` | Required |
| `oauth/google/client-secret` | SecureString | `OAUTH2_GOOGLE_CLIENT_SECRET` | Required |
| `oauth/success-url` | String | `OAUTH2_SUCCESS_URL` | Required |
| `oauth/failure-url` | String | `OAUTH2_FAILURE_URL` | The success URL |
| `cors/allowed-origins` | String | `CORS_ALLOWED_ORIGINS` | Required |
| `access/allowlist-enabled` | String | `ACCESS_ALLOWLIST_ENABLED` | `true` |
| `s3/bucket-name` | String | `S3_BUCKET_NAME` | Required |
| `sqs/receipt-extraction-queue-url` | String | `SQS_RECEIPT_EXTRACTION_QUEUE_URL` | Required |
| `sqs/spend-enrichment-queue-url` | String | `SQS_SPEND_ENRICHMENT_QUEUE_URL` | Required |
| `bedrock/model-id` | String | `BEDROCK_MODEL_ID` | `amazon.nova-micro-v1:0` |
| `uploads/per-minute` | String | `RECEIPT_UPLOADS_PER_MINUTE` | `5` |
| `uploads/per-day` | String | `RECEIPT_UPLOADS_PER_DAY` | `30` |

- All are **Standard** tier, which is free. **SecureString** uses the default KMS key, `alias/aws/ssm`. **String** values show in the console.
- **A missing required parameter is not caught at startup**: Spring keeps the text `${database.url}` as the value. A missing database setting stops the startup, but a missing OAuth setting only shows when someone logs in with that provider. Check the names after creating or renaming one (step 3 of the first setup).
- **A new setting** is a parameter plus a line in `application-prod.yml`, so it ships with a deploy. Other settings, such as the timeouts, stay in `application.yml`: they are the same in every environment and tied to the code.

`/opt/spendtracker/.env` keeps only what is needed before Parameter Store can be read:

| Variable | Why it stays in `.env` |
| --- | --- |
| `SPRING_PROFILES_ACTIVE=prod` | Turns on the profile that reads Parameter Store |
| `AWS_REGION` | Where the backend finds Parameter Store. Compose also sends the logs there |
| `BACKEND_IMAGE`, `FRONTEND_IMAGE` | Compose reads them to pick the images |

Remove every other line. Spring also looks up `${s3.bucket-name}` as the environment variable `S3_BUCKET_NAME`, and an environment variable wins: an old line can hide its parameter.

### Changing a setting

1. **Systems Manager > Parameter Store**, open the parameter, **Edit**.
2. Restart the backend, which reads Parameter Store only when it starts. From a shell on the host (SSH, or **EC2 > the instance > Connect > Session Manager**): `scripts/spendtracker-compose.sh restart backend` ([manual commands](#manual-commands-on-the-host)).

### First setup

Done once, when the backend version that reads Parameter Store is first deployed:

1. **Systems Manager > Parameter Store > Create parameter** for every row of the table: the full name (`/spendtracker/prod/database/url`), its type, and the value of the `.env` line in "Was in `.env` as". For an optional one with no line in `.env`, use the default.
2. Create the policy `prod-spendtracker-parameters` and attach it to the role `prod-spendtracker-ec2` (`docs/aws-iam.md`).
3. On the host, list the names as the backend will read them, with the instance role. It prints no value:

   ```bash
   docker run --rm amazon/aws-cli ssm get-parameters-by-path --region <region> --path /spendtracker/prod/ \
     --recursive --with-decryption --query 'Parameters[].Name' --output text | tr '\t' '\n' | sort
   docker rmi amazon/aws-cli   # the disk is small
   ```

   It must list the 17 names of the table, spelled the same. `AccessDeniedException` means the policy is missing or names another path.
4. Deploy: merge the pull request. Leave `.env` as it is for now, so a [rollback](#rollback) still has every setting. Check that the deploy passes, that you can log in with Google and with GitHub, and that a Receipt upload gets processed.
5. Keep a copy of `.env` (`cp -p .env .env.backup`), leave only the four variables above, and recreate the backend: `scripts/spendtracker-compose.sh up -d backend`. Check the login and an upload again. If something fails, put the copy back (`cp -p .env.backup .env`) and recreate the backend again.
6. Delete `.env.backup`: it holds the secrets in plain text.

A rollback to a version from before Parameter Store needs the old `.env` lines back first: rebuild them from the parameters, with the names in "Was in `.env` as".

## Common deploy

A push to `main` (except docs-only changes) runs:

1. **checks**: the CI checks of every pull request.
2. **build**: builds the backend and frontend images and pushes them to GHCR, tagged `latest` and the commit SHA.
3. **deploy**, on the self-hosted runner on the host:
   1. Copies the Compose files to `/opt/spendtracker`.
   2. Prunes unused images (the disk is small) and pulls the images for the commit's SHA.
   3. Writes `deploy.env`, after the pull succeeds.
   4. `up -d --wait`: the job fails if the backend's healthcheck does not pass within 3 minutes.

Running the workflow by hand (Actions > Build & Push Docker Images > Run workflow) with an empty `sha` does the same for the chosen branch.

## Rollback

1. Find the SHA of a previous deploy. The successful push runs of the workflow are the deploys, newest first. The first line is the running version unless a rollback ran after it: `deploy.env` on the host is the source of truth.

   ```bash
   gh run list --workflow docker.yml --event push --status success --limit 10 \
     --json headSha,createdAt,displayTitle \
     -q '.[]|"\(.headSha)  \(.createdAt[:10])  \(.displayTitle)"'
   ```

   In the browser: Actions > Build & Push Docker Images, filtered by event `push` and status `success`. Only push runs: a manual run is listed with the commit `main` pointed to when it was started, not the SHA it deployed.
2. Actions > Build & Push Docker Images > Run workflow, on `main`, with that full 40-character SHA in `sha`.

The run skips checks and build, checks out that commit's Compose files, pulls its images from GHCR and deploys them as above.

Only commits that went through **build** have images: a docs-only push has none, and its rollback fails at the pull with the running version untouched. Old SHA tags must stay in GHCR for this to work; do not add a retention policy that deletes them.

The next push to `main` deploys again over the rollback.

A rollback to a version from before Parameter Store needs the settings back in `.env` first ([Settings in Parameter Store](#settings-in-parameter-store)).

## Manual commands on the host

Use `scripts/spendtracker-compose.sh` from the `server` repo. It runs `docker compose` in `/opt/spendtracker` with `.env`, `deploy.env` and both Compose files, so it keeps the deployed version:

```bash
scripts/spendtracker-compose.sh up -d backend     # apply a changed .env
scripts/spendtracker-compose.sh restart backend   # apply a changed parameter
scripts/spendtracker-compose.sh ps
scripts/spendtracker-compose.sh logs -f backend
```

Without the script, pass every file:

```bash
cd /opt/spendtracker
docker compose --env-file .env --env-file deploy.env -f docker-compose.yml -f docker-compose.prod.yml up -d backend
```

`--env-file` replaces the default `.env`, so `.env` must be passed too. `restart` does not reload `.env`: use `up -d <service>`.

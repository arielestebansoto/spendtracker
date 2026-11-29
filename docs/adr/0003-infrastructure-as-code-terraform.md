---
status: accepted
---

# AWS resources are managed with Terraform, imported as they were created by hand

Every AWS resource (S3, SQS, SNS, CloudWatch, IAM) was created by hand in the console and described in docs. Recreating an environment or reviewing a change meant reading docs and clicking, and nothing showed when reality drifted from them: the first inventory found IAM names that differ from `docs/aws-iam.md`, an unused policy, and a prod role without the SSM policy the database access doc relies on.

The resources are now described in Terraform under `infra/`. Existing resources are brought in with `import` blocks, keeping their real names and settings, until `terraform plan` shows no changes; nothing is recreated. Changes go through a pull request and are applied by hand after the merge.

## Considered Options

- **CloudFormation**: rejected. Free and with no state to manage, but AWS only, and its YAML templates are verbose and awkward to reuse. Terraform is also the more common skill outside AWS-only teams.
- **AWS CDK (Java)**: rejected. Same language as the backend, but it generates CloudFormation, so debugging needs both layers, and importing existing resources is clumsier.
- **OpenTofu**: not chosen for now. It is an open source fork of Terraform with the same language and workflow; switching later needs no rewrite.
- **Pulumi**: rejected. Smaller community and market for little gain here.
- **Rename resources to the documented layout while importing**: deferred. Renaming an IAM role or policy replaces it, which touches the prod instance profile and the dev access key. Importing as-is changes nothing; a rename later is a reviewed plan that only changes `name`.

## Consequences

- One root per scope, each with its own state: `infra/global` (account-wide, such as the CI login) and `infra/envs/dev`, `infra/envs/prod`. A mistake in one root cannot touch another's resources.
- State lives in the S3 bucket `tfstate-<account-id>`, created by hand once (Terraform cannot create the bucket that holds its own state), versioned, encrypted and private, with S3 native locking (`use_lockfile`), so no DynamoDB table. One bucket serves every project in the account, one folder per project (`docs/infrastructure.md`).
- The bucket name is passed to `terraform init -backend-config`, and ARNs are built from `aws_caller_identity`, so the account ID stays out of the repo.
- Terraform runs with your own admin login through IAM Identity Center (temporary credentials), never with an access key and never with the local backend's dev user.
- Apply is manual at first, from `main`, after the pull request merges; applying from CI after an approval is #190. `import` blocks are deleted once applied.
- `infra/**` is in `docker.yml`'s `paths-ignore`: an infrastructure-only merge does not rebuild or redeploy the app.
- Secrets never go into the code or the state: no `aws_iam_access_key`, and database and OAuth secrets stay out when RDS and EC2 are imported (Phase 2).
- Docs keep the *why* (timeouts, permissions) and the steps that stay manual, and point to `infra/` for the resources.

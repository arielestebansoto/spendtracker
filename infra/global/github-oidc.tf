# GitHub Actions logs in to AWS with a short-lived OIDC token instead of stored keys.
# One provider per account, shared by every repo.
resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

locals {
  github_repo = "arielestebansoto/spendtracker"
}

# Role for `terraform plan` on pull requests. Read-only: a pull request can never change AWS.
resource "aws_iam_role" "github_terraform_plan" {
  name        = "github-terraform-plan"
  description = "terraform plan from GitHub Actions pull requests, read-only"

  # Trust policy: WHO can use this role. Only GitHub tokens for this repo, on pull_request events.
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect    = "Allow"
        Principal = { Federated = aws_iam_openid_connect_provider.github.arn }
        Action    = "sts:AssumeRoleWithWebIdentity"
        Condition = {
          StringEquals = {
            "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
            "token.actions.githubusercontent.com:sub" = "repo:${local.github_repo}:pull_request"
          }
        }
      },
    ]
  })
}

# WHAT the role can do: read everything (plan compares the code with AWS)...
resource "aws_iam_role_policy_attachment" "github_terraform_plan_read_only" {
  role       = aws_iam_role.github_terraform_plan.name
  policy_arn = "arn:aws:iam::aws:policy/ReadOnlyAccess"
}

# ...except S3 objects: ReadOnlyAccess could read every receipt. Plan only needs the state files.
resource "aws_iam_role_policy" "github_terraform_plan_deny_objects" {
  name = "deny-objects-except-state"
  role = aws_iam_role.github_terraform_plan.id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid         = "OnlyStateObjects"
        Effect      = "Deny"
        Action      = ["s3:GetObject", "s3:GetObjectVersion"]
        NotResource = "arn:aws:s3:::tfstate-${data.aws_caller_identity.current.account_id}/*"
      },
    ]
  })
}
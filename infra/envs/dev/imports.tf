# Imports of resources created by hand in the console.
# After `terraform apply`, these blocks have done their job and get deleted.

# The user
import {
  to = aws_iam_user.backend
  id = "spendtracker-s3-local"
}

# The 4 policies (id = the policy ARN)
import {
  to = aws_iam_policy.s3
  id = "arn:aws:iam::${local.account_id}:policy/SpendTrackerS3LocalDev"
}

import {
  to = aws_iam_policy.sqs
  id = "arn:aws:iam::${local.account_id}:policy/dev-spendtracker-sqs"
}

import {
  to = aws_iam_policy.bedrock
  id = "arn:aws:iam::${local.account_id}:policy/SpendTrackerBedrockDev"
}

import {
  to = aws_iam_policy.textract
  id = "arn:aws:iam::${local.account_id}:policy/SpendTrackerTextractDev"
}

# The 4 attachments (id = "user/policy ARN")
import {
  to = aws_iam_user_policy_attachment.s3
  id = "spendtracker-s3-local/arn:aws:iam::${local.account_id}:policy/SpendTrackerS3LocalDev"
}

import {
  to = aws_iam_user_policy_attachment.sqs
  id = "spendtracker-s3-local/arn:aws:iam::${local.account_id}:policy/dev-spendtracker-sqs"
}

import {
  to = aws_iam_user_policy_attachment.bedrock
  id = "spendtracker-s3-local/arn:aws:iam::${local.account_id}:policy/SpendTrackerBedrockDev"
}

import {
  to = aws_iam_user_policy_attachment.textract
  id = "spendtracker-s3-local/arn:aws:iam::${local.account_id}:policy/SpendTrackerTextractDev"
}
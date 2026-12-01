# IAM for the local backend (dev). Imported as it was created by hand, real names included:
# renaming comes later, by changing only `name`. docs/aws-iam.md describes the intended layout.

locals {
  account_id = data.aws_caller_identity.current.account_id
  region     = "us-east-1"

  # Created by hand; becomes a reference to its resource once the bucket and queues are imported here too.
  receipts_bucket_arn      = "arn:aws:s3:::spendtracker-bucket-dev-${local.account_id}-${local.region}-an"
  receipt_extraction_queue = "arn:aws:sqs:${local.region}:${local.account_id}:dev-receipt-extraction"
  spend_enrichment_queue   = "arn:aws:sqs:${local.region}:${local.account_id}:dev-spend-enrichment"
}

# The user whose access key is in your local .env. Never manage aws_iam_access_key here:
# its secret would be stored in plain text in the state.
resource "aws_iam_user" "backend" {
  name = "spendtracker-s3-local"
}

# Receipts bucket: upload, read and delete receipts; ListBucket to delete all of a user's receipts.
resource "aws_iam_policy" "s3" {
  name        = "SpendTrackerS3LocalDev"
  description = "For local dev only."

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "AllowSpendTrackerDevObjects"
        Effect   = "Allow"
        Action   = ["s3:PutObject", "s3:GetObject", "s3:DeleteObject"]
        Resource = "${local.receipts_bucket_arn}/*"
      },
      {
        Sid      = "AllowListSpendTrackerDevBucket"
        Effect   = "Allow"
        Action   = "s3:ListBucket"
        Resource = local.receipts_bucket_arn
      },
    ]
  })
}

# The two work queues of the receipt pipeline (docs/sqs-provisioning.md). No DLQ access: no code reads them.
resource "aws_iam_policy" "sqs" {
  name = "dev-spendtracker-sqs"

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid    = "DevSpendtrackerSQS"
        Effect = "Allow"
        Action = [
          "sqs:SendMessage",
          "sqs:ReceiveMessage",
          "sqs:DeleteMessage",
          "sqs:ChangeMessageVisibility",
          "sqs:GetQueueAttributes",
          "sqs:GetQueueUrl",
        ]
        Resource = [
          local.receipt_extraction_queue,
          local.spend_enrichment_queue,
        ]
      },
    ]
  })
}

# Enrichment: one Bedrock model, BEDROCK_MODEL_ID. Changing the model needs this policy updated.
resource "aws_iam_policy" "bedrock" {
  name = "SpendTrackerBedrockDev"

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "VisualEditor0"
        Effect   = "Allow"
        Action   = "bedrock:InvokeModel"
        Resource = "arn:aws:bedrock:${local.region}::foundation-model/amazon.nova-micro-v1:0"
      },
    ]
  })
}

# Extraction: Textract has no resource-level permissions, hence "*".
resource "aws_iam_policy" "textract" {
  name = "SpendTrackerTextractDev"

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ReadReceiptObjects"
        Effect   = "Allow"
        Action   = "s3:GetObject"
        Resource = "${local.receipts_bucket_arn}/spends/*"
      },
      {
        Sid      = "AnalyzeExpenses"
        Effect   = "Allow"
        Action   = ["textract:AnalyzeExpense", "textract:DetectDocumentText"]
        Resource = "*"
      },
    ]
  })
}

resource "aws_iam_user_policy_attachment" "s3" {
  user       = aws_iam_user.backend.name
  policy_arn = aws_iam_policy.s3.arn
}

resource "aws_iam_user_policy_attachment" "sqs" {
  user       = aws_iam_user.backend.name
  policy_arn = aws_iam_policy.sqs.arn
}

resource "aws_iam_user_policy_attachment" "bedrock" {
  user       = aws_iam_user.backend.name
  policy_arn = aws_iam_policy.bedrock.arn
}

resource "aws_iam_user_policy_attachment" "textract" {
  user       = aws_iam_user.backend.name
  policy_arn = aws_iam_policy.textract.arn
}

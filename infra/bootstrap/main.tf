# Bootstrap stack (F-10.2). The developer applies it once with administrator credentials.
# It creates the Terraform state bucket, the GitHub OIDC identity provider,
# and the GitHub deploy role. The deploy role has no permissions here.
# The main stack (F-10.3) attaches the deploy permissions.

locals {
  state_bucket_name  = "cruise-portal-tfstate-ba4468"
  github_repository  = "zylee5/cruise-portal"
  github_environment = "production"
  # The repository uses GitHub immutable subject claims: "<owner>@<owner ID>/<repository>@<repository ID>".
  # A renamed, deleted, or re-created repository with the same name cannot match these IDs.
  # Read them with: gh api repos/zylee5/cruise-portal/actions/oidc/customization/sub
  github_subject_repository = "zylee5@76907194/cruise-portal@1436882683"
  github_oidc_host          = "token.actions.githubusercontent.com"
}

# ---------------------------------------------------------------------------
# 1. Terraform state bucket
# ---------------------------------------------------------------------------

resource "aws_s3_bucket" "state" {
  bucket = local.state_bucket_name

  # Terraform refuses to delete the bucket that holds its own state.
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_ownership_controls" "state" {
  bucket = aws_s3_bucket.state.id

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "state" {
  bucket = aws_s3_bucket.state.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_versioning" "state" {
  bucket = aws_s3_bucket.state.id

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "state" {
  bucket = aws_s3_bucket.state.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

# Keep earlier state versions for 90 days, then delete them.
resource "aws_s3_bucket_lifecycle_configuration" "state" {
  bucket = aws_s3_bucket.state.id

  rule {
    id     = "expire-old-state-versions"
    status = "Enabled"

    filter {}

    noncurrent_version_expiration {
      noncurrent_days = 90
    }

    abort_incomplete_multipart_upload {
      days_after_initiation = 7
    }
  }

  depends_on = [aws_s3_bucket_versioning.state]
}

# Refuse every request that does not use HTTPS.
data "aws_iam_policy_document" "state_tls_only" {
  statement {
    sid     = "DenyInsecureTransport"
    effect  = "Deny"
    actions = ["s3:*"]

    principals {
      type        = "*"
      identifiers = ["*"]
    }

    resources = [
      aws_s3_bucket.state.arn,
      "${aws_s3_bucket.state.arn}/*",
    ]

    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }
}

resource "aws_s3_bucket_policy" "state" {
  bucket = aws_s3_bucket.state.id
  policy = data.aws_iam_policy_document.state_tls_only.json

  depends_on = [aws_s3_bucket_public_access_block.state]
}

# ---------------------------------------------------------------------------
# 2. GitHub OIDC identity provider
# ---------------------------------------------------------------------------

resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://${local.github_oidc_host}"
  client_id_list = ["sts.amazonaws.com"]
}

# ---------------------------------------------------------------------------
# 3. GitHub deploy role (no permissions in this stack)
# ---------------------------------------------------------------------------

# Only a workflow job of this repository in the production environment can
# assume the role. Branches, pull requests, and other repositories cannot.
data "aws_iam_policy_document" "deploy_trust" {
  statement {
    sid     = "GitHubProductionEnvironmentOnly"
    effect  = "Allow"
    actions = ["sts:AssumeRoleWithWebIdentity"]

    principals {
      type        = "Federated"
      identifiers = [aws_iam_openid_connect_provider.github.arn]
    }

    condition {
      test     = "StringEquals"
      variable = "${local.github_oidc_host}:aud"
      values   = ["sts.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "${local.github_oidc_host}:sub"
      values   = ["repo:${local.github_subject_repository}:environment:${local.github_environment}"]
    }
  }
}

resource "aws_iam_role" "github_deploy" {
  name                 = "cruise-portal-github-deploy"
  description          = "GitHub Actions deploy role for the production environment of ${local.github_repository}"
  assume_role_policy   = data.aws_iam_policy_document.deploy_trust.json
  max_session_duration = 3600
}

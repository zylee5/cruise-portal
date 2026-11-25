# Server and its role (F-10 contract, Decisions 1, 2, 6a, 7, 8, and 8a).

# Latest Amazon Linux 2023 ARM64 image when Terraform creates the server.
data "aws_ssm_parameter" "al2023_arm64" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
}

# ---------------------------------------------------------------------------
# Instance role
# ---------------------------------------------------------------------------

data "aws_iam_policy_document" "server_trust" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["ec2.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "server" {
  name               = "cruise-portal-server"
  description        = "Cruise Portal server instance role"
  assume_role_policy = data.aws_iam_policy_document.server_trust.json
}

# Systems Manager access. Administrators use it instead of SSH.
resource "aws_iam_role_policy_attachment" "server_ssm" {
  role       = aws_iam_role.server.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

# Memory and disk metrics (F-10.9).
resource "aws_iam_role_policy_attachment" "server_cloudwatch_agent" {
  role       = aws_iam_role.server.name
  policy_arn = "arn:aws:iam::aws:policy/CloudWatchAgentServerPolicy"
}

locals {
  parameter_path_arn = "arn:aws:ssm:${data.aws_region.current.region}:${data.aws_caller_identity.current.account_id}:parameter/cruise-portal/prod"
}

data "aws_iam_policy_document" "server" {
  statement {
    sid       = "EcrSignIn"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  statement {
    sid = "EcrPullAppImages"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:GetDownloadUrlForLayer",
    ]
    resources = [for repository in aws_ecr_repository.app : repository.arn]
  }

  statement {
    sid = "ReadProductionParameters"
    actions = [
      "ssm:GetParameter",
      "ssm:GetParameters",
      "ssm:GetParametersByPath",
    ]
    resources = [
      local.parameter_path_arn,
      "${local.parameter_path_arn}/*",
    ]
  }

  # SecureString parameters use the AWS managed key of Parameter Store.
  statement {
    sid       = "DecryptParametersThroughSsm"
    actions   = ["kms:Decrypt"]
    resources = ["*"]

    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["ssm.${data.aws_region.current.region}.amazonaws.com"]
    }
  }

  # The backend checks the bucket at startup. That check needs the list permission.
  statement {
    sid       = "ListMenuFileBucket"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.private["menus"].arn]
  }

  statement {
    sid = "ReadWriteDeleteMenuFiles"
    actions = [
      "s3:GetObject",
      "s3:PutObject",
      "s3:DeleteObject",
    ]
    resources = ["${aws_s3_bucket.private["menus"].arn}/*"]
  }

  # Write only. The server cannot read or delete earlier backups.
  statement {
    sid       = "WriteBackups"
    actions   = ["s3:PutObject"]
    resources = ["${aws_s3_bucket.private["backups"].arn}/*"]
  }
}

resource "aws_iam_role_policy" "server" {
  name   = "cruise-portal-server"
  role   = aws_iam_role.server.id
  policy = data.aws_iam_policy_document.server.json
}

resource "aws_iam_instance_profile" "server" {
  name = "cruise-portal-server"
  role = aws_iam_role.server.name
}

# ---------------------------------------------------------------------------
# Server
# ---------------------------------------------------------------------------

resource "aws_instance" "server" {
  ami                         = data.aws_ssm_parameter.al2023_arm64.insecure_value
  instance_type               = "t4g.small"
  subnet_id                   = aws_subnet.public.id
  vpc_security_group_ids      = [aws_security_group.server.id]
  iam_instance_profile        = aws_iam_instance_profile.server.name
  associate_public_ip_address = true
  disable_api_termination     = true
  monitoring                  = false
  user_data                   = file("${path.module}/user-data.sh")

  # Standard CPU credits. The server slows down at its CPU limit instead of adding a charge.
  credit_specification {
    cpu_credits = "standard"
  }

  # IMDSv2 only. Hop limit 2 lets containers use the server role.
  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 2
  }

  root_block_device {
    volume_type           = "gp3"
    volume_size           = 20
    encrypted             = true
    delete_on_termination = true
  }

  tags        = { Name = "cruise-portal-server" }
  volume_tags = { Name = "cruise-portal-server" }

  # A new image release or a changed first-boot script must not replace the server and its database.
  lifecycle {
    ignore_changes = [ami, user_data]
  }
}

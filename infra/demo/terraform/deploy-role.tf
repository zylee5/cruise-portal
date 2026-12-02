# Permissions of the GitHub deploy role (F-10 contract, Decisions 1a, 8a, and 9).
# The bootstrap stack created the role with no permissions. Only the demo environment can assume it.
# The role cannot read Parameter Store. The server reads the secrets with its own role.

data "aws_iam_role" "github_deploy" {
  name = "cruise-portal-github-deploy"
}

locals {
  server_arn = aws_instance.server.arn
}

data "aws_iam_policy_document" "github_deploy" {
  statement {
    sid       = "EcrSignIn"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  # Push the three images. Read image details to skip an image that already exists.
  statement {
    sid = "EcrPushAppImages"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:CompleteLayerUpload",
      "ecr:DescribeImages",
      "ecr:GetDownloadUrlForLayer",
      "ecr:InitiateLayerUpload",
      "ecr:PutImage",
      "ecr:UploadLayerPart",
    ]
    resources = [for repository in aws_ecr_repository.app : repository.arn]
  }

  # Run only the Terraform-managed deploy and reset documents on this server (SEC-10).
  statement {
    sid     = "RunDeployCommandOnServer"
    actions = ["ssm:SendCommand"]
    resources = [
      local.server_arn,
      aws_ssm_document.demo_deploy.arn,
      aws_ssm_document.demo_reset.arn,
    ]
  }

  # These read actions do not support resource-level permissions.
  statement {
    sid = "ReadCommandResultsAndServerState"
    actions = [
      "ssm:GetCommandInvocation",
      "ssm:ListCommandInvocations",
      "ec2:DescribeInstances",
      "ec2:DescribeInstanceStatus",
    ]
    resources = ["*"]
  }

  # The "Start or stop server" workflow (Decision 1a). This server only.
  statement {
    sid       = "StartStopServerOnly"
    actions   = ["ec2:StartInstances", "ec2:StopInstances"]
    resources = [local.server_arn]
  }
}

resource "aws_iam_role_policy" "github_deploy" {
  name   = "cruise-portal-github-deploy"
  role   = data.aws_iam_role.github_deploy.name
  policy = data.aws_iam_policy_document.github_deploy.json
}

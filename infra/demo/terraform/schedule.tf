# Server running hours (F-10 contract, Decision 1a).
# Start at 08:30 and stop at 20:00, Monday to Friday, Asia/Kuala_Lumpur.

locals {
  server_timezone = "Asia/Kuala_Lumpur"

  server_schedules = {
    start = {
      expression = "cron(30 8 ? * MON-FRI *)"
      action     = "startInstances"
    }
    stop = {
      expression = "cron(0 20 ? * MON-FRI *)"
      action     = "stopInstances"
    }
  }
}

data "aws_iam_policy_document" "scheduler_trust" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["scheduler.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [data.aws_caller_identity.current.account_id]
    }
  }
}

resource "aws_iam_role" "scheduler" {
  name               = "cruise-portal-server-scheduler"
  description        = "Starts and stops the Cruise Portal server only"
  assume_role_policy = data.aws_iam_policy_document.scheduler_trust.json
}

data "aws_iam_policy_document" "scheduler" {
  statement {
    sid       = "StartStopServerOnly"
    actions   = ["ec2:StartInstances", "ec2:StopInstances"]
    resources = [aws_instance.server.arn]
  }
}

resource "aws_iam_role_policy" "scheduler" {
  name   = "cruise-portal-server-scheduler"
  role   = aws_iam_role.scheduler.id
  policy = data.aws_iam_policy_document.scheduler.json
}

resource "aws_scheduler_schedule" "server" {
  for_each = local.server_schedules

  name                         = "cruise-portal-server-${each.key}"
  description                  = "${title(each.key)} the Cruise Portal server on weekdays"
  schedule_expression          = each.value.expression
  schedule_expression_timezone = local.server_timezone

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = "arn:aws:scheduler:::aws-sdk:ec2:${each.value.action}"
    role_arn = aws_iam_role.scheduler.arn
    input    = jsonencode({ InstanceIds = [aws_instance.server.id] })
  }
}

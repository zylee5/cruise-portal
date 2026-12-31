# CloudWatch alarms for the M1–M3 demo (F-10 contract, Decision 11).
locals {
  server_alarms = {
    ec2-status = {
      namespace   = "AWS/EC2"
      metric_name = "StatusCheckFailed"
      threshold   = 0
      description = "An EC2 status check failed."
    }
    disk = {
      namespace   = "CruisePortal"
      metric_name = "disk_used_percent"
      threshold   = 80
      description = "Root disk use exceeds 80 percent."
    }
    memory = {
      namespace   = "CruisePortal"
      metric_name = "mem_used_percent"
      threshold   = 90
      description = "Memory use exceeds 90 percent."
    }
  }
  backup_alarm_name = "cruise-portal-backup-stale"
  alarm_names       = concat([for name in keys(local.server_alarms) : "cruise-portal-${name}"], [local.backup_alarm_name])
}

resource "aws_sns_topic" "alarms" {
  name = "cruise-portal-alarms"
}

data "aws_iam_policy_document" "alarm_topic" {
  statement {
    sid       = "PublishApprovedCloudWatchAlarms"
    actions   = ["sns:Publish"]
    resources = [aws_sns_topic.alarms.arn]

    principals {
      type        = "Service"
      identifiers = ["cloudwatch.amazonaws.com"]
    }

    condition {
      test     = "ArnEquals"
      variable = "aws:SourceArn"
      values = [
        for name in local.alarm_names :
        "arn:aws:cloudwatch:${data.aws_region.current.region}:${data.aws_caller_identity.current.account_id}:alarm:${name}"
      ]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [data.aws_caller_identity.current.account_id]
    }
  }
}

resource "aws_sns_topic_policy" "alarms" {
  arn    = aws_sns_topic.alarms.arn
  policy = data.aws_iam_policy_document.alarm_topic.json
}

resource "aws_sns_topic_subscription" "alarm_email" {
  topic_arn = aws_sns_topic.alarms.arn
  protocol  = "email"
  endpoint  = var.alert_email
}

resource "aws_cloudwatch_metric_alarm" "server" {
  for_each = local.server_alarms

  alarm_name          = "cruise-portal-${each.key}"
  alarm_description   = each.value.description
  namespace           = each.value.namespace
  metric_name         = each.value.metric_name
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = each.value.threshold
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]

  dimensions = { InstanceId = aws_instance.server.id }

  depends_on = [aws_sns_topic_policy.alarms]
}

resource "aws_cloudwatch_metric_alarm" "backup_stale" {
  alarm_name          = local.backup_alarm_name
  alarm_description   = "No successful backup in the last 74 completed hourly periods."
  namespace           = "CruisePortal"
  metric_name         = "BackupSuccess"
  statistic           = "Maximum"
  period              = 3600
  evaluation_periods  = 74
  datapoints_to_alarm = 74
  comparison_operator = "LessThanThreshold"
  threshold           = 1
  treat_missing_data  = "breaching"
  # Paused while weekday automatic server start is disabled so a parked server does not alert.
  actions_enabled = false
  alarm_actions   = [aws_sns_topic.alarms.arn]

  # CloudWatch reads only the 74 completed hours in this window.
  evaluation_window {
    wall_clock_window {
      timezone = "UTC"
    }
  }

  depends_on = [aws_sns_topic_policy.alarms]
}

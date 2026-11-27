# Monthly budget (F-10 contract, Decisions 8 and 8a).
# It sends email only. It does not stop spending.
# It measures cost before credits. With credits included, the cost is zero and no alert is sent.

resource "aws_budgets_budget" "monthly" {
  name         = "cruise-portal-monthly"
  budget_type  = "COST"
  limit_amount = "15"
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  cost_types {
    include_credit = false
    include_refund = false
  }

  dynamic "notification" {
    for_each = [80, 100]

    content {
      comparison_operator        = "GREATER_THAN"
      threshold                  = notification.value
      threshold_type             = "PERCENTAGE"
      notification_type          = "ACTUAL"
      subscriber_email_addresses = [var.alert_email]
    }
  }
}

# OPS-04 — Add post-credit out-of-pocket AWS Budget alert

- **Task ID:** `OPS-04`
- **Status:** Approved
- **Branch:** `task/OPS-04-out-of-pocket-budget-alert`

## 1. Summary

Added a second monthly AWS Cost Budget (`cruise-portal-out-of-pocket`) in Terraform with a USD 0.01 threshold and `include_credit = true`. While Free Tier credits cover all demo charges, net spend stays USD 0.00. If credits expire, are forfeited, or run out and any actual charge exceeds USD 0.01, AWS Budgets sends an email alert to `var.alert_email`. The existing USD 15 pre-credit budget (`cruise-portal-monthly`) remains unchanged.

## 2. Changes Made

- [infra/demo/terraform/budget.tf](../../infra/demo/terraform/budget.tf): Added `aws_budgets_budget.out_of_pocket` (`limit_amount = "0.01"`, `include_credit = true`, `include_refund = true`, `ACTUAL` notification at `> 100%` to `var.alert_email`).

## 3. Automated Verification

- **1 January 2027 (Antigravity):**
  - `terraform fmt -check -recursive -diff infra` and `terraform -chdir=infra/demo/terraform validate -no-color`: Passed (`Success! The configuration is valid.`).
  - `AWS_PROFILE=mv-admin terraform -chdir=infra/demo/terraform plan -no-color`: Passed (`1 to add, 0 to change, 0 to destroy`).
  - `AWS_PROFILE=mv-admin terraform -chdir=infra/demo/terraform apply -auto-approve -no-color`: Passed (`1 added, 0 changed, 0 destroyed`).
  - `aws budgets describe-budgets`: Confirmed both `cruise-portal-monthly` (`15.0 USD`, `IncludeCredit=False`) and `cruise-portal-out-of-pocket` (`0.01 USD`, `IncludeCredit=True`, `IncludeRefund=True`) exist.

## 4. Issues / Review Notes

None. Standard AWS Cost Budgets without automated actions incur no monthly fee.

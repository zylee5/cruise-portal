variable "alert_email" {
  description = "Email address for budget alerts and CloudWatch alarms (F-10 contract, U2). Set it in terraform.tfvars. Git ignores that file."
  type        = string
  sensitive   = true

  validation {
    condition     = can(regex("^[^@[:space:]]+@[^@[:space:]]+\\.[^@[:space:]]+$", var.alert_email))
    error_message = "Set alert_email to a valid email address."
  }
}

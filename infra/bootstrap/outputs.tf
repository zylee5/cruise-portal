output "state_bucket_name" {
  description = "S3 bucket that holds the Terraform state of all stacks."
  value       = aws_s3_bucket.state.bucket
}

output "github_deploy_role_name" {
  description = "IAM role that the production GitHub environment assumes. The main stack attaches its permissions."
  value       = aws_iam_role.github_deploy.name
}

output "github_deploy_role_arn" {
  description = "Set this value as the AWS_DEPLOY_ROLE_ARN variable of the production GitHub environment (F-10.7). Do not commit it."
  value       = aws_iam_role.github_deploy.arn
}

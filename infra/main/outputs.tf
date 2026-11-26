output "server_instance_id" {
  description = "EC2 instance ID of the server. The workflows use it (F-10.7)."
  value       = aws_instance.server.id
}

output "server_role_name" {
  description = "Instance role of the server."
  value       = aws_iam_role.server.name
}

output "image_repository_urls" {
  description = "ECR repository URLs of the backend, passenger, staff, and fixtures images. They contain the account ID. Do not commit them."
  value       = { for name, repository in aws_ecr_repository.app : name => repository.repository_url }
}

output "menu_bucket_name" {
  description = "Value of MENU_STORAGE_BUCKET on the server (F-10.4)."
  value       = aws_s3_bucket.private["menus"].bucket
}

output "backup_bucket_name" {
  description = "Bucket for database backups (F-10.9)."
  value       = aws_s3_bucket.private["backups"].bucket
}

output "github_deploy_role_arn" {
  description = "Set this value as the AWS_DEPLOY_ROLE_ARN variable of the production GitHub environment. Do not commit it."
  value       = data.aws_iam_role.github_deploy.arn
}

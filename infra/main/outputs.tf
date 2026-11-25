output "server_instance_id" {
  description = "EC2 instance ID of the server. The workflows use it (F-10.7)."
  value       = aws_instance.server.id
}

output "server_role_name" {
  description = "Instance role of the server."
  value       = aws_iam_role.server.name
}

output "backend_repository_url" {
  description = "ECR repository URL of the backend image. It contains the account ID. Do not commit it."
  value       = aws_ecr_repository.backend.repository_url
}

output "menu_bucket_name" {
  description = "Value of MENU_STORAGE_BUCKET on the server (F-10.4)."
  value       = aws_s3_bucket.private["menus"].bucket
}

output "backup_bucket_name" {
  description = "Bucket for database backups (F-10.9)."
  value       = aws_s3_bucket.private["backups"].bucket
}

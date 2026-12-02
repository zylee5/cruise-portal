# Custom Systems Manager Command Documents replacing AWS-RunShellScript (SEC-10, CAND-33).
# Changes to infra/demo/compose.yaml or infra/demo/server/* take effect on the server only after terraform apply.

locals {
  demo_server_files = [
    { name = "compose.yaml", path = "${path.module}/../compose.yaml", mode = "0400" },
    { name = "deploy.sh", path = "${path.module}/../server/deploy.sh", mode = "0500" },
    { name = "reset-demo.sh", path = "${path.module}/../server/reset-demo.sh", mode = "0500" },
    { name = "cloudwatch-agent.json", path = "${path.module}/../server/cloudwatch-agent.json", mode = "0400" },
    { name = "backup.sh", path = "${path.module}/../server/backup.sh", mode = "0500" },
    { name = "refresh-menu-identity.sh", path = "${path.module}/../server/refresh-menu-identity.sh", mode = "0500" },
    { name = "staff-cli.sh", path = "${path.module}/../server/staff-cli.sh", mode = "0500" },
  ]
}

resource "aws_ssm_document" "demo_deploy" {
  name            = "cruise-portal-demo-deploy"
  document_type   = "Command"
  document_format = "JSON"

  content = jsonencode({
    schemaVersion = "2.2"
    description   = "Write Terraform-approved Cruise Portal demo server files and run deploy.sh with validated parameters."
    parameters = {
      DeployTag = {
        type           = "String"
        description    = "Full 40-character commit SHA image tag"
        allowedPattern = "^[0-9a-f]{40}$"
      }
      Registry = {
        type           = "String"
        description    = "ECR registry host in ap-southeast-1"
        allowedPattern = "^[0-9]{12}\\.dkr\\.ecr\\.ap-southeast-1\\.amazonaws\\.com$"
      }
    }
    mainSteps = [
      {
        action = "aws:runShellScript"
        name   = "deploy"
        inputs = {
          timeoutSeconds = "900"
          runCommand = concat(
            [
              "set -euo pipefail",
              "umask 077",
              "app=/opt/cruise-portal",
              "mkdir -p \"$app\"",
              "chmod 0711 \"$app\"",
            ],
            [
              for f in local.demo_server_files :
              "printf '%s' '${filebase64(f.path)}' | base64 -d > \"$app/.${f.name}.new\" && chmod ${f.mode} \"$app/.${f.name}.new\" && mv -f \"$app/.${f.name}.new\" \"$app/${f.name}\""
            ],
            [
              "DEPLOY_TAG='{{ DeployTag }}' REGISTRY='{{ Registry }}' bash \"$app/deploy.sh\"",
            ],
          )
        }
      },
    ]
  })
}

resource "aws_ssm_document" "demo_reset" {
  name            = "cruise-portal-demo-reset"
  document_type   = "Command"
  document_format = "JSON"

  content = jsonencode({
    schemaVersion = "2.2"
    description   = "Reset the Cruise Portal demo dataset using the installed server script."
    mainSteps = [
      {
        action = "aws:runShellScript"
        name   = "reset"
        inputs = {
          timeoutSeconds = "600"
          runCommand = [
            "bash /opt/cruise-portal/reset-demo.sh",
          ]
        }
      },
    ]
  })
}

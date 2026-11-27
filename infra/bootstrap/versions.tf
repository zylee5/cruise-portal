# Terraform and provider versions for the bootstrap stack (F-10 contract, Decision 8).
# S3 native state locking (use_lockfile) needs Terraform 1.10 or later.
# The AWS provider version is exact. Change it on purpose only, then run `terraform init -upgrade`.

terraform {
  required_version = "~> 1.17.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "6.74.0"
    }
  }
}

provider "aws" {
  region = "ap-southeast-1"

  default_tags {
    tags = {
      Project     = "cruise-portal"
      Stack       = "bootstrap"
      Environment = "shared"
      ManagedBy   = "terraform"
    }
  }
}

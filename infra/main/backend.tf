# The main stack keeps its state in the bootstrap state bucket, under its own key.

terraform {
  backend "s3" {
    bucket       = "cruise-portal-tfstate-ba4468"
    key          = "main/terraform.tfstate"
    region       = "ap-southeast-1"
    encrypt      = true
    use_lockfile = true
  }
}

# The demo stack keeps its state in the bootstrap state bucket, under its own key (F-10 contract, Decision 14).

terraform {
  backend "s3" {
    bucket       = "cruise-portal-tfstate-ba4468"
    key          = "demo/terraform.tfstate"
    region       = "ap-southeast-1"
    encrypt      = true
    use_lockfile = true
  }
}

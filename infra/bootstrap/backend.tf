# The bootstrap stack keeps its state in the bucket that it creates.
# The first apply used local state. `terraform init -migrate-state` moved it here.

terraform {
  backend "s3" {
    bucket       = "cruise-portal-tfstate-ba4468"
    key          = "bootstrap/terraform.tfstate"
    region       = "ap-southeast-1"
    encrypt      = true
    use_lockfile = true
  }
}

# Image repositories (F-10 contract, Decisions 3, 8, and 9): the backend and the two SPA images.
# The deploy workflow tags each image with its commit SHA. A tag cannot change.

locals {
  # fixtures: the demo seeder image (F-10 contract, Decision 10).
  image_repositories = toset(["backend", "passenger", "staff", "fixtures"])
}

resource "aws_ecr_repository" "app" {
  for_each = local.image_repositories

  name                 = "cruise-portal-${each.key}"
  image_tag_mutability = "IMMUTABLE"

  image_scanning_configuration {
    scan_on_push = true
  }

  encryption_configuration {
    encryption_type = "AES256"
  }
}

# Keep the 5 newest images. This keeps at least the current and the previous image.
resource "aws_ecr_lifecycle_policy" "app" {
  for_each = aws_ecr_repository.app

  repository = each.value.name

  policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Delete untagged images after 1 day"
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 1
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "Keep the 5 newest images"
        selection = {
          tagStatus   = "any"
          countType   = "imageCountMoreThan"
          countNumber = 5
        }
        action = { type = "expire" }
      },
    ]
  })
}

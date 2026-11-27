data "aws_iam_policy_document" "menu_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "AWS"
      identifiers = [aws_iam_role.server.arn]
    }
  }
}

resource "aws_iam_role" "menu" {
  name               = "cruise-portal-menu"
  assume_role_policy = data.aws_iam_policy_document.menu_trust.json
}

data "aws_iam_policy_document" "menu" {
  statement {
    sid       = "ListMenuFileBucket"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.private["menus"].arn]
  }

  statement {
    sid = "ReadWriteDeleteMenuFiles"
    actions = [
      "s3:GetObject",
      "s3:PutObject",
      "s3:DeleteObject",
    ]
    resources = ["${aws_s3_bucket.private["menus"].arn}/*"]
  }
}

resource "aws_iam_role_policy" "menu" {
  name   = "menu-storage"
  role   = aws_iam_role.menu.id
  policy = data.aws_iam_policy_document.menu.json
}

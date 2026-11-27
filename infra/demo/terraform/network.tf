# Network (F-10 contract, Decisions 2 and 8).
# One public subnet. The server connects out only. Nothing on the internet can connect in.

locals {
  availability_zone = "ap-southeast-1a"
}

resource "aws_vpc" "main" {
  cidr_block           = "10.20.0.0/16"
  enable_dns_support   = true
  enable_dns_hostnames = true

  tags = { Name = "cruise-portal" }
}

resource "aws_internet_gateway" "main" {
  vpc_id = aws_vpc.main.id

  tags = { Name = "cruise-portal" }
}

resource "aws_subnet" "public" {
  vpc_id                  = aws_vpc.main.id
  cidr_block              = "10.20.1.0/24"
  availability_zone       = local.availability_zone
  map_public_ip_on_launch = true

  tags = { Name = "cruise-portal-public" }
}

resource "aws_route_table" "public" {
  vpc_id = aws_vpc.main.id

  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.main.id
  }

  tags = { Name = "cruise-portal-public" }
}

resource "aws_route_table_association" "public" {
  subnet_id      = aws_subnet.public.id
  route_table_id = aws_route_table.public.id
}

# Remove all rules from the default security group of the VPC. Nothing uses it.
resource "aws_default_security_group" "main" {
  vpc_id = aws_vpc.main.id
}

# The server security group has no inbound rules (Decision 2).
resource "aws_security_group" "server" {
  name                   = "cruise-portal-server"
  description            = "Cruise Portal server. No inbound rules. Outbound only."
  vpc_id                 = aws_vpc.main.id
  revoke_rules_on_delete = true

  tags = { Name = "cruise-portal-server" }
}

# Outbound traffic: package downloads, ECR, AWS APIs, and the Cloudflare Tunnel.
resource "aws_vpc_security_group_egress_rule" "server_all" {
  security_group_id = aws_security_group.server.id
  description       = "All outbound traffic"
  ip_protocol       = "-1"
  cidr_ipv4         = "0.0.0.0/0"
}

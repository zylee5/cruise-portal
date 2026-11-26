#!/usr/bin/env bash
# Immutable multi-platform image references, verified on 3 November 2026.
readonly ACTIONLINT_IMAGE='rhysd/actionlint@sha256:887a259a5a534f3c4f36cb02dca341673c6089431057242cdc931e9f133147e9' # 1.7.7
readonly AMAZONLINUX_IMAGE='amazonlinux@sha256:edd3297df7d444ab9a7896b763d5305d4bab57d2fb3943e831c1713b97d32d9d' # 2023, verified on 26 November 2026
readonly NODE_IMAGE='node@sha256:c86ecead9e55a5210ac1727de38a4ca840bf03dcaf34dc9749addbf383b1920c' # 24-bookworm-slim
readonly GITLEAKS_IMAGE='zricethezav/gitleaks@sha256:c00b6bd0aeb3071cbcb79009cb16a60dd9e0a7c60e2be9ab65d25e6bc8abbb7f' # 8.30.1
readonly TERRAFORM_IMAGE='hashicorp/terraform@sha256:6e9c1e647c31a960dc9b59e13272f9111d90010c10b717f77ffb324767660475' # 1.17.2, verified on 25 November 2026
readonly TRIVY_IMAGE='aquasec/trivy@sha256:790fd66d1697395d8693d1acaa1ea702406a20f109b6fc7bac8db623eca6c06c' # 0.76.1
export ACTIONLINT_IMAGE AMAZONLINUX_IMAGE NODE_IMAGE GITLEAKS_IMAGE TERRAFORM_IMAGE TRIVY_IMAGE

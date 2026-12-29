#!/usr/bin/env bash
# Uploads frontend/dist to the stack's site bucket and checks that the site answers.
# usage: infra/publish-site.sh <stack> [aws options, such as --profile x]
set -euo pipefail
stack=$1
shift
cd "$(dirname "$0")/../frontend/dist"

output() {
    aws "$@" cloudformation describe-stacks --stack-name "$stack" \
        --query "Stacks[0].Outputs[?OutputKey=='$key'].OutputValue" --output text
}
key=SiteBucket; bucket=$(output "$@")
key=DistributionId; distribution=$(output "$@")
key=Url; url=$(output "$@")

# Built files have a hash in their name, so browsers may keep them for good. They go
# first and old ones stay, so a page opened before the deploy still finds its files.
aws "$@" s3 sync assets "s3://$bucket/assets" --only-show-errors \
    --cache-control "public, max-age=31536000, immutable"
aws "$@" s3 sync . "s3://$bucket" --only-show-errors --exclude "assets/*" --exclude index.html \
    --cache-control "public, max-age=86400"
aws "$@" s3 cp index.html "s3://$bucket/index.html" --only-show-errors --cache-control "no-cache"
aws "$@" cloudfront create-invalidation --distribution-id "$distribution" \
    --paths /index.html / --query Invalidation.Status --output text

curl -fsS --retry 5 --retry-all-errors -o /dev/null "$url/"
curl -fsS --retry 5 --retry-all-errors -o /dev/null "$url/api/products?page=0&size=1"
echo "Live at $url"

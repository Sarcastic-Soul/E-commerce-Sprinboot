#!/usr/bin/env bash
# Deletes everything load/up.sh made, the test database included.
#
#   load/down.sh [aws options]
set -euo pipefail
aws=(aws "$@")
output() {
    "${aws[@]}" cloudformation describe-stacks --stack-name brutshop-load-data \
        --query "Stacks[0].Outputs[?OutputKey=='$1'].OutputValue" --output text
}
database=$(output DatabaseId)
images=$(output ImageBucket)

"${aws[@]}" cloudformation delete-stack --stack-name brutshop-load
"${aws[@]}" cloudformation wait stack-delete-complete --stack-name brutshop-load
"${aws[@]}" cloudformation delete-stack --stack-name brutshop-load-data
"${aws[@]}" cloudformation wait stack-delete-complete --stack-name brutshop-load-data
# The data template keeps these two on purpose when its stack goes.
"${aws[@]}" dsql delete-cluster --identifier "$database" --query status --output text
"${aws[@]}" s3 rb "s3://$images" --force
"${aws[@]}" ssm delete-parameters --names /brutshop/load/{JWT_SECRET,RAZORPAY_KEY_ID,RAZORPAY_KEY_SECRET,RAZORPAY_WEBHOOK_SECRET} \
    --query DeletedParameters --output text

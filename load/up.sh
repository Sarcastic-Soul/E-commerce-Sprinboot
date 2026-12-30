#!/usr/bin/env bash
# Builds a separate copy of the shop for load tests: own database, own address, made-up
# payments. Never point the tests at the live shop. Needs Java 25, Maven, SAM and Docker.
#
#   load/up.sh [aws options]      then run the tests as it prints, and load/down.sh after
set -euo pipefail
cd "$(dirname "$0")/.."
aws=(aws "$@")

"${aws[@]}" cloudformation deploy --stack-name brutshop-load-data --template-file infra/data.yaml \
    --parameter-overrides Stage=load Protect=false
db=$("${aws[@]}" cloudformation describe-stacks --stack-name brutshop-load-data \
    --query "Stacks[0].Outputs[?OutputKey=='DatabaseEndpoint'].OutputValue" --output text)
for pair in "JWT_SECRET=$(openssl rand -hex 32)" RAZORPAY_KEY_ID=load RAZORPAY_KEY_SECRET=load-test-only-key \
    RAZORPAY_WEBHOOK_SECRET=load-test-only-hook; do
    "${aws[@]}" ssm put-parameter --name "/brutshop/load/${pair%%=*}" --value "${pair#*=}" \
        --type SecureString --overwrite >/dev/null
done

# A build of its own, so the made-up payments can never end up in a normal package.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/infra"
cp infra/app.yaml "$work/infra/"
cp -r backend "$work/backend"
rm -rf "$work/backend/target"
cp load/LoadTestPayments.java "$work/backend/src/main/java/com/anish/e_commerce/service/"
(cd "$work/backend" && mvn -B -ntp -q package -Plambda -DskipTests)

region=${db#*.dsql.}
region=${region%%.*}
# Short-lived keys, for this one step only: they can run out during the deploy below.
(
    eval "$("${aws[@]}" configure export-credentials --format env)"
    AWS_REGION=$region java -cp "$work/backend/target/lambda:$work/backend/target/lambda/lib/*" \
        com.anish.e_commerce.lambda.Migrate "$db"
)
# Product 1 has the 10 units everybody wants; the others never run out.
PGPASSWORD=$("${aws[@]}" dsql generate-db-connect-admin-auth-token --hostname "$db") \
    docker run --rm -i -e PGPASSWORD postgres:17-alpine \
    psql "host=$db user=admin dbname=postgres sslmode=require" -v ON_ERROR_STOP=1 -q <<'SQL'
insert into product (id, name, description, brand, price, category, created_at, available, quantity)
select g, 'Load product ' || g, 'For load tests', 'Load', 99.50, 'ELECTRONICS', now(), true,
       case when g = 1 then 10 else 100000 end
from generate_series(1, 24) g
on conflict (id) do update set quantity = excluded.quantity, available = true, sold_out = false;
alter table product alter column id restart with 1000;
SQL

(cd "$work" && sam deploy -t infra/app.yaml --stack-name brutshop-load --resolve-s3 --capabilities CAPABILITY_IAM \
    --no-confirm-changeset --no-progressbar --no-fail-on-empty-changeset \
    --parameter-overrides Stage=load "Release=$(date +%s)" MaxRequestsPerSecond=2000 "$@")
api=$("${aws[@]}" cloudformation describe-stack-resource --stack-name brutshop-load --logical-resource-id HttpApi \
    --query StackResourceDetail.PhysicalResourceId --output text)
stack=$("${aws[@]}" cloudformation describe-stacks --stack-name brutshop-load --query "Stacks[0].StackId" --output text)
echo "Ready. In load/, run for example:"
echo "  API=https://$api.execute-api.$region.amazonaws.com ORIGIN_SECRET=${stack##*/} HOOK_SECRET=load-test-only-hook k6 run last-units.js"

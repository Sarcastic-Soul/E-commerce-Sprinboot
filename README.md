# BrutShop

An online store whose checkout never sells a unit twice and never loses track of a payment. Spring Boot and React, running serverless on AWS.

[Live app](https://d2nfstpowe3exw.cloudfront.net/) · [Watch 200 buyers fight over 10 units](https://d2nfstpowe3exw.cloudfront.net/rush) · [API docs](https://d2nfstpowe3exw.cloudfront.net/swagger-ui/index.html) · [Demo video](#demo-video)

[![CI](https://github.com/Sarcastic-Soul/E-commerce-Sprinboot/actions/workflows/ci.yml/badge.svg)](https://github.com/Sarcastic-Soul/E-commerce-Sprinboot/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

![BrutShop, a neo-brutalist online store, showing its product grid and cart](docs/cover.png)

## Try it

- **[The Rush](https://d2nfstpowe3exw.cloudfront.net/rush)**: press one button and 200 simulated buyers go after 10 units, through the same stock code as a real checkout. The result is counted in the database afterwards.
- **The shop**: the login page has one-click buttons for both demo accounts, `user` / `user123` and `admin` / `admin123`. The demo admin can look at everything but change nothing.

## Demo video

https://github.com/user-attachments/assets/c6b2bfe3-9f72-48a7-b7c1-e48ace18b262

## What it guarantees

| Promise | How it is kept | How it is checked |
|---|---|---|
| **No unit is sold twice** | One `UPDATE ... WHERE quantity >= ?` checks and takes the stock. The database itself also refuses to go below zero | 500 buyers after 10 units, over HTTP on AWS, three times: 10 orders and 490 refusals each time |
| **One press, one order** | Each checkout carries an idempotency key with a unique index, so a retry returns the first order | An earlier run with far less capacity needed 593 retries and still made 10 orders |
| **A payment still counts if the browser closes** | Razorpay's signed webhook is queued in SQS and recorded by a worker. Reporting the same payment twice changes nothing | Every payment in those runs was reported twice and recorded once |
| **Late money goes back** | If a payment arrives after the order expired or was cancelled, the refund is saved in the same transaction and retried until Razorpay accepts it | Integration tests race payment against expiry and cancellation |
| **Unpaid stock comes back** | Each order sets its own 30-minute timer; an hourly sweep catches any that were missed | Integration tests |

## How it works

```mermaid
graph LR
    Browser --> CDN[CloudFront]
    CDN -->|pages| Site[(S3: site)]
    CDN -->|product images| Images[(S3: images)]
    CDN -->|/api| GW[API Gateway]
    Razorpay -->|signed webhook| CDN
    GW --> API[Lambda: API<br/>Spring Boot, SnapStart]
    API --> DB[(Aurora DSQL)]
    API -->|create order| Razorpay
    API -->|jobs| Q[SQS]
    API -->|expire in 30 min| Timer[EventBridge Scheduler]
    Timer --> Q
    Q --> Worker[Lambda: worker<br/>same code]
    Worker --> DB
    Worker -->|refunds| Razorpay
    Q -->|failed 5 times| DLQ[Dead-letter queue + alarm]
```

**A checkout, step by step**

1. One transaction saves the order as `PENDING` and takes the stock. If any item is short, nothing is saved.
2. Outside the transaction, the API asks Razorpay for a payment. If that fails, the stock goes back and the buyer can try again.
3. The buyer pays. The browser reports it, and so does Razorpay's webhook; whichever is first marks the order `PAID`.
4. If nobody pays in 30 minutes, the timer releases the stock.

Everything runs in Mumbai (`ap-south-1`) and is described in [`infra/`](infra) with AWS SAM. Nothing runs while nobody visits, so there is no server to pay for.

## Measured results

Measured on 30 December 2026. The tests ran against a [separate copy of the stack](load) with its own database, straight at API Gateway from a laptop in India, with a stand-in for Razorpay that answers in 150 ms.

| Test | Result |
|---|---|
| 500 buyers, 10 units, all at once (3 runs) | Each run: 10 paid orders, 490 refused, 0 oversold, 0 left without an answer. The median buyer waited 2.7 to 2.9 s, the slowest 8.2 s |
| 8 buyers checking out back to back for 40 s | 733 paid orders (18 per second), 0 failed; placing an order took 282 ms (median), 337 ms (p95) |
| 30 buyers checking out back to back for 40 s | 2,433 paid orders (61 per second), 0 failed; placing an order took 290 ms (median), 546 ms (p95) |
| Product list at 200 requests per second | 58 ms median, 146 ms p95, 0 failed |
| Product list at about 490 requests per second | 120 ms median, 767 ms p95, 0 failed |
| First request to a new copy, with SnapStart | 1.1 s median, 1.4 s p95 (40 cold starts) |
| The same without SnapStart | 20.4 s median, 24.4 s p95 (40 cold starts) |
| Live site, warm, through CloudFront | 98 ms median (60 requests, 29 December) |

**Why 20 seconds without SnapStart.** Lambda gives a copy 10 s to start. This app needs slightly more, so AWS stops it and starts it again as part of the request. Both cold start rows are Lambda's own times for the start and the request together, without the network.

**What more capacity changed.** On 29 December the AWS account could run only 10 Lambda copies at once. The same 500 buyers then needed 593 retries, the median buyer waited 5.7 s and the slowest 38 s. With room for 1,000 copies nobody had to retry. Part of the wait that is left is the laptop opening 500 connections at once: the order request itself took 0.7 to 1.4 s (median).

To repeat the tests: `load/up.sh`, then the [k6](https://k6.io) scripts and `load/cold-start.py`, then `load/down.sh`.

## Trade-offs

- **Aurora DSQL instead of a regular PostgreSQL.** It costs nothing when idle and takes a connection from every Lambda copy without a pooler. In return it has no waiting locks: when two transactions touch the same row, one fails at commit. Every write therefore runs through a small [retry helper](backend/src/main/java/com/anish/e_commerce/config/TransactionRetrier.java), and the same tests run on both databases.
- **Spring Boot on Lambda with SnapStart.** Starting Spring takes over 10 s, so AWS restores a snapshot of the started app instead (0.5 to 1.1 s). Secrets are read when that snapshot is made, so a new secret needs a new deploy.
- **One codebase, two functions.** The API and the worker are the same package with different entry points, not separate services. There is one place where an order can change state.
- **Stock is held at checkout, not in the cart.** A full cart promises nothing, but nobody can block stock by filling one.

## Known limits

- Razorpay runs in **test mode**; no real money moves.
- The live API takes at most 50 requests per second, to cap the bill. A bigger crowd gets "try again" answers. Trying again is safe, but buyers wait.
- Once a payment is recorded the whole cart is emptied, including anything added while paying.
- The catalogue's rate limit is counted per Lambda copy, so it is loose. Login, sign-up and the Rush are counted in the database and hold across copies.
- One region, and no staging environment.

## Quick start

You need Java 25, Maven, Node 22.22 or newer, pnpm and PostgreSQL with a database called `brutshop` (the `dev` profile logs in as `postgres` / `postgres`).

```bash
git clone https://github.com/Sarcastic-Soul/E-commerce-Sprinboot.git
cd E-commerce-Sprinboot

# 1. Backend on localhost:8080
cp backend/secrets.properties.example backend/secrets.properties    # optional
cd backend && mvn spring-boot:run -Dspring-boot.run.profiles=dev

# 2. Frontend on localhost:3000 (second terminal, from the repo root)
cd frontend && pnpm install && pnpm dev
```

- `-Dspring-boot.run.profiles=dev` is **required**.
- It starts with blank secrets; checkout then needs Razorpay test keys, and image upload stays off without an S3 bucket.
- On first boot Flyway creates the tables, then the demo accounts and 15 sample products are added.
- A `brutshop` database from before Flyway will not start. Recreate it: `dropdb brutshop && createdb brutshop`.

## Features

- **Shop**: search, filters, sorting, wishlist, reviews, "Buy now" without the cart, coupons (try `WELCOME10`), saved addresses, order tracking and cancellation
- **Accounts**: short-lived JWTs and single-use refresh tokens in httpOnly cookies, CSRF protection, roles and ownership checked on the server
- **Admin**: products, orders, coupons, sales charts, CSV export; restocking an item notifies everyone who wished for it

## Tech stack

| Layer | Technologies |
|---|---|
| **Frontend** | React 19, TypeScript 7, Vite 8, TanStack Query, React Router 8, Tailwind CSS 4, Recharts, Phosphor Icons |
| **Backend** | Java 25, Spring Boot 4.1, Spring Security, Spring Data JPA, Flyway, Bucket4j |
| **AWS** | Lambda (SnapStart, ARM), API Gateway, CloudFront, S3, Aurora DSQL, SQS, EventBridge Scheduler, SSM Parameter Store, CloudWatch |
| **Payments** | Razorpay (test mode) |
| **Testing** | JUnit 5, Mockito, Testcontainers, k6 |
| **Delivery** | AWS SAM, GitHub Actions with OIDC (no stored AWS keys), Docker |

## Tests

```bash
cd backend && mvn test
```

Docker must be running: the integration tests start their own PostgreSQL. There are 183 tests; 23 of them run whole orders on a real database, many racing each other (buyers, payments, expiry, cancellations, admin edits). The same 23 also run on a real Aurora DSQL cluster when `DSQL_TEST_URL` and `DSQL_TEST_TOKEN` are set.

## Deployment

A push to `main` runs the tests, then migrates the database, deploys the functions and publishes the site ([`ci.yml`](.github/workflows/ci.yml)).

First time, with the AWS CLI, SAM, Java 25 and Maven:

1. `aws cloudformation deploy --template-file infra/data.yaml --stack-name brutshop-prod-data`
2. Put `JWT_SECRET` (32+ characters), `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET` and `RAZORPAY_WEBHOOK_SECRET` in SSM Parameter Store as `SecureString`s under `/brutshop/prod/`.
3. `aws cloudformation deploy --template-file infra/github.yaml --stack-name brutshop-github --capabilities CAPABILITY_NAMED_IAM`, and save its three outputs as the repository variables `DEPLOY_ROLE_ARN`, `STACK_ROLE_ARN` and `ARTIFACT_BUCKET`.
4. Push to `main`, then add `https://<site>/api/webhooks/razorpay` as a webhook in Razorpay for `payment.captured` and `order.paid`.

The root `Dockerfile` still builds everything into one image for any host that runs containers. It needs `DB_URL`, `DB_USER`, `DB_PASS`, `JWT_SECRET` and `SPRING_PROFILES_ACTIVE=prod`; every other setting is listed in [`application.properties`](backend/src/main/resources/application.properties).

## License

[MIT](LICENSE) © [Anish Kumar](https://github.com/Sarcastic-Soul)

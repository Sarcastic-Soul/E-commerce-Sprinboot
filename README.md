# BrutShop

A neo-brutalist online store with Razorpay checkout, built with Spring Boot and React.

[Live app](https://brutshop.vercel.app/) · [Demo video](#demo-video) · [API docs](https://brutshop.vercel.app/swagger-ui/index.html)

[![CI](https://github.com/Sarcastic-Soul/E-commerce-Sprinboot/actions/workflows/ci.yml/badge.svg)](https://github.com/Sarcastic-Soul/E-commerce-Sprinboot/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

![BrutShop, a neo-brutalist online store, showing its product grid and cart](docs/cover.png)

## Try it

The login page has one-click buttons for both demo accounts. Payments run in Razorpay test mode.

| Role | Username | Password |
|---|---|---|
| Standard user | `user` | `user123` |
| Admin | `admin` | `admin123` |

The site runs on free hosting and the backend sleeps when idle, so the first request can take a few seconds.

## Demo video

https://github.com/user-attachments/assets/c6b2bfe3-9f72-48a7-b7c1-e48ace18b262

## Why it is interesting

- **Two buyers cannot buy the last item.** Stock is reserved with one conditional `UPDATE` when the order is placed, and released if it is not paid within 30 minutes. A test sends 500 buyers after 10 units on a real PostgreSQL: exactly 10 get an order.
- **One press, one order.** Every checkout carries an idempotency key, so a retry or a double click returns the first order instead of reserving stock twice.
- **Payments are checked on the server** by verifying the Razorpay signature. If a payment arrives for an order that already expired, or a paid order is cancelled, the refund is saved with the order change and retried until Razorpay accepts it.
- **Designed for serverless.** Login limits are counted in PostgreSQL so all instances share them, and the container ships a JVM AOT cache to start faster.
- **Secure sessions.** Short-lived JWTs and single-use refresh tokens (stored only as hashes) in httpOnly cookies, with role checks on the server.
- **137 tests**, 13 of them against a real PostgreSQL with concurrent buyers, payments and admin edits.

## How it works

```mermaid
graph TD
    Client[Browser / Client] -->|HTTPS| RateLimiter[Bucket4j Rate Limiter]
    RateLimiter -->|JWT Auth| Security[Spring Security Filter Chain]

    subgraph Spring Boot Backend
        Security --> Controllers[REST Controllers]
        Controllers --> Services[Business Logic Services]
        Services --> Repositories[Spring Data JPA]

        Services -.->|Cache Read/Write| Cache[(Caffeine in-memory cache)]
        Services -.->|Upload Images| Cloudinary[Cloudinary API]
    end

    Repositories --> Database[(PostgreSQL Database)]
```

On Vercel the static frontend and the Spring Boot container run as two services in one project. The root `Dockerfile` can also build React into the JAR for self-hosting. In development Vite proxies `/api` to `localhost:8080`, so no CORS setup is needed.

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
- It starts with blank secrets; only image upload and checkout are affected.
- On first boot Flyway creates the tables, then the demo accounts and 15 sample products are added.
- A `brutshop` database from before Flyway will not start. Recreate it: `dropdb brutshop && createdb brutshop`.

## Features

**Accounts and security**
- JWT access tokens with refresh tokens stored in PostgreSQL
- `ADMIN` and `USER` roles, enforced on client and server
- Ownership checks on carts and notifications
- Rate limits per IP: 10 per minute on login and signup, 120 per minute on the catalog

**Products**
- Server-side pagination, debounced search and cached catalog reads (Caffeine, 60s)
- Filters for category, price range and availability, plus sorting
- Wishlist and product reviews

**Cart and orders**
- Sliding cart drawer with a live count
- Saved addresses and coupon codes (try `WELCOME10`)
- Razorpay checkout
- Order tracking from `PENDING` to `PAID`, `SHIPPED` and `DELIVERED`, with cancellation

**Notifications and admin**
- Restocking a sold-out product notifies everyone who wishlisted it
- Admin dashboard with totals and order charts

## Tech stack

| Layer | Technologies |
|---|---|
| **Frontend** | React 19, TypeScript 7, Vite 8, TanStack Query, React Router 8, Tailwind CSS 4, Axios, Recharts, Phosphor Icons, Sonner, oxlint |
| **Backend** | Spring Boot 4.1 (Java 25), Spring Security with JWT, Spring Data JPA, Bucket4j |
| **Data** | PostgreSQL (Neon in production), Caffeine (in-memory catalog cache) |
| **Integrations** | Razorpay (payments, test mode), Cloudinary (image hosting) |
| **Testing** | JUnit 5, Mockito, Spring Security Test |
| **DevOps** | Docker (multi-stage), Vercel, GitHub Actions |

## Environment variables

Local values live in `backend/secrets.properties` (gitignored + dockerignored); production uses real env vars on Vercel. **Env vars override the file.**

| Variable | Scope | Purpose |
|---|---|---|
| `JWT_SECRET` | **Required in prod** | Signing key, 32+ chars. If unset, a new random key is made each restart, dropping every session. Generate: `openssl rand -base64 48` |
| `DB_URL` `DB_USER` `DB_PASS` | Prod | PostgreSQL; dev uses localhost defaults |
| `SPRING_PROFILES_ACTIVE` | Prod | Set to `prod` |
| `CLOUDINARY_CLOUD_NAME` `_API_KEY` `_API_SECRET` | Optional | Image upload |
| `RAZORPAY_KEY_ID` `_KEY_SECRET` | Optional | Checkout + signature verification. The frontend reads the key ID from `/api/payments/config`, so rotating keys needs no rebuild |
| `DB_POOL_SIZE` `DB_POOL_MIN_IDLE` | Serverless | Hikari pool per instance (default 10 / 2). Use 3 / 0 on Vercel: many small instances each open their own pool |
| `RATE_LIMIT_AUTH_STORE` | Serverless | Where the login/signup limit is counted: `memory` (default) or `postgres`. Use `postgres` when more than one instance serves traffic; catalog limits are always in memory |
| `CLIENT_IP_HEADER` | Serverless | Header with the real client IP for rate limiting. `x-real-ip` on Vercel |
| `APP_SCHEDULING_ENABLED` | Serverless | `false` on Vercel: no process stays up to run the 5-minute order-expiry timer |
| `CRON_SECRET` | Serverless | Enables `GET /api/internal/cleanup` (expire unpaid orders, delete expired refresh tokens and rate-limit rows), which Vercel Cron calls daily with `Authorization: Bearer <secret>` |
| `PORT` | Optional | Port to listen on (default 8080). Vercel sets it |

## Deployment

### Vercel (current)

One Vercel project, two services, set up in [`vercel.json`](vercel.json):

- `frontend/` builds as a static Vite site served from the CDN, so pages load instantly even while the backend is asleep.
- `backend/` runs as a container from [`backend/Dockerfile.vercel`](backend/Dockerfile.vercel) (1 vCPU, 2GB), in `sin1` next to the Neon database.
- `/api/*` and Swagger are routed to the backend on the same domain, so the auth cookies are first-party and third-party cookie blocking does not break login.

```bash
vercel deploy          # preview
vercel deploy --prod   # production
```

The backend scales to zero after 5 minutes without traffic. A cold start takes a few seconds: the image ships a JVM AOT cache and runs the JVM with only the C1 compiler, which roughly halves boot time on one core.

Serverless means no long-running process, so:
- unpaid orders are expired before each checkout (at most once per 5 minutes per instance) and by a daily Vercel Cron call to `/api/internal/cleanup`;
- login/signup rate limits are counted in Postgres so all instances share them; catalog limits stay per instance in memory;
- the catalog cache is per instance with a 60s lifetime, so an admin edit shows everywhere within a minute.

No Redis: Postgres (Neon) is the only backing service.

Request bodies are capped at 4.5MB by Vercel, so image uploads are limited to 4MB.

Push to `main` and Vercel builds and deploys through its GitHub integration. Pull requests get preview deploys. GitHub Actions (`.github/workflows/ci.yml`) only runs the backend tests and the frontend lint and build.

### Self-hosting (single container)

The root `Dockerfile` still builds the frontend into the Spring Boot JAR as one image, for any host that runs Docker (it was used for Render before the move to Vercel).

## Tests

```bash
cd backend && mvn test
```

Docker must be running: the integration tests start their own PostgreSQL.

## License

[MIT](LICENSE) © [Anish Kumar](https://github.com/Sarcastic-Soul)

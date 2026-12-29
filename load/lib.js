import http from "k6/http";
import crypto from "k6/crypto";

export const API = __ENV.API; // the load stack's API Gateway address
const SECRET = __ENV.ORIGIN_SECRET;
const HOOK = __ENV.HOOK_SECRET;

// Every simulated visitor has an own address, so the per-visitor limits stay on.
export const address = () =>
    `10.${Math.floor(Math.random() * 250)}.${Math.floor(Math.random() * 250)}.${Math.floor(Math.random() * 250)}`;

export function params(user, extra = {}, tags = {}) {
    const headers = {
        "Content-Type": "application/json",
        "x-origin-secret": SECRET,
        "x-client-ip": address(),
        "X-XSRF-TOKEN": "load",
        ...extra,
    };
    headers.Cookie = `XSRF-TOKEN=load${user ? `; ${user.cookies}` : ""}`;
    return { headers, tags, timeout: "35s" };
}

// Lambda refuses calls above its limit of copies; a real page retries, and so does this.
function batch(requests) {
    const done = [];
    let left = requests.map((request, i) => ({ request, i }));
    for (let round = 0; left.length && round < 20; round++) {
        const next = [];
        for (let at = 0; at < left.length; at += 8) {
            const part = left.slice(at, at + 8);
            http.batch(part.map((x) => x.request)).forEach((res, k) => {
                if (res.status >= 500 || res.status === 429 || res.status === 0) next.push(part[k]);
                else done[part[k].i] = res;
            });
        }
        left = next;
    }
    if (left.length) throw new Error(`${left.length} setup calls failed`);
    return done;
}

/** Signs up buyers, each with an address and one unit of `productFor(i)` in the cart. */
export function makeBuyers(count, productFor) {
    const run = Date.now().toString(36);
    const users = Array.from({ length: count }, (_, i) => ({ name: `load_${run}_${i}` }));
    const setup = { setup: "yes" };
    const login = (u) => JSON.stringify({ username: u.name, password: "Load-pass-1" });
    batch(users.map((u) => ["POST", `${API}/api/auth/signup`, login(u), params(null, {}, setup)]));
    batch(users.map((u) => ["POST", `${API}/api/auth/login`, login(u), params(null, {}, setup)])).forEach((res, i) => {
        users[i].cookies = Object.keys(res.cookies)
            .filter((name) => name !== "XSRF-TOKEN")
            .map((name) => `${name}=${res.cookies[name][0].value}`)
            .join("; ");
    });
    const home = { fullName: "Load Test", phone: "9999999999", line1: "1 Test", city: "X", state: "X", postalCode: "560001" };
    batch(users.map((u) => ["POST", `${API}/api/user/addresses`, JSON.stringify(home), params(u, {}, setup)])).forEach((res, i) => {
        if (res.status >= 300) throw new Error(`address: ${res.status} ${res.body}`);
        users[i].address = res.json("id");
    });
    batch(users.map((u, i) => ["POST", `${API}/api/cart/${u.name}/add?productId=${productFor(i)}&quantity=1`, null, params(u, {}, setup)])).forEach(
        (res) => {
            if (res.status !== 200) throw new Error(`cart: ${res.status} ${res.body}`);
        },
    );
    return users;
}

export const place = (user, key) =>
    http.post(`${API}/api/orders/place`, JSON.stringify({ addressId: user.address }), params(user, { "Idempotency-Key": key }, { name: "place" }));

/** What Razorpay sends after a payment. */
export function payWebhook(razorpayOrderId) {
    const body = JSON.stringify({
        event: "payment.captured",
        payload: { payment: { entity: { id: `pay_${razorpayOrderId}`, order_id: razorpayOrderId } } },
    });
    const signature = crypto.hmac("sha256", HOOK, body, "hex");
    return http.post(`${API}/api/webhooks/razorpay`, body, params(null, { "X-Razorpay-Signature": signature }, { name: "webhook" }));
}

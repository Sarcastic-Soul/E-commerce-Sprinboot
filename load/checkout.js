// Steady checkouts with enough stock: add to cart, order, payment webhook. Buyers take turns,
// because nobody fills a new cart while the last payment is still being recorded.
import http from "k6/http";
import { Counter } from "k6/metrics";
import { API, makeBuyers, params, payWebhook, place } from "./lib.js";

const VUS = Number(__ENV.VUS || 8);
const BUYERS_EACH = 25;
const paid = new Counter("orders_paid");
const failed = new Counter("checkouts_failed");

export const options = {
    setupTimeout: "3m",
    scenarios: { checkout: { executor: "constant-vus", vus: VUS, duration: __ENV.DURATION || "40s" } },
    summaryTrendStats: ["med", "p(95)", "p(99)", "max"],
    thresholds: { "http_req_duration{name:place}": [], "http_req_duration{name:cart}": [], "http_req_duration{name:webhook}": [] },
};

export const setup = () => makeBuyers(VUS * BUYERS_EACH, (i) => 2 + (i % 20));

export default function (users) {
    const user = users[(__VU - 1) * BUYERS_EACH + (__ITER % BUYERS_EACH)];
    const product = 2 + Math.floor(Math.random() * 20);
    const cart = http.post(`${API}/api/cart/${user.name}/add?productId=${product}&quantity=1`, null, params(user, {}, { name: "cart" }));
    const order = cart.status === 200 ? place(user, `load-${user.name}-${__ITER}`) : cart;
    if (order.status !== 200 || payWebhook(order.json("razorpayOrderId")).status !== 200) {
        failed.add(1, { status: String(order.status) });
        return;
    }
    paid.add(1);
}

// 500 buyers press "Buy" at the same moment; 10 units exist. Every winner's payment is reported twice.
import { sleep } from "k6";
import { Counter, Trend } from "k6/metrics";
import { makeBuyers, payWebhook, place } from "./lib.js";

const BUYERS = Number(__ENV.BUYERS || 500);
const won = new Counter("orders_won");
const refused = new Counter("buyers_refused");
const unanswered = new Counter("buyers_without_answer");
const retries = new Counter("place_retries");
const answer = new Trend("buyer_waited", true);

export const options = {
    setupTimeout: "5m",
    summaryTrendStats: ["med", "p(95)", "p(99)", "max"],
    thresholds: { "http_req_duration{name:place}": [] },
    scenarios: { rush: { executor: "per-vu-iterations", vus: BUYERS, iterations: 1, maxDuration: "2m" } },
};

export function setup() {
    return { users: makeBuyers(BUYERS, () => 1), start: Date.now() + 5000 };
}

export default function ({ users, start }) {
    const key = `load-${users[__VU - 1].name}`;
    sleep(Math.max(0, start - Date.now()) / 1000);
    for (let attempt = 0; attempt < 40; attempt++) {
        const res = place(users[__VU - 1], key);
        if (res.status === 200) {
            answer.add(Date.now() - start);
            won.add(1);
            for (let copies = 0; copies < 2; ) {
                if (payWebhook(res.json("razorpayOrderId")).status === 200) copies++;
                else sleep(0.5);
            }
            return;
        }
        if (res.status === 400 || res.status === 409) {
            answer.add(Date.now() - start);
            refused.add(1);
            return;
        }
        retries.add(1, { status: String(res.status) });
        sleep(0.2 + Math.random() * Math.min(3, 0.3 * (attempt + 1)));
    }
    unanswered.add(1);
}

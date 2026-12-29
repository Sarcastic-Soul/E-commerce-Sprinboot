// Shoppers browsing: the product list, at a rate that climbs step by step.
import http from "k6/http";
import { API, params } from "./lib.js";

const STEPS = (__ENV.STEPS || "50,90,200").split(",").map(Number);
const SECONDS = 15;

export const options = {
    summaryTrendStats: ["med", "p(95)", "p(99)", "max"],
    scenarios: Object.fromEntries(
        STEPS.map((rate, i) => [
            `rps_${rate}`,
            { executor: "constant-arrival-rate", rate, duration: `${SECONDS}s`, startTime: `${i * (SECONDS + 2)}s`, preAllocatedVUs: 200, maxVUs: 400 },
        ]),
    ),
    thresholds: Object.fromEntries(
        STEPS.flatMap((rate) => [
            [`http_req_duration{scenario:rps_${rate}}`, []],
            [`http_req_failed{scenario:rps_${rate}}`, []],
        ]),
    ),
};

export default function () {
    http.get(`${API}/api/products?page=${Math.floor(Math.random() * 2)}&size=12`, params(null));
}

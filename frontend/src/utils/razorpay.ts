import { isAxiosError } from "axios";
import api from "../api/axios";
import type { Order, PaymentConfig, PaymentVerifyResult } from "../api/types";
import { errorMessage } from "./format";

// Minimal typings for Razorpay's checkout.js (loaded from their CDN at runtime).
interface RazorpaySuccess {
    razorpay_order_id: string;
    razorpay_payment_id: string;
    razorpay_signature: string;
}

interface RazorpayFailure {
    error?: { description?: string };
}

interface RazorpayOptions {
    key: string;
    amount: number;
    currency: string;
    name: string;
    description: string;
    order_id: string;
    handler: (response: RazorpaySuccess) => void | Promise<void>;
    prefill: { name: string; email: string; contact: string };
    theme: { color: string };
    modal: { ondismiss: () => void };
}

interface RazorpayInstance {
    on(event: "payment.failed", cb: (response: RazorpayFailure) => void): void;
    open(): void;
}

declare global {
    interface Window {
        Razorpay?: new (options: RazorpayOptions) => RazorpayInstance;
    }
}

let scriptPromise: Promise<boolean> | null = null;

/** Loads checkout.js once per page, no matter how many times Pay is pressed. */
export function loadRazorpayScript(): Promise<boolean> {
    if (window.Razorpay) return Promise.resolve(true);
    if (scriptPromise) return scriptPromise;
    scriptPromise = new Promise<boolean>((resolve) => {
        const script = document.createElement("script");
        script.src = "https://checkout.razorpay.com/v1/checkout.js";
        script.addEventListener("load", () => resolve(true));
        script.addEventListener("error", () => {
            scriptPromise = null;
            resolve(false);
        });
        document.body.appendChild(script);
    });
    return scriptPromise;
}

async function markFailed(razorpayOrderId: string): Promise<void> {
    try {
        await api.post("/payments/fail", {
            razorpay_order_id: razorpayOrderId,
        });
    } catch (err) {
        console.error("Failed to update order status", err);
    }
}

const VERIFY_RETRY_DELAYS_MS = [1000, 2000, 4000];

/** No answer, a server error, a clash or a rate limit: the same call can still work. */
function worthRetrying(err: unknown): boolean {
    if (!isAxiosError(err)) return false;
    const status = err.response?.status;
    return status === undefined || status >= 500 || status === 409 || status === 429;
}

/** The buyer has already paid here, so a dropped connection must not end it. */
async function verifyPayment(response: RazorpaySuccess): Promise<void> {
    for (let attempt = 0; ; attempt++) {
        try {
            await api.post<PaymentVerifyResult>("/payments/verify", {
                razorpay_order_id: response.razorpay_order_id,
                razorpay_payment_id: response.razorpay_payment_id,
                razorpay_signature: response.razorpay_signature,
            });
            return;
        } catch (err) {
            const delay = VERIFY_RETRY_DELAYS_MS[attempt];
            if (delay === undefined || !worthRetrying(err)) throw err;
            await new Promise((resolve) => setTimeout(resolve, delay));
        }
    }
}

// The public key ID comes from the backend, so rotating keys needs no rebuild.
let keyIdPromise: Promise<string> | undefined;
export function fetchKeyId(): Promise<string> {
    keyIdPromise ??= api
        .get<PaymentConfig>("/payments/config")
        .then((res) => res.data.keyId)
        .catch((err: unknown) => {
            keyIdPromise = undefined; // let the next attempt retry
            throw err;
        });
    return keyIdPromise;
}

/**
 * Opens the Razorpay modal for an order returned by POST /orders/place.
 * `order.totalAmount` is already the discounted amount.
 *
 * onSuccess() runs after /payments/verify confirms; onFailure(message) runs when
 * the user closes the modal or verification fails. A declined card is neither: the
 * modal stays open and lets the user try again on the same order.
 */
export interface OpenRazorpayArgs {
    order: Order;
    keyId: string;
    username: string | undefined;
    darkMode: boolean;
    onSuccess: () => void;
    onFailure: (message: string) => void;
}

export function openRazorpay({
    order,
    keyId,
    username,
    darkMode,
    onSuccess,
    onFailure,
}: OpenRazorpayArgs): void {
    const Razorpay = window.Razorpay;
    if (!Razorpay || !order.razorpayOrderId) {
        onFailure("Payment could not be started");
        return;
    }
    const razorpayOrderId = order.razorpayOrderId;

    let paid = false;
    let lastError: string | undefined;

    const options: RazorpayOptions = {
        key: keyId,
        amount: Math.round(Number(order.totalAmount) * 100),
        currency: "INR",
        name: "BrutShop",
        description: `Order #${order.id}`,
        order_id: razorpayOrderId,
        handler: async (response) => {
            paid = true;
            try {
                await verifyPayment(response);
            } catch (err) {
                onFailure(
                    errorMessage(
                        err,
                        "We could not confirm your payment yet. Check My Orders before paying again.",
                    ),
                );
                return;
            }
            onSuccess();
        },
        prefill: {
            name: order.shippingAddress?.fullName || username || "Guest",
            email: `${username || "guest"}@example.com`,
            contact: order.shippingAddress?.phone || "9999999999",
        },
        theme: { color: darkMode ? "#1f2937" : "#000000" },
        modal: {
            ondismiss: () => {
                if (paid) return;
                // Wait for the stock to be released before Pay can be pressed again.
                void markFailed(razorpayOrderId).then(() =>
                    onFailure(lastError ?? "Payment cancelled"),
                );
            },
        },
    };

    const paymentObject = new Razorpay(options);
    paymentObject.on("payment.failed", (response) => {
        lastError = response.error?.description ?? "Payment failed";
    });
    paymentObject.open();
}

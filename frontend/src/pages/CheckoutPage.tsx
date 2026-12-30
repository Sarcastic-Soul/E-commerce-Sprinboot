import { useId, useRef, useState } from "react";
import type { FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate, useSearchParams } from "react-router";
import { toast } from "sonner";
import {
    CircleNotchIcon,
    LockSimpleIcon,
    PlusIcon,
    TagIcon,
    XIcon,
} from "@phosphor-icons/react";
import api from "../api/axios";
import { useAuth } from "../context/AuthContext";
import { useTheme } from "../context/ThemeContext";
import { useCart } from "../context/CartContext";
import LoadingState from "../components/LoadingState";
import ErrorState from "../components/ErrorState";
import PageHeader from "../components/PageHeader";
import AddressForm, { type AddressFormPayload } from "../components/AddressForm";
import AddressLines from "../components/AddressLines";
import { productImage, PLACEHOLDER } from "../utils/image";
import { errorMessage, formatMoney } from "../utils/format";
import { fetchKeyId, loadRazorpayScript, openRazorpay } from "../utils/razorpay";
import { btn, focusRing, inputCls, labelCls, panel } from "../utils/ui";
import type {
    Address,
    CartItem,
    CouponValidation,
    Order,
    OrderStatus,
    PlaceOrderRequest,
    Product,
} from "../api/types";

/** Orders that can no longer be paid. */
const CLOSED_STATUSES = new Set<OrderStatus>(["CANCELLED", "REJECTED", "EXPIRED"]);

export default function CheckoutPage() {
    const { user } = useAuth();
    const { darkMode } = useTheme();
    const { setCartItemCount } = useCart();
    const navigate = useNavigate();
    const couponId = useId();

    const queryClient = useQueryClient();

    // "Buy now" opens /checkout?buy=<product id>: one unit of it, and the cart stays as it is.
    const [searchParams] = useSearchParams();
    const buyId = Number(searchParams.get("buy")) || undefined;

    // Always re-read the cart and addresses when checkout opens (staleTime 0).
    const cartQuery = useQuery({
        queryKey: ["cart"],
        queryFn: async () => (await api.get<CartItem[]>(`/cart/${user?.username}`)).data || [],
        enabled: Boolean(user?.username) && !buyId,
        staleTime: 0,
    });
    const productQuery = useQuery({
        queryKey: ["products", String(buyId)],
        queryFn: async () => (await api.get<Product>(`/product/${buyId}`)).data,
        enabled: Boolean(buyId),
        staleTime: 0,
    });
    const itemsQuery = buyId ? productQuery : cartQuery;
    const addressQuery = useQuery({
        queryKey: ["addresses"],
        queryFn: async () => (await api.get<Address[]>("/user/addresses")).data || [],
        staleTime: 0,
    });
    const items: Pick<CartItem, "id" | "name" | "price" | "quantity" | "imageUrl">[] = buyId
        ? productQuery.data
            ? [{ ...productQuery.data, quantity: 1, imageUrl: productQuery.data.imageUrl ?? "" }]
            : []
        : (cartQuery.data ?? []);
    const addresses = addressQuery.data ?? [];
    const loading = itemsQuery.isPending || addressQuery.isPending;
    const queryError = itemsQuery.error || addressQuery.error;
    const error = queryError
        ? errorMessage(queryError, "Could not load checkout. Please try again.")
        : null;
    const load = () => {
        if (itemsQuery.isError) void itemsQuery.refetch();
        if (addressQuery.isError) void addressQuery.refetch();
    };

    // Until the user picks one, use the default address (or the first).
    const [pickedId, setSelectedId] = useState<number | null>(null);
    const preferred = addresses.find((a) => a.isDefault) || addresses[0];
    const selectedId = addresses.some((a) => a.id === pickedId)
        ? pickedId
        : preferred
          ? preferred.id
          : null;
    // Until the user toggles it, show the new-address form only when there are no addresses.
    const [newAddressOpen, setShowNewAddress] = useState<boolean | null>(null);
    const showNewAddress = newAddressOpen ?? addresses.length === 0;

    const [couponInput, setCouponInput] = useState("");
    const [coupon, setCoupon] = useState<CouponValidation | null>(null); // validate response
    const [couponError, setCouponError] = useState("");
    const [checkingCoupon, setCheckingCoupon] = useState(false);

    const [paying, setPaying] = useState(false);
    // One key per checkout: sending the same order again returns the first one.
    const checkoutRef = useRef<{ details: string; key: string } | null>(null);

    const subtotal = items.reduce((sum, i) => sum + i.price * i.quantity, 0);
    const discount = coupon ? Number(coupon.discount) : 0;
    const total = coupon ? Number(coupon.total) : subtotal;

    const handleAddAddress = async (values: AddressFormPayload) => {
        try {
            const { data } = await api.post<Address>("/user/addresses", values);
            queryClient.setQueryData(["addresses"], (list: Address[] | undefined) => [...(list || []), data]);
            setSelectedId(data.id);
            setShowNewAddress(false);
            toast.success("Address saved");
        } catch (err) {
            toast.error(errorMessage(err, "Could not save the address"));
        }
    };

    const applyCoupon = async (e: FormEvent<HTMLFormElement>) => {
        e.preventDefault();
        const code = couponInput.trim();
        if (!code) {
            setCouponError("Enter a coupon code");
            return;
        }
        setCheckingCoupon(true);
        setCouponError("");
        try {
            const { data } = await api.post<CouponValidation>("/coupons/validate", {
                code,
                productId: buyId,
            });
            setCoupon(data);
            toast.success(data.message || `Coupon ${data.code} applied`);
        } catch (err) {
            setCoupon(null);
            setCouponError(errorMessage(err, "This coupon cannot be used"));
        } finally {
            setCheckingCoupon(false);
        }
    };

    const removeCoupon = () => {
        setCoupon(null);
        setCouponInput("");
        setCouponError("");
    };

    const placeOrder = async (body: PlaceOrderRequest): Promise<Order> => {
        const details = JSON.stringify([
            body,
            items.map((i) => [i.id, i.quantity, i.price]),
        ]);
        const send = async () => {
            if (checkoutRef.current?.details !== details) {
                checkoutRef.current = { details, key: crypto.randomUUID() };
            }
            const { data } = await api.post<Order>("/orders/place", body, {
                headers: { "Idempotency-Key": checkoutRef.current.key },
            });
            return data;
        };

        const order = await send();
        if (!CLOSED_STATUSES.has(order.status)) return order;
        // That order was given up or timed out, so this is a new checkout.
        checkoutRef.current = null;
        return send();
    };

    const handlePay = async () => {
        if (paying) return;
        if (!selectedId) {
            toast.error("Choose a delivery address first");
            return;
        }
        setPaying(true);

        const [isLoaded, keyId] = await Promise.all([
            loadRazorpayScript(),
            fetchKeyId().catch(() => null),
        ]);
        if (!isLoaded || !keyId) {
            toast.error("Could not load Razorpay. Check your connection.");
            setPaying(false);
            return;
        }

        let order: Order;
        try {
            order = await placeOrder({
                addressId: selectedId,
                couponCode: coupon?.code,
                productId: buyId,
            });
            void queryClient.invalidateQueries({ queryKey: ["orders"] });
        } catch (err) {
            toast.error(errorMessage(err, "Could not start checkout"));
            setPaying(false);
            return;
        }

        const showOrder = (message: string) => {
            checkoutRef.current = null;
            if (!buyId) setCartItemCount(0);
            void queryClient.invalidateQueries({ queryKey: ["orders"] });
            toast.success(message);
            void navigate(`/orders/${order.id}`);
        };
        if (order.status !== "PENDING") {
            showOrder("This order is already paid.");
            return;
        }

        openRazorpay({
            order,
            keyId,
            username: user?.username,
            darkMode,
            onSuccess: () => showOrder("Payment received. Your order is placed."),
            onFailure: (message) => {
                toast.error(message);
                setPaying(false);
            },
        });
    };

    if (loading) return <LoadingState variant="page" />;
    if (error) return <ErrorState error={error} onRetry={load} />;

    if (items.length === 0) {
        return (
            <div className="max-w-5xl mx-auto">
                <PageHeader title="CHECKOUT" />
                <div className={`${panel(darkMode)} p-10 text-center`}>
                    <h2 className="text-2xl font-black mb-2">Your cart is empty</h2>
                    <p className="font-bold opacity-70 mb-6">
                        Add something to your cart to check out.
                    </p>
                    <Link to="/" className={btn(darkMode, "primary")}>
                        Browse products
                    </Link>
                </div>
            </div>
        );
    }

    return (
        <div className="max-w-5xl mx-auto pb-12">
            <PageHeader title="CHECKOUT" backTo={-1} />

            <div className="grid gap-8 lg:grid-cols-[1fr_minmax(0,380px)] items-start">
                <div className="space-y-8 min-w-0">
                    {/* Address picker */}
                    <section className={`${panel(darkMode)} p-5 sm:p-6`} aria-labelledby="addr-heading">
                        <h2 id="addr-heading" className="text-2xl font-black mb-4">
                            1. DELIVERY ADDRESS
                        </h2>

                        {addresses.length > 0 && (
                            <fieldset className="space-y-3 mb-4">
                                <legend className="sr-only">Choose a delivery address</legend>
                                {addresses.map((a) => {
                                    const checked = a.id === selectedId;
                                    return (
                                        <label
                                            key={a.id}
                                            className={`flex gap-3 p-4 rounded-lg border-4 cursor-pointer has-[:focus-visible]:outline-4 has-[:focus-visible]:outline-offset-2 has-[:focus-visible]:outline-rose-500
                                            ${checked
                                                ? darkMode
                                                    ? "border-yellow-400 bg-gray-700 shadow-[4px_4px_0px_0px_rgba(0,0,0,1)]"
                                                    : "border-black bg-yellow-100 shadow-[4px_4px_0px_0px_rgba(0,0,0,1)]"
                                                : darkMode
                                                  ? "border-gray-600"
                                                  : "border-gray-300"}`}
                                        >
                                            <input
                                                type="radio"
                                                name="address"
                                                value={a.id}
                                                checked={checked}
                                                onChange={() => setSelectedId(a.id)}
                                                className={`mt-1 w-5 h-5 shrink-0 focus:outline-none ${darkMode ? "accent-yellow-400" : "accent-black"}`}
                                            />
                                            <span className="min-w-0 flex-1">
                                                <AddressLines address={a} />
                                                {a.isDefault && (
                                                    <span className="inline-block mt-2 px-2 py-0.5 text-xs font-black border-2 border-black rounded bg-yellow-300 text-black">
                                                        DEFAULT
                                                    </span>
                                                )}
                                            </span>
                                        </label>
                                    );
                                })}
                            </fieldset>
                        )}

                        {showNewAddress ? (
                            <div className={addresses.length > 0 ? "pt-4 border-t-4 border-black" : ""}>
                                <h3 className="text-lg font-black mb-3">
                                    {addresses.length > 0 ? "New address" : "Add your delivery address"}
                                </h3>
                                <AddressForm
                                    onSubmit={handleAddAddress}
                                    onCancel={
                                        addresses.length > 0
                                            ? () => setShowNewAddress(false)
                                            : undefined
                                    }
                                    submitLabel="Save and use this address"
                                />
                            </div>
                        ) : (
                            <button
                                type="button"
                                onClick={() => setShowNewAddress(true)}
                                className={btn(darkMode, "secondary")}
                            >
                                <PlusIcon size={18} /> Add new address
                            </button>
                        )}
                    </section>

                    {/* Items */}
                    <section className={`${panel(darkMode)} p-5 sm:p-6`} aria-labelledby="items-heading">
                        <h2 id="items-heading" className="text-2xl font-black mb-4">
                            2. ITEMS ({items.reduce((n, i) => n + i.quantity, 0)})
                        </h2>
                        <ul className="divide-y-2 divide-black">
                            {items.map((item) => (
                                <li key={item.id} className="flex gap-4 py-3 first:pt-0 last:pb-0">
                                    <img
                                        src={productImage(item.imageUrl, 160)}
                                        alt=""
                                        width={64}
                                        height={64}
                                        loading="lazy"
                                        className="w-16 h-16 object-cover rounded border-2 border-black shrink-0"
                                        onError={(e) => {
                                            e.currentTarget.src = PLACEHOLDER;
                                        }}
                                    />
                                    <div className="flex-1 min-w-0">
                                        <p className="font-black truncate">{item.name}</p>
                                        <p className="text-sm font-bold opacity-70">
                                            {item.quantity} x {formatMoney(item.price)}
                                        </p>
                                    </div>
                                    <p className="font-black shrink-0">
                                        {formatMoney(item.price * item.quantity)}
                                    </p>
                                </li>
                            ))}
                        </ul>
                    </section>
                </div>

                {/* Summary */}
                <aside className={`${panel(darkMode)} p-5 sm:p-6 lg:sticky lg:top-6`} aria-labelledby="summary-heading">
                    <h2 id="summary-heading" className="text-2xl font-black mb-4">
                        3. PAY
                    </h2>

                    {coupon ? (
                        <div className="flex items-center justify-between gap-3 mb-4 p-3 rounded-lg border-4 border-black bg-green-200 text-green-900">
                            <span className="flex items-center gap-2 font-black min-w-0">
                                <TagIcon size={20} className="shrink-0" />
                                <span className="truncate">{coupon.code}</span>
                            </span>
                            <button
                                type="button"
                                onClick={removeCoupon}
                                aria-label={`Remove coupon ${coupon.code}`}
                                className={`w-11 h-11 flex items-center justify-center rounded-lg border-2 border-black bg-white text-black hover:bg-gray-100 shrink-0 ${focusRing}`}
                            >
                                <XIcon size={18} />
                            </button>
                        </div>
                    ) : (
                        <form onSubmit={applyCoupon} className="mb-4" noValidate>
                            <label htmlFor={couponId} className={labelCls}>
                                Coupon code
                            </label>
                            <div className="flex gap-2">
                                <input
                                    id={couponId}
                                    value={couponInput}
                                    onChange={(e) => {
                                        setCouponInput(e.target.value.toUpperCase());
                                        setCouponError("");
                                    }}
                                    autoComplete="off"
                                    placeholder="e.g. WELCOME10"
                                    aria-invalid={Boolean(couponError)}
                                    aria-describedby={couponError ? `${couponId}-err` : undefined}
                                    className={`${inputCls(darkMode)} uppercase placeholder:normal-case`}
                                />
                                <button
                                    type="submit"
                                    disabled={checkingCoupon}
                                    className={`${btn(darkMode, "ink")} shrink-0`}
                                >
                                    {checkingCoupon ? "Checking..." : "Apply"}
                                </button>
                            </div>
                            {couponError && (
                                <p
                                    id={`${couponId}-err`}
                                    role="alert"
                                    className={`mt-2 text-sm font-bold ${darkMode ? "text-red-300" : "text-red-700"}`}
                                >
                                    {couponError}
                                </p>
                            )}
                        </form>
                    )}

                    <dl className="space-y-2 font-bold mb-4">
                        <div className="flex justify-between">
                            <dt>Subtotal</dt>
                            <dd>{formatMoney(coupon ? coupon.subtotal : subtotal)}</dd>
                        </div>
                        {coupon && (
                            <div className={`flex justify-between ${darkMode ? "text-green-300" : "text-green-700"}`}>
                                <dt>Discount ({coupon.code})</dt>
                                <dd>-{formatMoney(discount)}</dd>
                            </div>
                        )}
                        <div className="flex justify-between">
                            <dt>Delivery</dt>
                            <dd>Free</dd>
                        </div>
                    </dl>

                    <div className={`p-4 mb-5 rounded-lg flex justify-between items-center ${darkMode ? "bg-gray-700" : "bg-black text-white"}`}>
                        <span className="text-lg">Total</span>
                        <span className="text-2xl font-black">{formatMoney(total)}</span>
                    </div>

                    <button
                        type="button"
                        onClick={handlePay}
                        disabled={paying || !selectedId}
                        className={`${btn(darkMode, "success")} w-full text-lg py-3 shadow-[8px_8px_0px_0px_black]`}
                    >
                        {paying ? (
                            <>
                                <CircleNotchIcon size={20} className="animate-spin" /> Processing...
                            </>
                        ) : (
                            <>
                                <LockSimpleIcon size={20} /> Pay {formatMoney(total)}
                            </>
                        )}
                    </button>
                    {!selectedId && (
                        <p className="mt-3 text-sm font-bold opacity-80">
                            Add a delivery address to continue.
                        </p>
                    )}
                </aside>
            </div>
        </div>
    );
}

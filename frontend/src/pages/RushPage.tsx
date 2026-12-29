import { useEffect, useMemo, useState } from "react";
import { useMutation, useQuery } from "@tanstack/react-query";
import { CheckIcon } from "@phosphor-icons/react";
import api from "../api/axios";
import { queryClient } from "../api/queryClient";
import type { RushResult } from "../api/types";
import PageHeader from "../components/PageHeader";
import { useTheme } from "../context/ThemeContext";
import { errorMessage } from "../utils/format";
import { btn, panel } from "../utils/ui";

const BUYERS = 200;
const LATEST = ["rush", "latest"];

/** Long enough to follow by eye; a run is often over in about a second. */
const SHORTEST_REPLAY_MS = 2500;

const seconds = (ms: number) => `${(ms / 1000).toFixed(2)} s`;

const wantsLessMotion = () => window.matchMedia("(prefers-reduced-motion: reduce)").matches;

/** Counts from 0 to `total` real milliseconds of the run, stretched if it was quick. */
function useReplay(run: RushResult | undefined, play: boolean) {
    const [at, setAt] = useState(0);
    const id = run?.id;
    const total = run?.durationMs ?? 0;

    useEffect(() => {
        if (!play || id === undefined) return undefined;
        const length = Math.max(total, SHORTEST_REPLAY_MS);
        const start = performance.now();
        let frame = requestAnimationFrame(function tick(now) {
            const progress = Math.min(1, Math.max(0, (now - start) / length));
            setAt(progress * total);
            if (progress < 1) frame = requestAnimationFrame(tick);
        });
        return () => cancelAnimationFrame(frame);
    }, [play, id, total]);

    return play ? at : total;
}

export default function RushPage() {
    const { darkMode } = useTheme();
    // The run to animate. The last visitor's run is shown finished, without a replay.
    const [replayId, setReplayId] = useState<number | null>(null);

    const latest = useQuery({
        queryKey: LATEST,
        queryFn: async () => (await api.get<RushResult | "">("/rush/latest")).data || null,
    });

    const start = useMutation({
        mutationFn: async () => (await api.post<RushResult>("/rush")).data,
        onSuccess: (run) => {
            queryClient.setQueryData(LATEST, run);
            setReplayId(wantsLessMotion() ? null : run.id);
        },
    });

    const waiting = start.isPending;
    const run = waiting ? undefined : (latest.data ?? undefined);
    const at = useReplay(run, run !== undefined && run.id === replayId);
    const finished = run !== undefined && at >= run.durationMs;

    const byBuyer = useMemo(
        () => new Map(run?.answers.map((a) => [a.buyer, a])),
        [run],
    );
    const answered = run?.answers.filter((a) => a.ms <= at) ?? [];
    const won = finished ? run.won : answered.filter((a) => a.outcome === "WON").length;
    const refused = finished ? run.refused : answered.filter((a) => a.outcome === "REFUSED").length;

    let status = "Nobody has run it yet.";
    if (waiting) status = "200 buyers are trying to order…";
    else if (latest.isPending) status = "Loading the last run…";
    else if (finished) status = replayId === run.id ? "Your run" : "The last visitor's run";
    else if (run) status = "Replaying your run…";

    return (
        <div className="max-w-6xl mx-auto pb-12">
            <PageHeader title="THE RUSH" />

            <div className="grid gap-10 lg:grid-cols-[minmax(0,5fr)_minmax(0,7fr)] items-start">
                <div>
                    <p className="text-2xl font-black leading-snug mb-3">
                        200 buyers press "Buy" at the same moment. There are 10 units.
                    </p>
                    <p className="mb-6 max-w-prose">
                        A shop that checks the stock first and takes it afterwards can sell the
                        same unit twice. This one checks and takes it in a single database statement.
                        Try to break it.
                    </p>

                    <button
                        type="button"
                        onClick={() => start.mutate()}
                        disabled={waiting || (run !== undefined && !finished)}
                        className={`${btn(darkMode, "primary")} text-lg px-6 min-h-[52px]`}
                    >
                        {waiting ? "Running…" : "Start the rush"}
                    </button>
                    {start.isError && (
                        <p role="alert" className="mt-4 font-bold border-l-8 border-rose-500 pl-3">
                            {errorMessage(start.error, "The run did not finish. Please try again.")}
                        </p>
                    )}

                    <div className="mt-10 flex items-end gap-4 border-b-4 border-black pb-4">
                        <span className="text-8xl sm:text-9xl font-black leading-[0.8] tabular-nums">
                            {finished ? run.oversold : "?"}
                        </span>
                        <span className="text-xl font-black leading-tight">
                            units
                            <br />
                            oversold
                        </span>
                    </div>
                    <dl className="grid grid-cols-3 gap-4 mt-4">
                        {[
                            ["Orders won", run ? String(won) : "–"],
                            ["Refused", run ? String(refused) : "–"],
                            ["Time taken", run ? seconds(at) : "–"],
                        ].map(([label, value]) => (
                            <div key={label} className="flex flex-col-reverse">
                                <dt className="text-sm font-bold">{label}</dt>
                                <dd className="text-3xl font-black tabular-nums">{value}</dd>
                            </div>
                        ))}
                    </dl>
                    {finished && run.failed > 0 && (
                        <p className="mt-4 font-bold">
                            {run.failed} buyers got no answer in time.
                        </p>
                    )}
                </div>

                <section className={`${panel(darkMode)} p-4 sm:p-6`} aria-labelledby="crowd-heading">
                    <div className="flex flex-wrap items-baseline justify-between gap-x-6 gap-y-1 mb-4">
                        <h2 id="crowd-heading" className="text-xl font-black">
                            The crowd
                        </h2>
                        <p role="status" className="font-bold text-sm">
                            {status}
                        </p>
                    </div>

                    <div
                        role="img"
                        aria-label={
                            finished
                                ? `${run.buyers} buyers: ${run.won} got a unit, ${run.refused} were refused.`
                                : "200 buyers waiting for an answer."
                        }
                        className="grid grid-cols-[repeat(20,minmax(0,1fr))] gap-[3px] sm:gap-1"
                    >
                        {Array.from({ length: BUYERS }, (_, i) => {
                            const answer = byBuyer.get(i + 1);
                            const outcome = answer && answer.ms <= at ? answer.outcome : null;
                            return (
                                <span
                                    key={i}
                                    className={`aspect-square flex items-center justify-center border-2 border-black transition-colors duration-150 ${
                                        outcome === "WON"
                                            ? "bg-yellow-400 text-black"
                                            : outcome
                                              ? darkMode
                                                  ? "bg-gray-900"
                                                  : "bg-[#36332d]"
                                              : darkMode
                                                ? "bg-gray-500"
                                                : "bg-white"
                                    }`}
                                >
                                    {outcome === "WON" && <CheckIcon className="w-full h-full" />}
                                </span>
                            );
                        })}
                    </div>

                    <ul className="flex flex-wrap gap-x-6 gap-y-2 mt-4 text-sm font-bold">
                        {[
                            [darkMode ? "bg-gray-500" : "bg-white", "Waiting"],
                            ["bg-yellow-400", "Got a unit"],
                            [darkMode ? "bg-gray-900" : "bg-[#36332d]", "Refused, sold out"],
                        ].map(([color, label]) => (
                            <li key={label} className="flex items-center gap-2">
                                <span className={`w-4 h-4 border-2 border-black ${color}`} />
                                {label}
                            </li>
                        ))}
                    </ul>
                </section>
            </div>

            <section className="mt-14 grid gap-x-12 gap-y-8 md:grid-cols-2 max-w-4xl" aria-label="About this simulation">
                <div>
                    <h2 className="text-xl font-black mb-2">What is made up</h2>
                    <p>
                        The buyers, their payments and the product. This is a simulation: one server
                        plays all 200 buyers, over 10 database connections. Nothing here touches the
                        shop's stock or orders.
                    </p>
                </div>
                <div>
                    <h2 className="text-xl font-black mb-2">What is real</h2>
                    <p>
                        The database and the code that takes the stock. It is the same code your
                        order goes through at checkout. The orders and the stock are counted in the
                        database after the run, so an oversold unit would show up here.
                    </p>
                </div>
            </section>
        </div>
    );
}

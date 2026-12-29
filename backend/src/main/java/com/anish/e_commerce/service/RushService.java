package com.anish.e_commerce.service;

import com.anish.e_commerce.config.TransactionRetrier;
import com.anish.e_commerce.dto.RushResult;
import com.anish.e_commerce.dto.RushResult.Answer;
import com.anish.e_commerce.dto.RushResult.Outcome;
import com.anish.e_commerce.exception.BusinessException;
import com.anish.e_commerce.exception.BusyException;
import com.anish.e_commerce.model.Product;
import com.anish.e_commerce.repo.ProductRepo;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * The public Rush demo: many simulated buyers want the last few units at once.
 *
 * The buyers and the payment are made up. The part being shown is not: each buyer
 * saves an order and takes stock in one transaction, with the same statements and the
 * same retries as {@link OrderService}. The demo has its own product and order table,
 * so a run never touches the shop.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RushService {

    static final int BUYERS = 200;
    static final int UNITS = 10;

    /** Below the 29 seconds a request may take, with time left to write the result. */
    private static final Duration TIME_LIMIT = Duration.ofSeconds(22);
    /** Frees the demo again if the process died during a run. */
    private static final Duration LOCK = Duration.ofSeconds(40);
    /** Each run costs a few hundred transactions, and anyone can start one. */
    private static final int MAX_RUNS_PER_DAY = 300;

    private final ProductRepo productRepo;
    private final TransactionRetrier transactions;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public Optional<RushResult> latest() {
        return jdbc
            .queryForList(
                "select result from rush_run where result is not null order by id desc limit 1",
                String.class
            )
            .stream()
            .findFirst()
            .map(result -> json.readValue(result, RushResult.class));
    }

    public RushResult run() {
        if (!lock()) {
            throw new BusyException("Someone else is running the rush right now. Try again in a few seconds.");
        }
        try {
            return runLocked();
        } finally {
            unlock();
        }
    }

    private RushResult runLocked() {
        Integer today = jdbc.queryForObject(
            "select count(*) from rush_run where started_at > now() - interval '1 day'",
            Integer.class
        );
        if (today != null && today >= MAX_RUNS_PER_DAY) {
            throw new BusyException("The rush has reached its limit for today. Please come back tomorrow.");
        }

        Instant startedAt = Instant.now();
        int productId = transactions.call(this::stockUp);
        long run = transactions.call(() -> startRun());

        long start = System.nanoTime();
        List<Answer> answers = sendBuyers(run, productId, start);
        long durationMs = millisSince(start);

        // Counted from what was saved, not from what the buyers were told.
        int won = count("select count(*) from rush_order where run_id = ? and status = 'PAID'", run);
        int stockLeft = count("select quantity from product where id = ?", productId);
        RushResult result = new RushResult(
            run,
            startedAt,
            BUYERS,
            UNITS,
            won,
            countOf(answers, Outcome.REFUSED),
            countOf(answers, Outcome.FAILED),
            Math.max(0, won - UNITS),
            stockLeft,
            durationMs,
            answers
        );
        transactions.call(() ->
            jdbc.update("update rush_run set result = ? where id = ?", json.writeValueAsString(result), run)
        );
        return result;
    }

    private List<Answer> sendBuyers(long run, int productId, long start) {
        CountDownLatch open = new CountDownLatch(1);
        List<Callable<Answer>> buyers = new ArrayList<>();
        for (int i = 1; i <= BUYERS; i++) {
            int buyer = i;
            buyers.add(() -> {
                open.await();
                return buy(run, productId, buyer, start);
            });
        }

        List<Answer> answers = new ArrayList<>();
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        try {
            // Opens once every buyer is waiting or about to.
            threads.submit(open::countDown);
            List<Future<Answer>> done = threads.invokeAll(
                buyers,
                TIME_LIMIT.toMillis(),
                TimeUnit.MILLISECONDS
            );
            for (int i = 0; i < done.size(); i++) {
                Future<Answer> answer = done.get(i);
                answers.add(
                    answer.state() == Future.State.SUCCESS
                        ? answer.resultNow()
                        : new Answer(i + 1, Outcome.FAILED, millisSince(start))
                );
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during a run", e);
        } finally {
            threads.shutdownNow();
        }
        answers.sort(Comparator.comparingLong(Answer::ms));
        return answers;
    }

    private Answer buy(long run, int productId, int buyer, long start) throws InterruptedException {
        try {
            transactions.call(() -> reserve(run, productId, buyer));
        } catch (BusinessException soldOut) {
            return new Answer(buyer, Outcome.REFUSED, millisSince(start));
        } catch (RuntimeException e) {
            log.warn("Rush buyer got no answer: {}", e.getMessage());
            return new Answer(buyer, Outcome.FAILED, millisSince(start));
        }
        long answered = millisSince(start);
        pretendToPay();
        transactions.call(() ->
            jdbc.update(
                "update rush_order set status = 'PAID' where run_id = ? and buyer = ? and status = 'PENDING'",
                run,
                buyer
            )
        );
        return new Answer(buyer, Outcome.WON, answered);
    }

    /** As in OrderService.reserve: the order first, then the stock, all or nothing. */
    private int reserve(long run, int productId, int buyer) {
        jdbc.update("insert into rush_order (run_id, buyer, status) values (?, ?, 'PENDING')", run, buyer);
        if (productRepo.reserveStock(productId, 1) == 0) {
            throw new BusinessException("Out of stock");
        }
        return productRepo.markSoldOutIfEmpty(productId);
    }

    private static void pretendToPay() throws InterruptedException {
        Thread.sleep(ThreadLocalRandom.current().nextLong(50, 250));
    }

    // ---------- before and after ----------

    /** Puts the demo's product back to a full shelf. */
    private int stockUp() {
        Product product = productRepo.findFirstByDemoTrue().orElseGet(() -> {
            Product created = new Product(
                0, "Rush Duck", "Only for the Rush demo.", "BrutShop", new BigDecimal("9.99"),
                Product.ProductCategory.TOYS_GAMES, new Date(), true, UNITS, null
            );
            created.setDemo(true);
            return created;
        });
        product.setQuantity(UNITS);
        product.setAvailable(true);
        product.setSoldOut(false);
        return productRepo.save(product).getId();
    }

    private long startRun() {
        // The previous run's orders have been counted; runs older than a day only
        // mattered for the daily limit.
        jdbc.update("delete from rush_order");
        jdbc.update("delete from rush_run where started_at < now() - interval '2 days'");
        Long id = jdbc.queryForObject(
            "insert into rush_run (started_at) values (now()) returning id",
            Long.class
        );
        return id == null ? 0 : id;
    }

    /** One run at a time, across all servers. False if one is going on. */
    private boolean lock() {
        return transactions.call(() ->
            jdbc.update(
                """
                insert into rush_lock (id, busy_until) values (1, now() + ? * interval '1 second')
                on conflict (id) do update set busy_until = excluded.busy_until
                where rush_lock.busy_until < now()
                """,
                LOCK.toSeconds()
            )
        ) == 1;
    }

    private void unlock() {
        transactions.call(() -> jdbc.update("update rush_lock set busy_until = now() where id = 1"));
    }

    private int count(String sql, Object argument) {
        Integer count = jdbc.queryForObject(sql, Integer.class, argument);
        return count == null ? 0 : count;
    }

    private static int countOf(List<Answer> answers, Outcome outcome) {
        return (int) answers.stream().filter(a -> a.outcome() == outcome).count();
    }

    private static long millisSince(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}

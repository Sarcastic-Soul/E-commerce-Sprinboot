package com.anish.e_commerce.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.anish.e_commerce.job.Job;
import com.anish.e_commerce.job.JobQueue;
import com.anish.e_commerce.service.PaymentService;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class WebhookControllerTest {

    private static final String SECRET = "webhook-secret";
    private static final String CAPTURED = event("payment.captured");

    private final JobQueue jobs = mock(JobQueue.class);

    private static String event(String name) {
        return """
            {"event":"%s","payload":{"payment":{"entity":
            {"id":"pay_1","order_id":"order_1","email":"buyer@example.com"}}}}""".formatted(name);
    }

    private WebhookController controller(String secret) throws Exception {
        return new WebhookController(
            new PaymentService("rzp_test_fake", "key-secret", secret),
            jobs,
            new ObjectMapper()
        );
    }

    private static String sign(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private int post(String body, String signature) throws Exception {
        return controller(SECRET)
            .razorpay(body.getBytes(StandardCharsets.UTF_8), signature)
            .getStatusCode()
            .value();
    }

    @Test
    void queuesTheIdsOfASignedPayment() throws Exception {
        assertThat(post(CAPTURED, sign(CAPTURED, SECRET))).isEqualTo(200);
        verify(jobs).send(Job.payment("order_1", "pay_1"));
    }

    @Test
    void refusesAMissingWrongOrReusedSignature() throws Exception {
        assertThat(post(CAPTURED, null)).isEqualTo(401);
        assertThat(post(CAPTURED, sign(CAPTURED, "other"))).isEqualTo(401);
        String changed = CAPTURED.replace("order_1", "order_2");
        assertThat(post(changed, sign(CAPTURED, SECRET))).isEqualTo(401);
        verifyNoInteractions(jobs);
    }

    @Test
    void refusesEverythingWhenNoSecretIsSet() throws Exception {
        int status = controller("")
            .razorpay(CAPTURED.getBytes(StandardCharsets.UTF_8), sign(CAPTURED, SECRET))
            .getStatusCode()
            .value();
        assertThat(status).isEqualTo(401);
        verifyNoInteractions(jobs);
    }

    @Test
    void acceptsButIgnoresOtherEvents() throws Exception {
        String declined = event("payment.failed");
        assertThat(post(declined, sign(declined, SECRET))).isEqualTo(200);
        assertThat(post("{}", sign("{}", SECRET))).isEqualTo(200);
        verifyNoInteractions(jobs);
    }

    @Test
    void failsWhenTheQueueIsDownSoRazorpaySendsItAgain() {
        doThrow(new IllegalStateException("queue is down")).when(jobs).send(any());
        assertThatThrownBy(() -> post(CAPTURED, sign(CAPTURED, SECRET)))
            .isInstanceOf(IllegalStateException.class);
    }
}

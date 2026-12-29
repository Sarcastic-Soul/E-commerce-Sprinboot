package com.anish.e_commerce.lambda;

import com.amazonaws.serverless.exceptions.ContainerInitializationException;
import com.amazonaws.serverless.proxy.model.AwsProxyResponse;
import com.amazonaws.serverless.proxy.model.HttpApiV2ProxyRequest;
import com.amazonaws.serverless.proxy.spring.SpringBootLambdaContainerHandler;
import com.anish.e_commerce.ECommerceApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.web.context.support.WebApplicationContextUtils;
import software.amazon.awssdk.services.ssm.SsmClient;

/**
 * Starts the application once per Lambda version; SnapStart then copies the started
 * process. Secrets are read here, so a changed secret needs a new deploy.
 */
final class LambdaApp {

    static final SpringBootLambdaContainerHandler<HttpApiV2ProxyRequest, AwsProxyResponse> HTTP =
        start();

    private LambdaApp() {}

    static ApplicationContext context() {
        return WebApplicationContextUtils.getRequiredWebApplicationContext(HTTP.getServletContext());
    }

    private static SpringBootLambdaContainerHandler<HttpApiV2ProxyRequest, AwsProxyResponse> start() {
        loadSecrets(System.getenv("SECRETS_PATH"));
        try {
            return SpringBootLambdaContainerHandler.getHttpApiV2ProxyHandler(ECommerceApplication.class);
        } catch (ContainerInitializationException e) {
            throw new IllegalStateException("The application did not start", e);
        }
    }

    /** /brutshop/prod/JWT_SECRET becomes the system property JWT_SECRET. */
    private static void loadSecrets(String path) {
        try (SsmClient ssm = SsmClient.create()) {
            ssm.getParametersByPathPaginator(r -> r.path(path).withDecryption(true))
                .stream()
                .flatMap(page -> page.parameters().stream())
                .forEach(p ->
                    System.setProperty(p.name().substring(p.name().lastIndexOf('/') + 1), p.value())
                );
        }
    }
}

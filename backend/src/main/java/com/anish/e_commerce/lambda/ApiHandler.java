package com.anish.e_commerce.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestStreamHandler;
import com.anish.e_commerce.service.ProductService;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import org.crac.Core;
import org.crac.Resource;

/** Answers API Gateway. */
public class ApiHandler implements RequestStreamHandler, Resource {

    public ApiHandler() {
        LambdaApp.context();
        Core.getGlobalContext().register(this);
    }

    @Override
    public void handleRequest(InputStream in, OutputStream out, Context context) throws IOException {
        LambdaApp.HTTP.proxyStream(in, out, context);
    }

    /**
     * Runs the most common query once before the snapshot, so the classes it needs
     * are already loaded in every copy. The result is thrown away.
     */
    @Override
    public void beforeCheckpoint(org.crac.Context<? extends Resource> context) {
        LambdaApp.context().getBean(ProductService.class).getAllProducts(0, 12, "newest");
    }

    @Override
    public void afterRestore(org.crac.Context<? extends Resource> context) {}
}

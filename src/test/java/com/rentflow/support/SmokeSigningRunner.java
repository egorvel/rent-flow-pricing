package com.rentflow.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

/** Host-side ephemeral signing fixture; never included in the application image. */
public final class SmokeSigningRunner {
    private SmokeSigningRunner() {}

    public static void main(String[] arguments) throws Exception {
        Path directory = Path.of(arguments[0]);
        try (SignedJwtFixture fixture = new SignedJwtFixture("0.0.0.0", "host.docker.internal")) {
            write(
                    directory.resolve("customer.curl"),
                    "header = \"Authorization: Bearer "
                            + fixture.token("smoke-customer", "pricing-swagger", SignedJwtFixture.CUSTOMER) + "\"\n");
            write(directory.resolve("client-secret"), UUID.randomUUID().toString());
            RedisAclFixture.writeFiles(directory);
            write(
                    directory.resolve("environment"),
                    "PRICING_ISSUER_URI=" + fixture.issuer() + "\nPRICING_JWKS_URI=" + fixture.jwks()
                            + "\nPRICING_TOKEN_URI=" + fixture.tokenUri() + "\n");
            write(directory.resolve("ready"), "ready\n");
            new CountDownLatch(1).await();
        }
    }

    private static void write(Path path, String content) throws Exception {
        Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(path, content);
    }
}

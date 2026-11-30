package com.rentflow.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;

import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;

/** Independent, disposable ACL fixture. Never reads developer credentials. */
public final class RedisAclFixture {
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String ADMIN_PASSWORD = UUID.randomUUID().toString();
    private static final String MONITOR_PASSWORD = UUID.randomUUID().toString();
    private static final Path DIRECTORY = createDirectory();

    private RedisAclFixture() {}

    public static GenericContainer<?> container() {
        return new GenericContainer<>("redis:8.10.2-alpine")
                .withCopyToContainer(Transferable.of(acl(), 0444), "/test/users.acl")
                .withCommand("redis-server", "--aclfile", "/test/users.acl")
                .withExposedPorts(6379);
    }

    public static String acl() {
        return "user default reset off\nuser pricing-cache reset on #" + hash(PASSWORD)
                + " ~rentflow:pricing:* -@all +ping +hello +quit +select +client|setname +client|setinfo +info +get +mget +set +del\n"
                // Only the disposable test controller can inspect TTLs and inject ACL faults.
                + "user fixture-admin reset on #" + hash(ADMIN_PASSWORD) + " ~* +@all\n"
                + "user redis-monitor reset on #" + hash(MONITOR_PASSWORD) + " -@all +ping\n";
    }

    public static void writeFiles(Path directory) throws IOException {
        write(directory.resolve("spring.data.redis.username"), "pricing-cache");
        write(directory.resolve("spring.data.redis.password"), PASSWORD);
        write(directory.resolve("users.acl"), acl());
        write(directory.resolve("monitor.password"), MONITOR_PASSWORD);
    }

    public static StringRedisTemplate admin(GenericContainer<?> container) {
        RedisStandaloneConfiguration configuration =
                new RedisStandaloneConfiguration(container.getHost(), container.getMappedPort(6379));
        configuration.setUsername("fixture-admin");
        configuration.setPassword(RedisPassword.of(ADMIN_PASSWORD));
        LettuceConnectionFactory factory = new LettuceConnectionFactory(
                configuration,
                LettuceClientConfiguration.builder()
                        .commandTimeout(Duration.ofSeconds(2))
                        .build());
        factory.afterPropertiesSet();
        return new StringRedisTemplate(factory);
    }

    public static void clear(GenericContainer<?> container) {
        StringRedisTemplate template = admin(container);
        try {
            template.delete(template.keys("rentflow:pricing:*"));
        } finally {
            ((LettuceConnectionFactory) template.getConnectionFactory()).destroy();
        }
    }

    public static void command(StringRedisTemplate admin, String command, String... arguments) {
        byte[][] values = new byte[arguments.length][];
        for (int index = 0; index < arguments.length; index++) {
            values[index] = arguments[index].getBytes(StandardCharsets.UTF_8);
        }
        admin.execute((RedisCallback<Object>) connection -> connection.execute(command, values));
    }

    public static void restore(StringRedisTemplate admin) {
        command(
                admin,
                "ACL",
                "SETUSER",
                "pricing-cache",
                "reset",
                "on",
                "#" + hash(PASSWORD),
                "~rentflow:pricing:*",
                "-@all",
                "+ping",
                "+hello",
                "+quit",
                "+select",
                "+client|setname",
                "+client|setinfo",
                "+info",
                "+get",
                "+mget",
                "+set",
                "+del");
    }

    private static Path createDirectory() {
        try {
            Path directory = Files.createTempDirectory(
                    "pricing-redis-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            directory.toFile().deleteOnExit();
            writeFiles(directory);
            return directory;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not prepare private Redis test files");
        }
    }

    private static void write(Path file, String value) throws IOException {
        Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(file, value + "\n");
        file.toFile().deleteOnExit();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    public static final class Initializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext context) {
            context.getEnvironment()
                    .getPropertySources()
                    .addFirst(new ConfigTreePropertySource(
                            "isolated-redis", DIRECTORY, ConfigTreePropertySource.Option.AUTO_TRIM_TRAILING_NEW_LINE));
        }
    }
}

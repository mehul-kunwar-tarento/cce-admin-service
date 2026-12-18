package org.openphc.cce.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The role lock on a real Postgres: the same role waits, another role doesn't. */
@SpringBootTest(properties = { "JWT_ISSUER=http://127.0.0.1:1/realms/cce", "JWT_AUDIENCE=cce-admin-service",
		"KEYCLOAK_BASE_URL=http://127.0.0.1:1", "KEYCLOAK_CLIENT_SECRET=test-secret",
		"GATEWAY_BASE_URL=http://127.0.0.1:2" })
@Testcontainers
class RoleLockTest {

	// How long the first transaction keeps the lock
	private static final long HOLD_MILLIS = 1000;

	@Container
	@ServiceConnection
	static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

	@Autowired
	private RoleLock roleLock;

	@Autowired
	private TransactionTemplate transaction;

	@Test
	void sameRoleWaitsUntilTheFirstCommits() throws Exception {
		UUID role = UUID.randomUUID();

		long waited = secondWaitedMillis(role, role);

		assertThat(waited).isGreaterThanOrEqualTo(HOLD_MILLIS - 100);
	}

	@Test
	void anotherRoleDoesNotWait() throws Exception {
		long waited = secondWaitedMillis(UUID.randomUUID(), UUID.randomUUID());

		assertThat(waited).isLessThan(HOLD_MILLIS / 2);
	}

	@Test
	void withoutATransactionItThrows() {
		assertThatThrownBy(() -> roleLock.lock(UUID.randomUUID())).isInstanceOf(IllegalTransactionStateException.class);
	}

	/**
	 * A first transaction locks firstRole and keeps the lock HOLD_MILLIS; meanwhile a second one locks
	 * secondRole. Returns how long the second waited for its lock.
	 */
	private long secondWaitedMillis(UUID firstRole, UUID secondRole) throws Exception {
		CountDownLatch firstHasLock = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<?> first = pool.submit(() -> transaction.executeWithoutResult(status -> {
				roleLock.lock(firstRole);
				firstHasLock.countDown();
				sleep(HOLD_MILLIS);
			}));
			assertThat(firstHasLock.await(10, TimeUnit.SECONDS)).isTrue();

			Future<Long> second = pool.submit(() -> transaction.execute(status -> {
				long start = System.nanoTime();
				roleLock.lock(secondRole);
				return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
			}));
			long waited = second.get(10, TimeUnit.SECONDS);
			first.get(10, TimeUnit.SECONDS);
			return waited;
		} finally {
			pool.shutdown();
		}
	}

	private void sleep(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}

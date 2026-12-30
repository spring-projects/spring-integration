/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.jdbc.lock;

import java.time.Duration;
import java.util.ConcurrentModificationException;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Lock;

import javax.sql.DataSource;

import org.h2.jdbc.JdbcSQLSyntaxErrorException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextException;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.integration.support.locks.DistributedLock;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.awaitility.Awaitility.await;

/**
 * @author Dave Syer
 * @author Artem Bilan
 * @author Stefan Vassilev
 * @author Alexandre Strubel
 * @author Unseok Kim
 * @author Eddie Cho
 * @author Glenn Renfro
 * @author Seunghyeon An
 * @author Peter Isberg
 *
 * @since 4.3
 */
@SpringJUnitConfig
@DirtiesContext
class JdbcLockRegistryTests {

	private final AsyncTaskExecutor taskExecutor = new SimpleAsyncTaskExecutor();

	@Autowired
	private JdbcLockRegistry registry;

	@Autowired
	private LockRepository client;

	@Autowired
	private DataSource dataSource;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Autowired
	private ApplicationContext context;

	@BeforeEach
	public void clear() {
		this.registry.expireUnusedOlderThan(-10000);
		this.client.close();
	}

	@Test
	void testLock() throws Exception {
		for (int i = 0; i < 10; i++) {
			Lock lock = this.registry.obtain("foo");
			lock.lock();
			try {
				assertThat(TestUtils.<Map<String, Lock>>getPropertyValue(this.registry, "locks").size()).isEqualTo(1);
			}
			finally {
				lock.unlock();
			}
		}

		this.registry.expireUnusedOlderThan(-10000);
		assertThat(TestUtils.<Map<String, Lock>>getPropertyValue(this.registry, "locks")).isEmpty();
	}

	@Test
	void testLockInterruptibly() throws Exception {
		for (int i = 0; i < 10; i++) {
			Lock lock = this.registry.obtain("foo");
			lock.lockInterruptibly();
			try {
				assertThat(TestUtils.<Map<String, Lock>>getPropertyValue(this.registry, "locks").size()).isEqualTo(1);
			}
			finally {
				lock.unlock();
			}
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void testLockWithCustomTtl() throws Exception {
		JdbcLockRegistry lockRegistry = new JdbcLockRegistry(client, Duration.ofMillis(100));
		long sleepTimeLongerThanDefaultTTL = 110;
		for (int i = 0; i < 10; i++) {
			DistributedLock lock = lockRegistry.obtain("foo");
			lock.lock(Duration.ofMillis(200));
			try {
				assertThat(TestUtils.<Map<String, Lock>>getPropertyValue(lockRegistry, "locks")).hasSize(1);
				Thread.sleep(sleepTimeLongerThanDefaultTTL);
			}
			finally {
				lock.unlock();
			}
		}

		lockRegistry.expireUnusedOlderThan(-10000);
		assertThat(TestUtils.<Map<String, Lock>>getPropertyValue(lockRegistry, "locks")).isEmpty();
	}

	@Test
	@SuppressWarnings("unchecked")
	void testTryLockWithCustomTtl() throws Exception {
		JdbcLockRegistry lockRegistry = new JdbcLockRegistry(client, Duration.ofMillis(100));
		long sleepTimeLongerThanDefaultTTL = 110;
		for (int i = 0; i < 10; i++) {
			DistributedLock lock = lockRegistry.obtain("foo");
			lock.tryLock(Duration.ofMillis(100), Duration.ofMillis(200));
			try {
				assertThat(TestUtils.<Map<String, Lock>>getPropertyValue(lockRegistry, "locks")).hasSize(1);
				Thread.sleep(sleepTimeLongerThanDefaultTTL);
			}
			finally {
				lock.unlock();
			}
		}

		lockRegistry.expireUnusedOlderThan(-10000);
		assertThat(TestUtils.<Map<String, Lock>>getPropertyValue(lockRegistry, "locks")).isEmpty();
	}

	@Test
	void testReentrantLock() {
		for (int i = 0; i < 10; i++) {
			Lock lock1 = this.registry.obtain("foo");
			lock1.lock();
			try {
				Lock lock2 = this.registry.obtain("foo");
				assertThat(lock2).isSameAs(lock1);
				lock2.lock();
				lock2.unlock();
			}
			finally {
				lock1.unlock();
			}
		}
	}

	@Test
	void testReentrantLockInterruptibly() throws Exception {
		for (int i = 0; i < 10; i++) {
			Lock lock1 = this.registry.obtain("foo");
			lock1.lockInterruptibly();
			try {
				Lock lock2 = this.registry.obtain("foo");
				assertThat(lock2).isSameAs(lock1);
				lock2.lockInterruptibly();
				lock2.unlock();
			}
			finally {
				lock1.unlock();
			}
		}
	}

	@Test
	void testReentrantLockAfterExpiration() throws Exception {
		DefaultLockRepository client = new DefaultLockRepository(dataSource);
		client.setApplicationContext(this.context);
		client.afterPropertiesSet();
		client.afterSingletonsInstantiated();
		JdbcLockRegistry registry = new JdbcLockRegistry(client, Duration.ofMillis(1));
		Lock lock1 = registry.obtain("foo");
		assertThat(lock1.tryLock()).isTrue();
		Thread.sleep(100);
		try {
			Lock lock2 = registry.obtain("foo");
			assertThat(lock2).isSameAs(lock1);
			assertThat(lock2.tryLock()).isTrue();
			lock2.unlock();
		}
		finally {
			lock1.unlock();
		}
	}

	@Test
	void testTwoLocks() throws Exception {
		for (int i = 0; i < 10; i++) {
			Lock lock1 = this.registry.obtain("foo");
			lock1.lockInterruptibly();
			try {
				Lock lock2 = this.registry.obtain("bar");
				assertThat(lock2).isNotSameAs(lock1);
				lock2.lockInterruptibly();
				lock2.unlock();
			}
			finally {
				lock1.unlock();
			}
		}
	}

	@Test
	void testTwoThreadsSecondFailsToGetLock() throws Exception {
		final Lock lock1 = this.registry.obtain("foo");
		lock1.lockInterruptibly();
		final AtomicBoolean locked = new AtomicBoolean();
		final CountDownLatch latch = new CountDownLatch(1);
		Future<Object> result = this.taskExecutor.submit(() -> {
			Lock lock2 = JdbcLockRegistryTests.this.registry.obtain("foo");
			locked.set(lock2.tryLock(200, TimeUnit.MILLISECONDS));
			latch.countDown();
			try {
				lock2.unlock();
			}
			catch (Exception e) {
				return e;
			}
			return null;
		});
		assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(locked.get()).isFalse();
		lock1.unlock();
		Object ise = result.get(10, TimeUnit.SECONDS);
		assertThat(ise).isInstanceOf(IllegalMonitorStateException.class);
		assertThat(((Exception) ise).getMessage()).contains("own");
	}

	@Test
	void testTwoThreads() throws Exception {
		final Lock lock1 = this.registry.obtain("foo");
		final AtomicBoolean locked = new AtomicBoolean();
		final CountDownLatch latch1 = new CountDownLatch(1);
		final CountDownLatch latch2 = new CountDownLatch(1);
		final CountDownLatch latch3 = new CountDownLatch(1);
		lock1.lockInterruptibly();
		this.taskExecutor.execute(() -> {
			Lock lock2 = JdbcLockRegistryTests.this.registry.obtain("foo");
			try {
				latch1.countDown();
				lock2.lockInterruptibly();
				latch2.await(10, TimeUnit.SECONDS);
				locked.set(true);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			finally {
				lock2.unlock();
				latch3.countDown();
			}
		});
		assertThat(latch1.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(locked.get()).isFalse();
		lock1.unlock();
		latch2.countDown();
		assertThat(latch3.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(locked.get()).isTrue();
	}

	@Test
	void testTwoThreadsDifferentRegistries() throws Exception {
		for (int i = 0; i < 100; i++) {

			final JdbcLockRegistry registry1 = new JdbcLockRegistry(this.client);
			DefaultLockRepository client2 = new DefaultLockRepository(this.dataSource);
			client2.setTransactionManager(this.transactionManager);
			client2.afterPropertiesSet();
			client2.afterSingletonsInstantiated();
			final JdbcLockRegistry registry2 = new JdbcLockRegistry(client2);
			final Lock lock1 = registry1.obtain("foo");
			final AtomicBoolean locked = new AtomicBoolean();
			final CountDownLatch latch1 = new CountDownLatch(1);
			final CountDownLatch latch2 = new CountDownLatch(1);
			final CountDownLatch latch3 = new CountDownLatch(1);
			lock1.lockInterruptibly();
			this.taskExecutor.execute(() -> {
				Lock lock2 = registry2.obtain("foo");
				try {
					latch1.countDown();
					lock2.lockInterruptibly();
					latch2.await(10, TimeUnit.SECONDS);
					locked.set(true);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				finally {
					lock2.unlock();
					latch3.countDown();
				}
			});
			assertThat(latch1.await(10, TimeUnit.SECONDS)).isTrue();
			assertThat(locked.get()).isFalse();
			lock1.unlock();
			latch2.countDown();
			assertThat(latch3.await(10, TimeUnit.SECONDS)).isTrue();
			assertThat(locked.get()).isTrue();

		}
	}

	@Test
	void testTryLockInterruptedWhileWaitingThrowsInterruptedException() throws Exception {
		JdbcLockRegistry registry1 = new JdbcLockRegistry(this.client);
		DefaultLockRepository client2 = new DefaultLockRepository(this.dataSource);
		client2.setTransactionManager(this.transactionManager);
		client2.afterPropertiesSet();
		client2.afterSingletonsInstantiated();
		JdbcLockRegistry registry2 = new JdbcLockRegistry(client2);
		// Long enough that the interrupt reaches the waiter in its sleep between attempts, not in a JDBC call
		registry2.setIdleBetweenTries(Duration.ofSeconds(10));
		Lock lock1 = registry1.obtain("interruptedTryLock");
		Lock lock2 = registry2.obtain("interruptedTryLock");
		lock1.lockInterruptibly();
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		try {
			AtomicReference<Thread> waiter = new AtomicReference<>();
			Future<Boolean> interruptedAfterTryLock = executorService.submit(() -> {
				waiter.set(Thread.currentThread());
				assertThatExceptionOfType(InterruptedException.class)
						.isThrownBy(() -> lock2.tryLock(30, TimeUnit.SECONDS));
				return Thread.currentThread().isInterrupted();
			});
			await().until(() -> isSleepingBetweenAttempts(waiter.get()));
			waiter.get().interrupt();

			// The interrupted status is restored, as lockInterruptibly() does
			assertThat(interruptedAfterTryLock.get(10, TimeUnit.SECONDS)).isTrue();

			lock1.unlock();
			// Would time out if the interrupted waiter had kept the local lock
			assertThat(lock2.tryLock(10, TimeUnit.SECONDS)).isTrue();
			lock2.unlock();
		}
		finally {
			executorService.shutdownNow();
			client2.close();
		}
	}

	/**
	 * Tell whether the thread is in the {@link Thread#sleep} a {@link JdbcLockRegistry} lock takes between
	 * attempts. An interrupt delivered there surfaces as an {@link InterruptedException} in the lock itself,
	 * while one delivered during a JDBC call can be reported by the driver in its own way.
	 */
	private static boolean isSleepingBetweenAttempts(Thread thread) {
		if (thread == null) {
			return false;
		}
		StackTraceElement[] stack = thread.getStackTrace();
		int caller = 0;
		while (caller < stack.length && isJdkFrame(stack[caller])) {
			caller++;
		}
		return caller > 0 && caller < stack.length
				&& stack[caller].getClassName().startsWith(JdbcLockRegistry.class.getName() + "$")
				&& stack[caller - 1].getClassName().equals(Thread.class.getName())
				&& stack[caller - 1].getMethodName().equals("sleep");
	}

	private static boolean isJdkFrame(StackTraceElement frame) {
		return frame.getClassName().startsWith("java.") || frame.getClassName().startsWith("jdk.");
	}

	@Test
	void testTwoThreadsWrongOneUnlocks() throws Exception {
		final Lock lock = this.registry.obtain("foo");
		lock.lockInterruptibly();
		final AtomicBoolean locked = new AtomicBoolean();
		final CountDownLatch latch = new CountDownLatch(1);
		Future<Object> result =
				this.taskExecutor.submit(() -> {
					try {
						lock.unlock();
					}
					catch (Exception e) {
						latch.countDown();
						return e;
					}
					return null;
				});
		assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(locked.get()).isFalse();
		lock.unlock();
		Object imse = result.get(10, TimeUnit.SECONDS);
		assertThat(imse).isInstanceOf(IllegalMonitorStateException.class);
		assertThat(((Exception) imse).getMessage()).contains("own");
	}

	@Test
	void testLockRenew() {
		final Lock lock = this.registry.obtain("foo");

		assertThat(lock.tryLock()).isTrue();
		try {
			registry.renewLock("foo");
		}
		finally {
			lock.unlock();
		}
	}

	@Test
	void testLockRenewLockNotOwned() {
		this.registry.obtain("foo");

		assertThatExceptionOfType(IllegalMonitorStateException.class)
				.isThrownBy(() -> registry.renewLock("foo"));
	}

	@Test
	void testLockRenewWithCustomTtl() throws InterruptedException {
		DefaultLockRepository clientOfAnotherProcess = new DefaultLockRepository(dataSource);
		clientOfAnotherProcess.setApplicationContext(this.context);
		clientOfAnotherProcess.afterPropertiesSet();
		clientOfAnotherProcess.afterSingletonsInstantiated();
		JdbcLockRegistry registryOfAnotherProcess = new JdbcLockRegistry(clientOfAnotherProcess, Duration.ofMillis(100));
		final DistributedLock lock = this.registry.obtain("foo");
		final Lock lockOfAnotherProcess = registryOfAnotherProcess.obtain("foo");

		assertThat(lock.tryLock(Duration.ofMillis(100), Duration.ofMillis(100))).isTrue();
		try {
			registry.renewLock("foo", Duration.ofSeconds(2));
			Thread.sleep(110);
			assertThat(lockOfAnotherProcess.tryLock(100, TimeUnit.MILLISECONDS)).isFalse();
		}
		finally {
			Assertions.assertDoesNotThrow(lock::unlock);
		}
	}

	@Test
	void concurrentObtainCapacityTest() throws InterruptedException {
		final int keyCnt = 500;
		final int capacityCnt = 179;
		final int threadCnt = 4;

		final CountDownLatch countDownLatch = new CountDownLatch(threadCnt);
		registry.setCacheCapacity(capacityCnt);
		final ExecutorService executorService = Executors.newFixedThreadPool(threadCnt);

		for (int i = 0; i < keyCnt; i++) {
			int finalI = i;
			executorService.submit(() -> {
				countDownLatch.countDown();
				try {
					countDownLatch.await();
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				String keyId = "foo:" + finalI;
				Lock obtain = registry.obtain(keyId);
				obtain.lock();
				obtain.unlock();
			});
		}
		executorService.shutdown();
		executorService.awaitTermination(5, TimeUnit.SECONDS);

		//capacity limit test
		assertThat(getRegistryLocks(registry)).hasSize(capacityCnt);

		registry.expireUnusedOlderThan(-1000);
		assertThat(getRegistryLocks(registry)).isEmpty();
	}

	@Test
	void concurrentObtainRemoveOrderTest() throws InterruptedException {
		final int threadCnt = 2;
		final int dummyLockCnt = 3;

		final CountDownLatch countDownLatch = new CountDownLatch(threadCnt);
		registry.setCacheCapacity(threadCnt);
		final ExecutorService executorService = Executors.newFixedThreadPool(threadCnt);
		final Queue<String> remainLockCheckQueue = new LinkedBlockingQueue<>();

		//Removed due to capcity limit
		for (int i = 0; i < dummyLockCnt; i++) {
			Lock obtainLock0 = registry.obtain("foo:" + i);
			obtainLock0.lock();
			obtainLock0.unlock();
		}

		for (int i = dummyLockCnt; i < threadCnt + dummyLockCnt; i++) {
			int finalI = i;
			executorService.submit(() -> {
				countDownLatch.countDown();
				try {
					countDownLatch.await();
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				String keyId = "foo:" + finalI;
				remainLockCheckQueue.offer(keyId);
				Lock obtain = registry.obtain(keyId);
				obtain.lock();
				obtain.unlock();
			});
		}

		executorService.shutdown();
		executorService.awaitTermination(5, TimeUnit.SECONDS);

		assertThat(getRegistryLocks(registry)).containsKeys(
				remainLockCheckQueue.toArray(new String[0]));
	}

	@Test
	void concurrentObtainAccessRemoveOrderTest() throws InterruptedException {
		final int threadCnt = 2;
		final int dummyLockCnt = 3;

		final int CAPACITY_CNT = threadCnt + 1;
		final String REMAIN_DUMMY_LOCK_KEY = "foo:1";

		final CountDownLatch countDownLatch = new CountDownLatch(threadCnt);
		registry.setCacheCapacity(CAPACITY_CNT);
		final ExecutorService executorService = Executors.newFixedThreadPool(threadCnt);
		final Queue<String> remainLockCheckQueue = new LinkedBlockingQueue<>();

		//Removed due to capcity limit
		for (int i = 0; i < dummyLockCnt; i++) {
			Lock obtainLock0 = registry.obtain("foo:" + i);
			obtainLock0.lock();
			obtainLock0.unlock();
		}

		Lock obtainLock0 = registry.obtain(REMAIN_DUMMY_LOCK_KEY);
		obtainLock0.lock();
		obtainLock0.unlock();
		remainLockCheckQueue.offer(REMAIN_DUMMY_LOCK_KEY);

		for (int i = dummyLockCnt; i < threadCnt + dummyLockCnt; i++) {
			int finalI = i;
			executorService.submit(() -> {
				countDownLatch.countDown();
				try {
					countDownLatch.await();
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				String keyId = "foo:" + finalI;
				remainLockCheckQueue.offer(keyId);
				Lock obtain = registry.obtain(keyId);
				obtain.lock();
				obtain.unlock();
			});
		}

		executorService.shutdown();
		executorService.awaitTermination(5, TimeUnit.SECONDS);

		assertThat(getRegistryLocks(registry)).containsKeys(
				remainLockCheckQueue.toArray(new String[remainLockCheckQueue.size()]));
	}

	@Test
	void setCapacityTest() {
		final int capacityCnt = 4;
		registry.setCacheCapacity(capacityCnt);

		registry.obtain("foo:1");
		registry.obtain("foo:2");
		registry.obtain("foo:3");

		//capacity 4->3
		registry.setCacheCapacity(capacityCnt - 1);

		registry.obtain("foo:4");

		assertThat(getRegistryLocks(registry))
				.hasSize(3)
				.containsKeys("foo:2", "foo:3", "foo:4");

		//capacity 3->4
		registry.setCacheCapacity(capacityCnt);
		registry.obtain("foo:5");
		assertThat(getRegistryLocks(registry))
				.hasSize(4)
				.containsKeys("foo:3", "foo:4", "foo:5");
	}

	@Test
	void noTableThrowsExceptionOnStart() {
		try (TestUtils.TestApplicationContext testApplicationContext = TestUtils.createTestApplicationContext()) {
			DefaultLockRepository client = new DefaultLockRepository(this.dataSource);
			client.setPrefix("TEST_");
			client.setTransactionManager(this.transactionManager);
			testApplicationContext.registerBean("client", client);
			assertThatExceptionOfType(ApplicationContextException.class)
					.isThrownBy(testApplicationContext::refresh)
					.withRootCauseExactlyInstanceOf(JdbcSQLSyntaxErrorException.class)
					.withStackTraceContaining("Table \"TEST_LOCK\" not found");
		}
	}

	@Test
	void testUnlockAfterLockStatusHasBeenExpiredAndLockHasBeenAcquiredByAnotherProcess() throws Exception {
		Duration ttl = Duration.ofMillis(100);
		DefaultLockRepository client1 = new DefaultLockRepository(dataSource);
		client1.setApplicationContext(this.context);
		client1.afterPropertiesSet();
		client1.afterSingletonsInstantiated();
		DefaultLockRepository client2 = new DefaultLockRepository(dataSource);
		client2.setApplicationContext(this.context);
		client2.afterPropertiesSet();
		client2.afterSingletonsInstantiated();
		JdbcLockRegistry process1Registry = new JdbcLockRegistry(client1, ttl);
		JdbcLockRegistry process2Registry = new JdbcLockRegistry(client2, ttl);
		Lock lock1 = process1Registry.obtain("foo");
		Lock lock2 = process2Registry.obtain("foo");

		lock1.lock();
		Thread.sleep(ttl.toMillis());
		assertThat(lock2.tryLock()).isTrue();

		assertThatExceptionOfType(ConcurrentModificationException.class)
				.isThrownBy(lock1::unlock);
		lock2.unlock();
	}

	@Test
	void testUnlockAfterLockStatusHasBeenExpiredAndDeleted() throws Exception {
		DefaultLockRepository client = new DefaultLockRepository(dataSource);
		client.setApplicationContext(this.context);
		client.afterPropertiesSet();
		client.afterSingletonsInstantiated();
		JdbcLockRegistry registry = new JdbcLockRegistry(client, Duration.ofMillis(100));
		Lock lock = registry.obtain("foo");

		lock.lock();
		Thread.sleep(200);
		client.deleteExpired();

		assertThatExceptionOfType(ConcurrentModificationException.class)
				.isThrownBy(lock::unlock);
	}

	@Test
	void testPathForCanBeOverridden() {
		DefaultLockRepository client = new DefaultLockRepository(dataSource);
		client.setApplicationContext(this.context);
		client.afterPropertiesSet();
		client.afterSingletonsInstantiated();
		JdbcLockRegistry registry = new JdbcLockRegistry(client) {

			@Override
			protected String pathFor(String input) {
				return input;
			}
		};

		final String lockKey = "foo";
		Lock lock = registry.obtain(lockKey);
		String lockPath = TestUtils.getPropertyValue(lock, "path");

		assertThat(lockPath).isEqualTo(lockKey);
	}

	@Test
	void notUsedLockIsEvictedOnCacheLimit() throws InterruptedException {
		DefaultLockRepository client = new DefaultLockRepository(dataSource);
		client.setApplicationContext(this.context);
		client.afterPropertiesSet();
		client.afterSingletonsInstantiated();
		JdbcLockRegistry registry = new JdbcLockRegistry(client);
		registry.setCacheCapacity(2);

		CountDownLatch lock1Latch = new CountDownLatch(1);
		CountDownLatch furtherLocksLatch = new CountDownLatch(1);

		Executors.newSingleThreadExecutor()
				.execute(() -> {
					DistributedLock lock1 = registry.obtain("lock1");
					lock1.lock();
					try {
						furtherLocksLatch.countDown();
						lock1Latch.await(10, TimeUnit.SECONDS);
					}
					catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
					finally {
						lock1.unlock();
					}
				});

		assertThat(furtherLocksLatch.await(10, TimeUnit.SECONDS)).isTrue();
		// Two new locks to overcharge the cache.
		// The 'lock2' is evicted by 'lock3' because it is not locked.
		registry.obtain("lock2");
		registry.obtain("lock3");

		DistributedLock lock1 = registry.obtain("lock1");

		// Cannot lock because 'lock1' is still locked by another thread
		assertThat(lock1.tryLock(1, TimeUnit.SECONDS)).isFalse();

		lock1Latch.countDown();

		assertThatNoException().isThrownBy(() -> {
			lock1.lock();
			lock1.unlock();
		});
	}

	@Test
	void cannotAcquireLockExceptionOnCacheLimit() {
		DefaultLockRepository client = new DefaultLockRepository(dataSource);
		client.setApplicationContext(this.context);
		client.afterPropertiesSet();
		client.afterSingletonsInstantiated();
		JdbcLockRegistry registry = new JdbcLockRegistry(client);
		registry.setCacheCapacity(2);

		DistributedLock lock1 = registry.obtain("lock1");
		lock1.lock();
		try {
			DistributedLock lock2 = registry.obtain("lock2");
			lock2.lock();
			try {
				assertThatExceptionOfType(CannotAcquireLockException.class)
						.isThrownBy(() -> registry.obtain("lock3"))
						.withMessageStartingWith("There are already 2 unique JDBC locks acquired in the application")
						.withMessageEndingWith("Cannot obtain more at the moment.");
			}
			finally {
				lock2.unlock();
			}
		}
		finally {
			lock1.unlock();
		}
	}

	@Test
	void unusedLockIsStale() {
		DefaultLockRepository client = new DefaultLockRepository(dataSource);
		client.setApplicationContext(this.context);
		client.afterPropertiesSet();
		client.afterSingletonsInstantiated();
		JdbcLockRegistry registry = new JdbcLockRegistry(client);
		registry.setCacheCapacity(1);

		DistributedLock lock1 = registry.obtain("lock1");
		registry.obtain("lock2");

		assertThatExceptionOfType(CannotAcquireLockException.class)
				.isThrownBy(lock1::lock)
				.havingCause()
				.isInstanceOf(IllegalStateException.class)
				.withMessageStartingWith("The lock 'lock1' was evicted from the exhausted cache due to its unused period for");
	}

	@Test
	void evictedLockCannotBeAcquiredAfterSameKeyIsReobtained() {
		DistributedLock evictedLock = this.registry.obtain("invoice-7");
		this.registry.expireUnusedOlderThan(0);
		DistributedLock freshLock = this.registry.obtain("invoice-7");
		assertThat(freshLock).isNotSameAs(evictedLock);

		DefaultLockRepository otherClient = new DefaultLockRepository(this.dataSource);
		otherClient.setApplicationContext(this.context);
		otherClient.afterPropertiesSet();
		otherClient.afterSingletonsInstantiated();

		try (otherClient) {
			JdbcLockRegistry otherRegistry = new JdbcLockRegistry(otherClient);
			freshLock.lock();
			try {
				assertThatExceptionOfType(CannotAcquireLockException.class)
						.isThrownBy(evictedLock::lock)
						.havingCause()
						.isInstanceOf(IllegalStateException.class)
						.withMessageStartingWith(
								"The lock 'invoice-7' was evicted from the exhausted cache due to its unused period for");

				assertThat(otherRegistry.obtain("invoice-7").tryLock()).isFalse();
			}
			finally {
				freshLock.unlock();
			}

			DistributedLock otherLock = otherRegistry.obtain("invoice-7");
			assertThat(otherLock.tryLock()).isTrue();
			otherLock.unlock();
		}
	}

	@Test
	void shrinkingCacheCapacityEvictsUnusedEntries() {
		DefaultLockRepository client = new DefaultLockRepository(dataSource);
		client.setApplicationContext(this.context);
		client.afterPropertiesSet();
		client.afterSingletonsInstantiated();
		JdbcLockRegistry registry = new JdbcLockRegistry(client);
		registry.setCacheCapacity(2);

		DistributedLock lock1 = registry.obtain("lock1");
		lock1.lock();
		try {
			DistributedLock lock2 = registry.obtain("lock2");
			registry.setCacheCapacity(1);
			assertThatExceptionOfType(CannotAcquireLockException.class)
					.isThrownBy(lock2::lock)
					.havingCause()
					.isInstanceOf(IllegalStateException.class)
					.withMessageStartingWith(
							"The lock 'lock2' was evicted from the exhausted cache due to its unused period for");
		}
		finally {
			lock1.unlock();
		}
	}

	@Test
	void obtainDoesNotEvictCurrentlyHeldLockOfRequestedKey() {
		DefaultLockRepository client = new DefaultLockRepository(dataSource);
		client.setApplicationContext(this.context);
		client.afterPropertiesSet();
		client.afterSingletonsInstantiated();
		JdbcLockRegistry registry = new JdbcLockRegistry(client);
		registry.setCacheCapacity(2);

		DistributedLock lock1 = registry.obtain("lock1");
		lock1.lock();
		try {
			DistributedLock lock2 = registry.obtain("lock2");
			lock2.lock();
			try {
				// Shrinking the capacity below the number of currently held locks forces
				// the next `obtain` for an already-cached, held key to see `size() > cacheCapacity`.
				registry.setCacheCapacity(1);

				Map<String, Lock> registryLocks = getRegistryLocks(registry);

				assertThat(registryLocks).containsKeys("lock1", "lock2");

				assertThat(registry.obtain("lock1")).isSameAs(lock1);

				assertThat(registryLocks).containsKeys("lock1", "lock2");

				assertThatNoException().isThrownBy(lock1::lock);

				lock1.unlock();
			}
			finally {
				lock2.unlock();
			}
		}
		finally {
			lock1.unlock();
		}
	}

	private static Map<String, Lock> getRegistryLocks(JdbcLockRegistry registry) {
		return TestUtils.getPropertyValue(registry, "locks");
	}

}

/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.redis.util;

import java.time.Duration;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

import org.springframework.dao.CannotAcquireLockException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.BoundValueOperations;
import org.springframework.data.redis.core.SetSpec;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.integration.redis.RedisContainerTest;
import org.springframework.integration.redis.util.RedisLockRegistry.RedisLockType;
import org.springframework.integration.support.locks.DistributedLock;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

/**
 * @author Gary Russell
 * @author Konstantin Yakimov
 * @author Artem Bilan
 * @author Vedran Pavic
 * @author Unseok Kim
 * @author Artem Vozhdayenko
 * @author Anton Gabov
 * @author Eddie Cho
 * @author Youbin Wu
 * @author Glenn Renfro
 * @author Jiandong Ma
 * @author Yordan Tsintsov
 * @author Yingzi Zhang
 * @author Peter Isberg
 * @author Aryan Mori
 *
 * @since 4.0
 *
 */
@ParameterizedClass
@EnumSource(RedisLockType.class)
class RedisLockRegistryTests implements RedisContainerTest {

	private final Log logger = LogFactory.getLog(getClass());

	private final String registryKey = UUID.randomUUID().toString();

	private final String registryKey2 = UUID.randomUUID().toString();

	private static RedisConnectionFactory redisConnectionFactory;

	private final RedisLockType testRedisLockType;

	RedisLockRegistryTests(RedisLockType redisLockType) {
		this.testRedisLockType = redisLockType;
	}

	@BeforeAll
	static void setupConnections() {
		redisConnectionFactory = RedisContainerTest.connectionFactory();
	}

	@BeforeEach
	@AfterEach
	void setupShutDown() {
		StringRedisTemplate template = this.createTemplate();
		template.delete(this.registryKey + ":*");
		template.delete(this.registryKey2 + ":*");
	}

	private StringRedisTemplate createTemplate() {
		return new StringRedisTemplate(redisConnectionFactory);
	}

	@Test
	void testLock() {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		for (int i = 0; i < 10; i++) {
			Lock lock = registry.obtain("foo");
			lock.lock();
			try {
				assertThat(getRedisLockRegistryLocks(registry)).hasSize(1);
			}
			finally {
				lock.unlock();
			}
		}
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
		registry.destroy();
	}

	@Test
	void testLockWithCustomTtl() throws InterruptedException {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey, 100);
		long sleepTimeLongerThanDefaultTTL = 200;
		registry.setRedisLockType(testRedisLockType);
		for (int i = 0; i < 3; i++) {
			DistributedLock lock = registry.obtain("foo");
			lock.lock(Duration.ofMillis(500));
			try {
				assertThat(getRedisLockRegistryLocks(registry)).hasSize(1);
				Thread.sleep(sleepTimeLongerThanDefaultTTL);
			}
			finally {
				assertThatNoException().isThrownBy(lock::unlock);
			}
		}
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
	}

	@Test
	void testTryLockWithCustomTtl() throws InterruptedException {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey, 100);
		long sleepTimeLongerThanDefaultTTL = 200;
		registry.setRedisLockType(testRedisLockType);
		for (int i = 0; i < 3; i++) {
			DistributedLock lock = registry.obtain("foo");
			lock.tryLock(Duration.ofMillis(100), Duration.ofMillis(500));
			try {
				assertThat(getRedisLockRegistryLocks(registry)).hasSize(1);
				Thread.sleep(sleepTimeLongerThanDefaultTTL);
			}
			finally {
				assertThatNoException().isThrownBy(lock::unlock);
			}
		}
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
	}

	@Test
	void testTryLockWaitTimeIncludesWaitingForTheLocalLock() throws Exception {
		RedisLockRegistry otherRegistry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		otherRegistry.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		registry.setIdleBetweenTries(Duration.ofMillis(10));
		Lock otherLock = otherRegistry.obtain("timedLock");
		otherLock.lock();
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		try {
			Lock lock = registry.obtain("timedLock");
			ReentrantLock localLock = TestUtils.getPropertyValue(lock, "localLock");
			// Holds the local lock while it waits for the one in Redis
			Future<Boolean> firstTryLock = executorService.submit(() -> lock.tryLock(300, TimeUnit.MILLISECONDS));
			await().pollInterval(Duration.ofMillis(10)).until(localLock::isLocked);
			long start = System.currentTimeMillis();
			assertThat(lock.tryLock(400, TimeUnit.MILLISECONDS)).isFalse();
			assertThat(System.currentTimeMillis() - start).isLessThan(600);
			assertThat(firstTryLock.get(10, TimeUnit.SECONDS)).isFalse();
		}
		finally {
			executorService.shutdownNow();
			otherLock.unlock();
			otherRegistry.destroy();
			registry.destroy();
		}
	}

	@Test
	void testTryLockWaitTimeIsKeptAfterAnUnlockMessage() throws Exception {
		RedisLockRegistry otherRegistry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		otherRegistry.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		registry.setIdleBetweenTries(Duration.ofMillis(10));
		Lock otherLock = otherRegistry.obtain("timedLock");
		otherLock.lock();
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
		try {
			Lock lock = registry.obtain("timedLock");
			String lockKey = this.registryKey + ":timedLock";
			long start = System.currentTimeMillis();
			Future<Boolean> tryLock = executorService.submit(() -> lock.tryLock(400, TimeUnit.MILLISECONDS));
			if (this.testRedisLockType == RedisLockType.PUB_SUB_LOCK) {
				awaitWaitingForUnlockMessage(registry, lockKey);
				// A late unlock message while the lock is still held, as when another client takes it first
				String channel = this.registryKey + "-channel:" + lockKey;
				scheduler.schedule(() -> createTemplate().convertAndSend(channel, lockKey),
						start + 300 - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
			}
			assertThat(tryLock.get(10, TimeUnit.SECONDS)).isFalse();
			assertThat(System.currentTimeMillis() - start).isLessThan(600);
		}
		finally {
			scheduler.shutdownNow();
			executorService.shutdownNow();
			otherLock.unlock();
			otherRegistry.destroy();
			registry.destroy();
		}
	}

	private static void awaitWaitingForUnlockMessage(RedisLockRegistry registry, String lockKey) {
		// The waiter adds its key only once the listener container has started, which waits for the subscription.
		// The listener is created by the first waiter, so the nested path can still be missing at the first polls.
		await().ignoreException(IllegalArgumentException.class)
				.until(() -> TestUtils.<Map<String, ?>>getPropertyValue(registry, "unlockNotifyMessageListener.notifyMap")
						.containsKey(lockKey));
	}

	@Test
	void testTryLockInterruptedWhileWaitingThrowsInterruptedException() throws Exception {
		RedisLockRegistry otherRegistry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		otherRegistry.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		// Long enough that the interrupt reaches a spin lock waiter in its sleep between attempts, not in a Redis call
		registry.setIdleBetweenTries(Duration.ofSeconds(10));
		Lock otherLock = otherRegistry.obtain("interruptedTryLock");
		otherLock.lock();
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		try {
			Lock lock = registry.obtain("interruptedTryLock");
			AtomicReference<Thread> waiter = new AtomicReference<>();
			Future<Boolean> interruptedAfterTryLock = executorService.submit(() -> {
				waiter.set(Thread.currentThread());
				assertThatExceptionOfType(InterruptedException.class)
						.isThrownBy(() -> lock.tryLock(30, TimeUnit.SECONDS));
				return Thread.currentThread().isInterrupted();
			});
			await().until(() -> isWaitingBetweenAttempts(waiter.get()));
			waiter.get().interrupt();

			// The interrupted status is restored, as lockInterruptibly() does
			assertThat(interruptedAfterTryLock.get(10, TimeUnit.SECONDS)).isTrue();

			otherLock.unlock();
			// Would time out if the interrupted waiter had kept the local lock
			assertThat(lock.tryLock(10, TimeUnit.SECONDS)).isTrue();
			lock.unlock();
		}
		finally {
			executorService.shutdownNow();
			otherRegistry.destroy();
			registry.destroy();
		}
	}

	/**
	 * Tell whether the thread waits between attempts in a {@link RedisLockRegistry} lock's own code: the
	 * {@link Thread#sleep} of a spin lock or the wait for an unlock message of a pub-sub lock. An interrupt
	 * delivered there surfaces as an {@link InterruptedException} in the lock itself, while one delivered
	 * during a Redis command is reported by the driver as a runtime exception.
	 */
	private static boolean isWaitingBetweenAttempts(Thread thread) {
		if (thread == null) {
			return false;
		}
		StackTraceElement[] stack = thread.getStackTrace();
		int caller = 0;
		while (caller < stack.length && isJdkFrame(stack[caller])) {
			caller++;
		}
		if (caller == 0 || caller == stack.length
				|| !stack[caller].getClassName().startsWith(RedisLockRegistry.class.getName() + "$")) {

			return false;
		}
		StackTraceElement waitFrame = stack[caller - 1];
		String waitClass = waitFrame.getClassName();
		String waitMethod = waitFrame.getMethodName();
		return (waitClass.equals(Thread.class.getName()) && waitMethod.equals("sleep"))
				|| (waitClass.equals(CompletableFuture.class.getName()) && waitMethod.equals("get"));
	}

	private static boolean isJdkFrame(StackTraceElement frame) {
		return frame.getClassName().startsWith("java.") || frame.getClassName().startsWith("jdk.");
	}

	@Test
	void testTryLockWithNegativeWaitTimeDoesNotWait() throws Exception {
		RedisLockRegistry otherRegistry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		otherRegistry.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		Lock otherLock = otherRegistry.obtain("timedLock");
		otherLock.lock();
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		try {
			Lock lock = registry.obtain("timedLock");
			Future<Boolean> tryLock = executorService.submit(() -> lock.tryLock(-1, TimeUnit.MILLISECONDS));
			assertThat(tryLock.get(10, TimeUnit.SECONDS)).isFalse();
		}
		finally {
			executorService.shutdownNow();
			otherLock.unlock();
			otherRegistry.destroy();
			registry.destroy();
		}
	}

	@Test
	void testUnlockAfterLockStatusHasBeenExpired() throws InterruptedException {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey, 100);
		registry.setRedisLockType(testRedisLockType);
		Lock lock = registry.obtain("foo");
		lock.lock();
		Thread.sleep(200);

		assertThatThrownBy(lock::unlock).isInstanceOf(ConcurrentModificationException.class);
		registry.destroy();
	}

	@Test
	void testLockInterruptibly() throws Exception {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		for (int i = 0; i < 10; i++) {
			Lock lock = registry.obtain("foo");
			lock.lockInterruptibly();
			try {
				assertThat(getRedisLockRegistryLocks(registry)).hasSize(1);
			}
			finally {
				lock.unlock();
			}
		}
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
		registry.destroy();
	}

	@Test
	void testReentrantLock() {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		for (int i = 0; i < 10; i++) {
			Lock lock1 = registry.obtain("foo");
			lock1.lock();
			try {
				Lock lock2 = registry.obtain("foo");
				assertThat(lock2).isSameAs(lock1);
				lock2.lock();
				try {
					// just get the lock
				}
				finally {
					lock2.unlock();
				}
			}
			finally {
				lock1.unlock();
			}
		}
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
		registry.destroy();
	}

	@Test
	void testReentrantLockInterruptibly() throws Exception {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		for (int i = 0; i < 10; i++) {
			Lock lock1 = registry.obtain("foo");
			lock1.lockInterruptibly();
			try {
				Lock lock2 = registry.obtain("foo");
				assertThat(lock2).isSameAs(lock1);
				lock2.lockInterruptibly();
				try {
					// just get the lock
				}
				finally {
					lock2.unlock();
				}
			}
			finally {
				lock1.unlock();
			}
		}
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
		registry.destroy();
	}

	@Test
	void testTwoLocks() throws Exception {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		for (int i = 0; i < 10; i++) {
			Lock lock1 = registry.obtain("foo");
			lock1.lockInterruptibly();
			try {
				Lock lock2 = registry.obtain("bar");
				assertThat(lock2).isNotSameAs(lock1);
				lock2.lockInterruptibly();
				try {
					// just get the lock
				}
				finally {
					lock2.unlock();
				}
			}
			finally {
				lock1.unlock();
			}
		}
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
		registry.destroy();
	}

	@Test
	void testTwoThreadsSecondFailsToGetLock() throws Exception {
		final RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		final Lock lock1 = registry.obtain("foo");
		lock1.lockInterruptibly();
		final AtomicBoolean locked = new AtomicBoolean();
		final CountDownLatch latch = new CountDownLatch(1);
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		Future<Object> result = executorService.submit(() -> {
			Lock lock2 = registry.obtain("foo");
			locked.set(lock2.tryLock(200, TimeUnit.MILLISECONDS));
			latch.countDown();
			try {
				lock2.unlock();
			}
			catch (IllegalStateException ise) {
				return ise;
			}
			return null;
		});
		assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(locked.get()).isFalse();
		lock1.unlock();
		Object ise = result.get(10, TimeUnit.SECONDS);
		assertThat(ise).isInstanceOf(IllegalStateException.class);
		assertThat(((Exception) ise).getMessage()).contains("You do not own lock at");
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
		registry.destroy();
		executorService.shutdown();
	}

	@Test
	void testTwoThreads() throws Exception {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		Lock lock1 = registry.obtain("foo");
		AtomicBoolean locked = new AtomicBoolean();
		CountDownLatch latch1 = new CountDownLatch(1);
		CountDownLatch latch2 = new CountDownLatch(1);
		CountDownLatch latch3 = new CountDownLatch(1);
		lock1.lockInterruptibly();
		assertThat(getRedisLockRegistryLocks(registry)).hasSize(1);
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		executorService.execute(() -> {
			Lock lock2 = registry.obtain("foo");
			try {
				latch1.countDown();
				lock2.lockInterruptibly();
				assertThat(getRedisLockRegistryLocks(registry)).hasSize(1);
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
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
		registry.destroy();
		executorService.shutdown();
	}

	@Test
	void testTwoThreadsDifferentRegistries() throws Exception {
		RedisLockRegistry registry1 = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry1.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry2 = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry2.setRedisLockType(testRedisLockType);
		Lock lock1 = registry1.obtain("foo");
		AtomicBoolean locked = new AtomicBoolean();
		CountDownLatch latch1 = new CountDownLatch(1);
		CountDownLatch latch2 = new CountDownLatch(1);
		CountDownLatch latch3 = new CountDownLatch(1);
		lock1.lockInterruptibly();
		assertThat(getRedisLockRegistryLocks(registry1)).hasSize(1);
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		executorService.execute(() -> {
			Lock lock2 = registry2.obtain("foo");
			try {
				latch1.countDown();
				lock2.lockInterruptibly();
				assertThat(getRedisLockRegistryLocks(registry2)).hasSize(1);
				latch2.await(10, TimeUnit.SECONDS);
				locked.set(true);
			}
			catch (InterruptedException e1) {
				Thread.currentThread().interrupt();
				this.logger.error("Interrupted while locking: " + lock2, e1);
			}
			finally {
				try {
					lock2.unlock();
					latch3.countDown();
				}
				catch (IllegalStateException e2) {
					this.logger.error("Failed to unlock: " + lock2, e2);
				}
			}
		});
		assertThat(latch1.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(locked.get()).isFalse();
		lock1.unlock();
		latch2.countDown();
		assertThat(latch3.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(locked.get()).isTrue();
		registry1.expireUnusedOlderThan(-1000);
		registry2.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry1)).isEmpty();
		assertThat(getRedisLockRegistryLocks(registry2)).isEmpty();
		registry1.destroy();
		registry2.destroy();
		executorService.shutdown();
	}

	@Test
	void testTwoThreadsWrongOneUnlocks() throws Exception {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		Lock lock = registry.obtain("foo");
		lock.lockInterruptibly();
		AtomicBoolean locked = new AtomicBoolean();
		CountDownLatch latch = new CountDownLatch(1);
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		Future<Object> result = executorService.submit(() -> {
			try {
				lock.unlock();
			}
			catch (IllegalStateException ise) {
				latch.countDown();
				return ise;
			}
			return null;
		});
		assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(locked.get()).isFalse();
		lock.unlock();
		Object ise = result.get(10, TimeUnit.SECONDS);
		assertThat(ise).isInstanceOf(IllegalStateException.class);
		assertThat(((Exception) ise).getMessage()).contains("You do not own lock at");
		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
		registry.destroy();
		executorService.shutdown();
	}

	@Test
	void testExpireTwoRegistries() throws Exception {
		RedisLockRegistry registry1 = new RedisLockRegistry(redisConnectionFactory, this.registryKey, 100);
		registry1.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry2 = new RedisLockRegistry(redisConnectionFactory, this.registryKey, 100);
		registry2.setRedisLockType(testRedisLockType);
		Lock lock1 = registry1.obtain("foo");
		Lock lock2 = registry2.obtain("foo");
		assertThat(lock1.tryLock()).isTrue();
		assertThat(lock2.tryLock()).isFalse();
		waitForExpire("foo");
		assertThat(lock2.tryLock()).isTrue();
		assertThat(lock1.tryLock()).isFalse();
		registry1.destroy();
		registry2.destroy();
	}

	@Test
	void testExceptionOnExpire() throws Exception {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey, 1);
		registry.setRedisLockType(testRedisLockType);
		Lock lock1 = registry.obtain("foo");
		assertThat(lock1.tryLock()).isTrue();
		waitForExpire("foo");
		assertThatThrownBy(lock1::unlock)
				.isInstanceOf(ConcurrentModificationException.class)
				.hasMessageContaining("Lock was released in the store due to expiration.");
		registry.destroy();
	}

	@Test
	void testRenewalOnExpire() throws Exception {
		long expireAfter = 300L;
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey, expireAfter);
		registry.setRenewalTaskScheduler(new SimpleAsyncTaskScheduler());
		registry.setRedisLockType(testRedisLockType);
		Lock lock1 = registry.obtain("foo");
		assertThat(lock1.tryLock()).isTrue();
		Thread.sleep(expireAfter * 2);
		lock1.unlock();
		registry.destroy();
	}

	@Test
	void testReentrantLockKeepsOneRenewalTask() throws InterruptedException {
		List<ScheduledFuture<?>> renewalTasks = new ArrayList<>();
		ThreadPoolTaskScheduler renewalTaskScheduler = new ThreadPoolTaskScheduler() {

			@Override
			public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Duration delay) {
				ScheduledFuture<?> renewalTask = super.scheduleWithFixedDelay(task, delay);
				renewalTasks.add(renewalTask);
				return renewalTask;
			}

		};
		renewalTaskScheduler.initialize();
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRenewalTaskScheduler(renewalTaskScheduler);
		registry.setRedisLockType(testRedisLockType);
		Lock lock = registry.obtain("reentrant");
		lock.lock();
		assertThat(lock.tryLock(1, TimeUnit.SECONDS)).isTrue();
		assertThat(renewalTasks).hasSize(2);
		assertThat(renewalTasks.get(0).isCancelled()).isTrue();
		assertThat(renewalTasks.get(1).isCancelled()).isFalse();
		lock.unlock();
		lock.unlock();
		assertThat(renewalTasks).allMatch(Future::isCancelled);
		registry.destroy();
		renewalTaskScheduler.destroy();
	}

	@Test
	void renewalIsStoppedWhenUnlockFails() throws InterruptedException {
		AtomicBoolean redisAvailable = new AtomicBoolean(true);
		RedisConnectionFactory unstableConnectionFactory = mock(RedisConnectionFactory.class, invocation -> {
			if (!redisAvailable.get()) {
				throw new RedisConnectionFailureException("Redis is not available");
			}
			return delegatesTo(redisConnectionFactory).answer(invocation);
		});
		ThreadPoolTaskScheduler renewalTaskScheduler = new ThreadPoolTaskScheduler();
		renewalTaskScheduler.initialize();
		RedisLockRegistry registry = new RedisLockRegistry(unstableConnectionFactory, this.registryKey, 1000);
		registry.setRenewalTaskScheduler(renewalTaskScheduler);
		registry.setRedisLockType(testRedisLockType);
		RedisLockRegistry registryOfAnotherProcess = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registryOfAnotherProcess.setRedisLockType(testRedisLockType);

		Lock lock = registry.obtain("testLock");
		lock.lock();

		try {
			redisAvailable.set(false);
			assertThatExceptionOfType(RedisConnectionFailureException.class).isThrownBy(lock::unlock);
			redisAvailable.set(true);

			Lock lockOfAnotherProcess = registryOfAnotherProcess.obtain("testLock");
			// Without renewal the key expires, so the lock becomes available for other processes
			assertThat(lockOfAnotherProcess.tryLock(2, TimeUnit.SECONDS)).isTrue();
			lockOfAnotherProcess.unlock();
		}
		finally {
			registry.destroy();
			registryOfAnotherProcess.destroy();
			renewalTaskScheduler.destroy();
		}
	}

	@Test
	void testEquals() {
		RedisConnectionFactory connectionFactory = redisConnectionFactory;
		RedisLockRegistry registry1 = new RedisLockRegistry(connectionFactory, this.registryKey);
		registry1.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry2 = new RedisLockRegistry(connectionFactory, this.registryKey);
		registry2.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry3 = new RedisLockRegistry(connectionFactory, this.registryKey2);
		registry3.setRedisLockType(testRedisLockType);

		Lock lock1 = registry1.obtain("foo");
		Lock lock2 = registry1.obtain("foo");
		assertThat(lock2).isEqualTo(lock1);
		lock1.lock();
		lock2.lock();
		assertThat(lock2).isEqualTo(lock1);
		lock1.unlock();
		lock2.unlock();
		assertThat(lock2).isEqualTo(lock1);

		lock1 = registry1.obtain("foo");
		lock2 = registry2.obtain("foo");
		assertThat(lock2).isNotEqualTo(lock1);
		lock1.lock();
		assertThat(lock2.tryLock()).isFalse();
		lock1.unlock();

		lock1 = registry1.obtain("foo");
		lock2 = registry3.obtain("foo");
		assertThat(lock2).isNotEqualTo(lock1);
		lock1.lock();
		lock2.lock();
		lock1.unlock();
		lock2.unlock();
		registry1.destroy();
		registry2.destroy();
		registry3.destroy();
	}

	@Test
	void testThreadLocalListLeaks() {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey, 10000);
		registry.setRedisLockType(testRedisLockType);

		for (int i = 0; i < 10; i++) {
			registry.obtain("foo" + i);
		}
		assertThat(getRedisLockRegistryLocks(registry)).hasSize(10);

		for (int i = 0; i < 10; i++) {
			Lock lock = registry.obtain("foo" + i);
			lock.lock();
		}
		assertThat(getRedisLockRegistryLocks(registry)).hasSize(10);

		for (int i = 0; i < 10; i++) {
			Lock lock = registry.obtain("foo" + i);
			lock.unlock();
		}
		assertThat(getRedisLockRegistryLocks(registry)).hasSize(10);
		registry.destroy();
	}

	@Test
	void testExpireNotChanged() throws Exception {
		RedisConnectionFactory connectionFactory = redisConnectionFactory;
		final RedisLockRegistry registry = new RedisLockRegistry(connectionFactory, this.registryKey, 10000);
		registry.setRedisLockType(testRedisLockType);

		Lock lock = registry.obtain("foo");
		lock.lock();

		Long expire = getExpire(registry, "foo");

		ExecutorService executorService = Executors.newSingleThreadExecutor();
		Future<Object> result = executorService.submit(() -> {
			Lock lock2 = registry.obtain("foo");
			assertThat(lock2.tryLock()).isFalse();
			return null;
		});
		result.get();
		assertThat(getExpire(registry, "foo")).isEqualTo(expire);
		lock.unlock();
		registry.destroy();
		executorService.shutdown();
	}

	@Test
	void concurrentObtainCapacityTest() throws InterruptedException {
		final int KEY_CNT = 500;
		final int CAPACITY_CNT = 179;
		final int THREAD_CNT = 4;

		final CountDownLatch countDownLatch = new CountDownLatch(THREAD_CNT);
		final RedisConnectionFactory connectionFactory = redisConnectionFactory;
		final RedisLockRegistry registry = new RedisLockRegistry(connectionFactory, this.registryKey, 10000);
		registry.setCacheCapacity(CAPACITY_CNT);
		registry.setRedisLockType(testRedisLockType);

		final ExecutorService executorService = Executors.newFixedThreadPool(THREAD_CNT);

		for (int i = 0; i < KEY_CNT; i++) {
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
		assertThat(getRedisLockRegistryLocks(registry)).hasSize(CAPACITY_CNT);

		registry.expireUnusedOlderThan(-1000);
		assertThat(getRedisLockRegistryLocks(registry)).isEmpty();
		registry.destroy();
	}

	@Test
	void concurrentObtainRemoveOrderTest() throws InterruptedException {
		final int THREAD_CNT = 2;
		final int DUMMY_LOCK_CNT = 3;

		final int CAPACITY_CNT = THREAD_CNT;

		final CountDownLatch countDownLatch = new CountDownLatch(THREAD_CNT);
		final RedisConnectionFactory connectionFactory = redisConnectionFactory;
		final RedisLockRegistry registry = new RedisLockRegistry(connectionFactory, this.registryKey, 10000);
		registry.setCacheCapacity(CAPACITY_CNT);
		registry.setRedisLockType(testRedisLockType);

		final ExecutorService executorService = Executors.newFixedThreadPool(THREAD_CNT);
		final Queue<String> remainLockCheckQueue = new LinkedBlockingQueue<>();

		//Removed due to capcity limit
		for (int i = 0; i < DUMMY_LOCK_CNT; i++) {
			Lock obtainLock0 = registry.obtain("foo:" + i);
			obtainLock0.lock();
			obtainLock0.unlock();
		}

		for (int i = DUMMY_LOCK_CNT; i < THREAD_CNT + DUMMY_LOCK_CNT; i++) {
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

		assertThat(getRedisLockRegistryLocks(registry)).containsKeys(
				remainLockCheckQueue.toArray(new String[0]));
		registry.destroy();
	}

	@Test
	void concurrentObtainAccessRemoveOrderTest() throws InterruptedException {
		final int THREAD_CNT = 2;
		final int DUMMY_LOCK_CNT = 3;

		final int CAPACITY_CNT = THREAD_CNT + 1;
		final String REMAIN_DUMMY_LOCK_KEY = "foo:1";

		final CountDownLatch countDownLatch = new CountDownLatch(THREAD_CNT);
		final RedisConnectionFactory connectionFactory = redisConnectionFactory;
		final RedisLockRegistry registry = new RedisLockRegistry(connectionFactory, this.registryKey, 10000);
		registry.setCacheCapacity(CAPACITY_CNT);
		registry.setRedisLockType(testRedisLockType);

		final ExecutorService executorService = Executors.newFixedThreadPool(THREAD_CNT);
		final Queue<String> remainLockCheckQueue = new LinkedBlockingQueue<>();

		//Removed due to capcity limit
		for (int i = 0; i < DUMMY_LOCK_CNT; i++) {
			Lock obtainLock0 = registry.obtain("foo:" + i);
			obtainLock0.lock();
			obtainLock0.unlock();
		}

		Lock obtainLock0 = registry.obtain(REMAIN_DUMMY_LOCK_KEY);
		obtainLock0.lock();
		obtainLock0.unlock();
		remainLockCheckQueue.offer(REMAIN_DUMMY_LOCK_KEY);

		for (int i = DUMMY_LOCK_CNT; i < THREAD_CNT + DUMMY_LOCK_CNT; i++) {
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

		assertThat(getRedisLockRegistryLocks(registry)).containsKeys(
				remainLockCheckQueue.toArray(new String[0]));
		registry.destroy();
	}

	@Test
	void setCapacityTest() {
		final int CAPACITY_CNT = 4;
		final RedisConnectionFactory connectionFactory = redisConnectionFactory;
		final RedisLockRegistry registry = new RedisLockRegistry(connectionFactory, this.registryKey, 10000);
		registry.setCacheCapacity(CAPACITY_CNT);
		registry.setRedisLockType(testRedisLockType);

		registry.obtain("foo:1");
		registry.obtain("foo:2");
		registry.obtain("foo:3");

		//capacity 4->3
		registry.setCacheCapacity(CAPACITY_CNT - 1);

		registry.obtain("foo:4");

		assertThat(getRedisLockRegistryLocks(registry)).hasSize(3);
		assertThat(getRedisLockRegistryLocks(registry)).containsKeys("foo:2", "foo:3", "foo:4");

		//capacity 3->4
		registry.setCacheCapacity(CAPACITY_CNT);
		registry.obtain("foo:5");
		assertThat(getRedisLockRegistryLocks(registry)).hasSize(4);
		assertThat(getRedisLockRegistryLocks(registry)).containsKeys("foo:3", "foo:4", "foo:5");
		registry.destroy();
	}

	@Test
	void twoRedisLockRegistryTest() throws InterruptedException {
		RedisLockRegistry registry1 = new RedisLockRegistry(redisConnectionFactory, registryKey, 1000000L);
		registry1.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry2 = new RedisLockRegistry(redisConnectionFactory, registryKey, 1000000L);
		registry2.setRedisLockType(testRedisLockType);

		String lockKey = "test-1";

		Lock obtainLock_1 = registry1.obtain(lockKey);
		Lock obtainLock_2 = registry2.obtain(lockKey);

		CountDownLatch registry1Lock = new CountDownLatch(1);
		CountDownLatch endDownLatch = new CountDownLatch(2);

		CompletableFuture<Void> future1 = CompletableFuture.runAsync(() -> {
			try {
				obtainLock_1.lock();
				//				for (int i = 0; i < 10; i++) {
				//					Thread.sleep(1000);
				//				}
				registry1Lock.countDown();
				obtainLock_1.unlock();
				endDownLatch.countDown();
			}
			catch (Exception ignore) {
				ignore.printStackTrace();
			}
		});

		CompletableFuture<Void> future2 = CompletableFuture.runAsync(() -> {
			try {
				registry1Lock.await();
			}
			catch (InterruptedException ignore) {
			}
			obtainLock_2.lock();
			obtainLock_2.unlock();
			endDownLatch.countDown();
		});

		endDownLatch.await();

		assertThat(future1).isNotCompletedExceptionally();
		assertThat(future2).isNotCompletedExceptionally();
		registry1.destroy();
		registry2.destroy();
	}

	@Test
	void multiRedisLockRegistryTest() throws InterruptedException, ExecutionException {
		final String testKey = "testKey";
		final long expireAfter = 100000L;
		final int lockRegistryNum = 10;
		final ExecutorService executorService = Executors.newFixedThreadPool(lockRegistryNum * 2);
		final AtomicInteger atomicInteger = new AtomicInteger(0);
		final List<Callable<Boolean>> collect = IntStream.range(0, lockRegistryNum)
				.mapToObj((num) -> new RedisLockRegistry(
						redisConnectionFactory, registryKey, expireAfter))
				.map((registry) -> {
					registry.setRedisLockType(testRedisLockType);
					final Callable<Boolean> callable = () -> {
						Lock obtain = registry.obtain(testKey);
						obtain.lock();
						obtain.unlock();
						atomicInteger.incrementAndGet();
						return true;
					};
					return callable;
				})
				.collect(Collectors.toList());

		final int testCnt = 3;
		for (int i = 0; i < testCnt; i++) {
			List<Future<Boolean>> futures_1 = executorService.invokeAll(collect);
			for (Future<Boolean> fu : futures_1) {
				fu.get();
			}
		}

		assertThat(atomicInteger.get()).isEqualTo(testCnt * lockRegistryNum);
	}

	@Test
	void earlyWakeUpTest() throws InterruptedException {
		final int THREAD_CNT = 2;
		final String testKey = "testKey";

		final CountDownLatch tryLockReady = new CountDownLatch(THREAD_CNT);
		final CountDownLatch awaitTimeout = new CountDownLatch(THREAD_CNT);
		final RedisLockRegistry registry1 = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry1.setRedisLockType(testRedisLockType);
		final RedisLockRegistry registry2 = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry2.setRedisLockType(testRedisLockType);
		final RedisLockRegistry registry3 = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry3.setRedisLockType(testRedisLockType);

		final ExecutorService executorService = Executors.newFixedThreadPool(THREAD_CNT);

		Lock lock1 = registry1.obtain(testKey);
		Lock lock2 = registry2.obtain(testKey);
		Lock lock3 = registry3.obtain(testKey);
		AtomicInteger expectOne = new AtomicInteger();

		lock1.lock();
		executorService.submit(() -> {
			try {
				tryLockReady.countDown();
				boolean b = lock2.tryLock(10, TimeUnit.SECONDS);
				awaitTimeout.countDown();
				if (b) {
					expectOne.incrementAndGet();
				}
			}
			catch (InterruptedException ignore) {
			}
		});

		executorService.submit(() -> {
			try {
				tryLockReady.countDown();
				boolean b = lock3.tryLock(10, TimeUnit.SECONDS);
				awaitTimeout.countDown();
				if (b) {
					expectOne.incrementAndGet();
				}
			}
			catch (InterruptedException ignore) {
			}
		});

		assertThat(tryLockReady.await(10, TimeUnit.SECONDS)).isTrue();
		lock1.unlock();
		assertThat(awaitTimeout.await(1, TimeUnit.SECONDS)).isFalse();
		assertThat(expectOne.get()).isEqualTo(1);
		executorService.shutdown();
		registry1.destroy();
		registry2.destroy();
		registry3.destroy();
	}

	@Test
	void testTwoThreadsRemoveAndObtainSameLockSimultaneously() throws Exception {
		final int TEST_CNT = 200;
		final long EXPIRATION_TIME_MILLIS = 10000;
		final long LOCK_WAIT_TIME_MILLIS = 500;
		final String testKey = "testKey";

		final RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);

		for (int i = 0; i < TEST_CNT; i++) {
			final String lockKey = testKey + i;
			final CountDownLatch latch = new CountDownLatch(1);
			final AtomicReference<Lock> lock1 = new AtomicReference<>();
			final AtomicReference<Lock> lock2 = new AtomicReference<>();

			Thread thread1 = new Thread(() -> {
				try {
					latch.await();
					// remove lock
					registry.expireUnusedOlderThan(EXPIRATION_TIME_MILLIS);
					// obtain new lock and try to acquire
					lock1.set(obtainAndLock(registry, lockKey, LOCK_WAIT_TIME_MILLIS));
				}
				catch (InterruptedException ignore) {
				}
			});

			Thread thread2 = new Thread(() -> {
				try {
					latch.await();
					// remove lock
					registry.expireUnusedOlderThan(EXPIRATION_TIME_MILLIS);
					// obtain new lock and try to acquire
					lock2.set(obtainAndLock(registry, lockKey, LOCK_WAIT_TIME_MILLIS));
				}
				catch (InterruptedException ignore) {
				}
			});

			thread1.start();
			thread2.start();
			latch.countDown();
			thread1.join();
			thread2.join();

			// locks must be the same!
			assertThat(lock1.get()).isEqualTo(lock2.get());
		}

		registry.destroy();
	}

	/**
	 * Obtains a lock for the key and tries to acquire it, retrying with a fresh
	 * {@link Lock} whenever the previously obtained one has been concurrently evicted
	 * from the registry cache (as documented for an unused, not yet locked entry).
	 */
	private static Lock obtainAndLock(RedisLockRegistry registry, String lockKey, long lockWaitTimeMillis)
			throws InterruptedException {

		for (int attempt = 0; attempt < 100; attempt++) {
			try {
				Lock lock = registry.obtain(lockKey);
				lock.tryLock(lockWaitTimeMillis, TimeUnit.MILLISECONDS);
				lock.unlock();
				return lock;
			}
			catch (CannotAcquireLockException evicted) {
				// The obtained lock was evicted from the cache before it could be used; retry with a fresh one.
			}
		}
		throw new IllegalStateException("Could not obtain and lock '" + lockKey + "' after 100 attempts");
	}

	@Test
	void testLockRenew() {
		final RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		final Lock lock = registry.obtain("foo");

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
		final RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		registry.obtain("foo");

		assertThatExceptionOfType(IllegalStateException.class)
				.isThrownBy(() -> registry.renewLock("foo"));
	}

	@Test
	void testLockRenewWithCustomTtl() throws InterruptedException {
		final RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		final RedisLockRegistry registryOfAnotherProcess = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		registryOfAnotherProcess.setRedisLockType(testRedisLockType);
		final DistributedLock lock = registry.obtain("foo");
		final Lock lockOfAnotherProcess = registryOfAnotherProcess.obtain("foo");
		long ttl = 100;
		long sleepTimeLongerThanTtl = 110;
		assertThat(lock.tryLock(Duration.ofMillis(100), Duration.ofMillis(ttl))).isTrue();
		try {
			registry.renewLock("foo", Duration.ofSeconds(2));
			Thread.sleep(sleepTimeLongerThanTtl);
			assertThat(lockOfAnotherProcess.tryLock(100, TimeUnit.MILLISECONDS)).isFalse();
		}
		finally {
			lock.unlock();
		}
		registryOfAnotherProcess.destroy();
	}

	@Test
	void testInitialiseWithCustomExecutor() {
		RedisLockRegistry redisLockRegistry = new RedisLockRegistry(redisConnectionFactory, "registryKey");
		redisLockRegistry.setRedisLockType(testRedisLockType);
		assertThatNoException().isThrownBy(() -> redisLockRegistry.setExecutor(mock()));
	}

	@Test
	void testRenewFallbackWhenCasCadNotSupported() {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);

		Lock lock = registry.obtain("testLock");
		assertThat(lock.tryLock()).isTrue();

		try {
			BoundValueOperations<String, String> boundValueOps = mock();
			ReflectionTestUtils.setField(lock, "boundValueOps", boundValueOps);

			given(boundValueOps.set(any(), Mockito.<Consumer<SetSpec<String, String>>>any()))
					.willThrow(new RedisSystemException("CAS failed", new RuntimeException("ERR unknown command")));

			assertThat(TestUtils.<Boolean>getPropertyValue(registry, "supportsCasCadOperations")).isTrue();

			registry.renewLock("testLock");

			assertThat(TestUtils.<Boolean>getPropertyValue(registry, "supportsCasCadOperations")).isFalse();
		}
		finally {
			lock.unlock();
		}
	}

	@Test
	void testUnlockFallbackWhenCasCadNotSupported() {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);

		ReflectionTestUtils.setField(registry, "supportsCasCadOperations", false);

		Lock lock = registry.obtain("testLock");
		lock.lock();
		assertThatNoException().isThrownBy(lock::unlock);
	}

	@Test
	void testUnlockDoesNotDeleteOtherClientsLock() throws Exception {
		RedisLockRegistry registry1 = new RedisLockRegistry(redisConnectionFactory, this.registryKey, 100);
		registry1.setRedisLockType(testRedisLockType);
		RedisLockRegistry registry2 = new RedisLockRegistry(redisConnectionFactory, this.registryKey, 10000);
		registry2.setRedisLockType(testRedisLockType);

		Lock lock1 = registry1.obtain("testLock");
		lock1.lock();

		waitForExpire("testLock");

		Lock lock2 = registry2.obtain("testLock");
		assertThat(lock2.tryLock()).isTrue();
		try {
			assertThatThrownBy(lock1::unlock).isInstanceOf(ConcurrentModificationException.class);
		}
		finally {
			lock2.unlock();
			registry1.destroy();
			registry2.destroy();
		}
	}

	@Test
	void notUsedLockIsEvictedOnCacheLimit() throws InterruptedException {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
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
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		registry.setCacheCapacity(2);

		DistributedLock lock1 = registry.obtain("lock1");
		lock1.lock();
		try {
			DistributedLock lock2 = registry.obtain("lock2");
			lock2.lock();
			try {
				assertThatExceptionOfType(CannotAcquireLockException.class)
						.isThrownBy(() -> registry.obtain("lock3"))
						.withMessageStartingWith("There are already 2 unique Redis locks acquired in the application")
						.withMessageEndingWith("Cannot obtain more at the moment.");
			}
			finally {
				lock2.unlock();
			}
		}
		finally {
			lock1.unlock();
		}
		registry.destroy();
	}

	@Test
	void unusedLockIsStale() {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);
		registry.setRedisLockType(testRedisLockType);
		registry.setCacheCapacity(1);

		DistributedLock lock1 = registry.obtain("lock1");
		registry.obtain("lock2");

		assertThatExceptionOfType(CannotAcquireLockException.class)
				.isThrownBy(lock1::lock)
				.havingCause()
				.isInstanceOf(IllegalStateException.class)
				.withMessageStartingWith("The lock 'lock1' was evicted from the exhausted cache.");
		registry.destroy();
	}

	@Test
	void testUnlockWhenInterruptedBlocksUntilKeyRemoved() throws Exception {
		RedisLockRegistry registry = new RedisLockRegistry(redisConnectionFactory, this.registryKey);

		CountDownLatch removalStarted = new CountDownLatch(1);
		CountDownLatch allowRemovalToFinish = new CountDownLatch(1);

		// Create an executor to freeze the removal process
		registry.setExecutor(runnable -> new Thread(() -> {
			try {
				removalStarted.countDown();
				allowRemovalToFinish.await();
				runnable.run();
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}).start());

		Lock lock = registry.obtain("test");

		// Spawn worker thread with error logging
		Thread testThread = new Thread(() -> {
			lock.lock();
			try {
				Thread.currentThread().interrupt();
			}
			finally {
				lock.unlock();
			}
		});

		testThread.start();

		// Wait until the background thread reaches the frozen state
		boolean started = removalStarted.await(5, TimeUnit.SECONDS);
		assertThat(started).isTrue();

		// Verify thread state - it should still be blocked in unlock()
		assertThat(testThread.isAlive()).isTrue();

		// Since testThread is blocked in unlock(), it still holds the local lock
		Lock localUserLock = registry.obtain("test");
		assertThat(localUserLock.tryLock()).isFalse();

		// Allow executor thread to continue
		allowRemovalToFinish.countDown();

		testThread.join(1000);
		assertThat(testThread.isAlive()).isFalse();

		// Final check
		assertThat(localUserLock.tryLock()).isTrue();
		localUserLock.unlock();
	}

	private Long getExpire(RedisLockRegistry registry, String lockKey) {
		StringRedisTemplate template = createTemplate();
		String registryKey = TestUtils.getPropertyValue(registry, "registryKey");
		return template.getExpire(registryKey + ":" + lockKey);
	}

	private void waitForExpire(String key) throws Exception {
		StringRedisTemplate template = createTemplate();
		int n = 0;
		while (n++ < 100 && template.keys(this.registryKey + ":" + key).size() > 0) {
			Thread.sleep(100);
		}
		assertThat(n < 100).as(key + " key did not expire").isTrue();
	}

	private static Map<String, Lock> getRedisLockRegistryLocks(RedisLockRegistry registry) {
		return TestUtils.getPropertyValue(registry, "locks");
	}

}

/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.redis.util;

import java.util.concurrent.FutureTask;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import org.springframework.dao.CannotAcquireLockException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.integration.redis.util.RedisLockRegistry.RedisLockType;
import org.springframework.integration.support.locks.DistributedLock;
import org.springframework.integration.test.util.TestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Offline concurrency tests for the local Redis lock cache.
 *
 * @author Li Yifan
 * @author Seunghyeon An
 *
 * @since 7.0.8
 */
class RedisLockRegistryConcurrencyTests {

	@ParameterizedTest
	@EnumSource(RedisLockType.class)
	void cacheCheckWaitsForRegistryLock(RedisLockType lockType) throws Exception {
		RedisConnectionFactory connectionFactory = mock();
		RedisLockRegistry registry = new RedisLockRegistry(connectionFactory, "cacheCheck");
		registry.setRedisLockType(lockType);
		DistributedLock lock = registry.obtain("order");
		ReentrantLock registryLock = TestUtils.getPropertyValue(registry, "lock", ReentrantLock.class);
		IllegalStateException connectionFailure = new IllegalStateException("Redis connection unavailable");
		when(connectionFactory.getConnection()).thenAnswer(invocation -> {
			assertThat(registryLock.isHeldByCurrentThread()).isFalse();
			throw connectionFailure;
		});
		FutureTask<Boolean> acquisition = new FutureTask<>(lock::tryLock);
		Thread worker = new Thread(acquisition, "redis-cache-check");
		try {
			registryLock.lock();
			try {
				worker.start();
				await().until(() -> registryLock.hasQueuedThread(worker) || acquisition.isDone());
				assertThat(registryLock.hasQueuedThread(worker)).isTrue();
				verify(connectionFactory, never()).getConnection();
			}
			finally {
				registryLock.unlock();
				await().until(acquisition::isDone);
			}
			assertThatThrownBy(acquisition::get)
					.hasCauseInstanceOf(CannotAcquireLockException.class)
					.rootCause().isSameAs(connectionFailure);
		}
		finally {
			registry.destroy();
		}
	}

	@ParameterizedTest
	@EnumSource(RedisLockType.class)
	void evictedLockIsRejectedBeforeAccessingRedis(RedisLockType lockType) {
		RedisConnectionFactory connectionFactory = mock();
		RedisLockRegistry registry = new RedisLockRegistry(connectionFactory, "cacheEviction");
		registry.setRedisLockType(lockType);
		registry.setCacheCapacity(1);
		DistributedLock lock = registry.obtain("order");
		registry.obtain("shipment");
		try {
			assertThatThrownBy(lock::tryLock)
					.isInstanceOf(CannotAcquireLockException.class)
					.hasCauseInstanceOf(IllegalStateException.class)
					.rootCause().hasMessageStartingWith("The lock 'order' was evicted from the exhausted cache.");
			verify(connectionFactory, never()).getConnection();
			assertThat(TestUtils.getPropertyValue(registry, "lock", ReentrantLock.class).isLocked()).isFalse();
		}
		finally {
			registry.destroy();
		}
	}

	@ParameterizedTest
	@EnumSource(RedisLockType.class)
	void evictedLockIsRejectedAfterSameKeyIsReobtained(RedisLockType lockType) {
		RedisConnectionFactory connectionFactory = mock();
		RedisLockRegistry registry = new RedisLockRegistry(connectionFactory, "cacheEviction");
		registry.setRedisLockType(lockType);
		try {
			DistributedLock evictedLock = registry.obtain("order");
			registry.expireUnusedOlderThan(0);
			DistributedLock freshLock = registry.obtain("order");
			assertThat(freshLock).isNotSameAs(evictedLock);

			assertThatThrownBy(evictedLock::tryLock)
					.isInstanceOf(CannotAcquireLockException.class)
					.hasCauseInstanceOf(IllegalStateException.class)
					.rootCause().hasMessageStartingWith("The lock 'order' was evicted from the exhausted cache.");
			verify(connectionFactory, never()).getConnection();
			assertThat(TestUtils.getPropertyValue(registry, "lock", ReentrantLock.class).isLocked())
					.isFalse();
			assertThat(TestUtils.getPropertyValue(evictedLock, "localLock", ReentrantLock.class).isLocked())
					.isFalse();
		}
		finally {
			registry.destroy();
		}
	}

}

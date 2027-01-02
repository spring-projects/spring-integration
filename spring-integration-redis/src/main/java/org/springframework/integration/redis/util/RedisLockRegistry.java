/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.redis.util;

import java.io.Serial;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.BoundValueOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.Topic;
import org.springframework.integration.support.locks.DistributedLock;
import org.springframework.integration.support.locks.ExpirableLockRegistry;
import org.springframework.integration.support.locks.RenewableLockRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.util.Assert;
import org.springframework.util.ReflectionUtils;

/**
 * Implementation of {@link ExpirableLockRegistry} providing a distributed lock using Redis.
 * Locks are stored under the key {@code registryKey:lockKey}. Locks expire after
 * (default 60) seconds. Threads unlocking an
 * expired lock will get an {@link IllegalStateException}. This should be
 * considered as a critical error because it is possible the protected
 * resources were compromised.
 * <p>
 * Locks are reentrant.
 * <p>
 * <b>However, locks are scoped by the registry; a lock from a different registry with the
 * same key (even if the registry uses the same 'registryKey') is different
 * locks, and the second cannot be acquired by the same thread while the first is
 * locked.</b>
 * <p>
 * <b>Note: This is not intended for low-latency applications.</b> It is intended
 * for resource locking across multiple JVMs.
 * <p>
 * {@link Condition}s are not supported.
 * <p>
 * The lock instances are cached by their key for future reuse.
 * If all the locks in the cache are acquired,
 * the {@link #obtain(Object)} method throws {@link CannotAcquireLockException}.
 * Otherwise, the old, unused locks are evicted from the cache.
 * An attempt to lock such an orphaned {@link RedisLock} throws another {@link CannotAcquireLockException}
 * to avoid double locking from different threads on the same key.
 *
 * @author Gary Russell
 * @author Konstantin Yakimov
 * @author Artem Bilan
 * @author Vedran Pavic
 * @author Unseok Kim
 * @author Anton Gabov
 * @author Christian Tzolov
 * @author Eddie Cho
 * @author Myeonghyeon Lee
 * @author Roman Zabaluev
 * @author Alex Peelman
 * @author Youbin Wu
 * @author Michal Domagala
 * @author Severin Kistler
 * @author Yordan Tsintsov
 * @author Glenn Renfro
 * @author Jiwoo Lee
 * @author Yingzi Zhang
 * @author Li Yifan
 * @author Seunghyeon An
 * @author Peter Isberg
 * @author Aryan Mori
 *
 * @since 4.0
 *
 */
public final class RedisLockRegistry
		implements ExpirableLockRegistry<DistributedLock>, DisposableBean, RenewableLockRegistry<DistributedLock> {

	private static final Log LOGGER = LogFactory.getLog(RedisLockRegistry.class);

	private static final long DEFAULT_EXPIRE_AFTER = 60000L;

	private static final int DEFAULT_CAPACITY = 100_000;

	private static final int DEFAULT_IDLE = 100;

	private final Lock lock = new ReentrantLock();

	private Duration idleBetweenTries = Duration.ofMillis(DEFAULT_IDLE);

	private final Map<String, RedisLock> locks =
			new LinkedHashMap<>(16, 0.75F, true) {

				@Serial
				private static final long serialVersionUID = 7419938441348450459L;

				@Override
				protected boolean removeEldestEntry(Entry<String, RedisLock> eldest) {
					return size() > RedisLockRegistry.this.cacheCapacity
							&& !eldest.getValue().isAcquiredInThisProcess();
				}

			};

	private final String clientId = UUID.randomUUID().toString();

	private final String registryKey;

	private final String unLockChannelKey;

	private final StringRedisTemplate redisTemplate;

	private final Duration expireAfter;

	private int cacheCapacity = DEFAULT_CAPACITY;

	private RedisLockType redisLockType = RedisLockType.SPIN_LOCK;

	/**
	 * An {@link ExecutorService} to call {@link StringRedisTemplate#delete} in
	 * the separate thread when the current one is interrupted.
	 */
	@SuppressWarnings("NullAway.Init")
	private Executor executor =
			Executors.newCachedThreadPool(new CustomizableThreadFactory("redis-lock-registry-"));

	private @Nullable TaskScheduler renewalTaskScheduler;

	/**
	 * Flag to denote whether the {@link ExecutorService} was provided via the setter and
	 * thus should not be shutdown when {@link #destroy()} is called
	 */
	private boolean executorExplicitlySet;

	private volatile boolean isRunningRedisMessageListenerContainer = false;

	/**
	 * It is set via lazy initialization when it is a {@link RedisLockType#PUB_SUB_LOCK}.
	 */
	private volatile RedisPubSubLock.@Nullable RedisUnLockNotifyMessageListener unlockNotifyMessageListener;

	/**
	 * It is set via lazy initialization when it is a {@link RedisLockType#PUB_SUB_LOCK}.
	 */
	private volatile @Nullable RedisMessageListenerContainer redisMessageListenerContainer;

	/**
	 * Flag to denote whether the Redis server supports CAS/CAD operations.
	 */
	private volatile boolean supportsCasCadOperations = true;

	/**
	 * Create a lock registry with the default (60 second) lock expiration.
	 * @param connectionFactory The connection factory.
	 * @param registryKey The key prefix for locks.
	 */
	public RedisLockRegistry(RedisConnectionFactory connectionFactory, String registryKey) {
		this(connectionFactory, registryKey, DEFAULT_EXPIRE_AFTER);
	}

	/**
	 * Create a lock registry with the supplied lock expiration.
	 * @param connectionFactory The connection factory.
	 * @param registryKey The key prefix for locks.
	 * @param expireAfter The expiration in milliseconds.
	 */
	public RedisLockRegistry(RedisConnectionFactory connectionFactory, String registryKey, long expireAfter) {
		this(connectionFactory, registryKey, Duration.ofMillis(expireAfter));
	}

	/**
	 * Create a lock registry with the supplied lock expiration.
	 * @param connectionFactory The connection factory.
	 * @param registryKey The key prefix for locks.
	 * @param expireAfter The expiration in {@link Duration}.
	 * @since 7.0
	 */
	public RedisLockRegistry(RedisConnectionFactory connectionFactory, String registryKey, Duration expireAfter) {
		Assert.notNull(connectionFactory, "'connectionFactory' cannot be null");
		Assert.notNull(registryKey, "'registryKey' cannot be null");
		this.redisTemplate = new StringRedisTemplate(connectionFactory);
		this.registryKey = registryKey;
		this.expireAfter = expireAfter;
		this.unLockChannelKey = registryKey + "-channel";
	}

	private void setupUnlockMessageListener(RedisConnectionFactory connectionFactory) {
		Assert.isNull(RedisLockRegistry.this.redisMessageListenerContainer,
				"'redisMessageListenerContainer' must not have been re-initialized.");
		Assert.isNull(RedisLockRegistry.this.unlockNotifyMessageListener,
				"'unlockNotifyMessageListener' must not have been re-initialized.");
		RedisLockRegistry.this.redisMessageListenerContainer = new RedisMessageListenerContainer();
		RedisLockRegistry.this.unlockNotifyMessageListener = new RedisPubSubLock.RedisUnLockNotifyMessageListener();
		final Topic topic = new PatternTopic(this.unLockChannelKey + ":*");
		RedisMessageListenerContainer container = RedisLockRegistry.this.redisMessageListenerContainer;
		RedisPubSubLock.RedisUnLockNotifyMessageListener listener = RedisLockRegistry.this.unlockNotifyMessageListener;
		container.setConnectionFactory(connectionFactory);
		container.setTaskExecutor(this.executor);
		container.setSubscriptionExecutor(this.executor);
		container.addMessageListener(listener, topic);
	}

	/**
	 * Set the {@link Executor}, where is not provided then a default of
	 * cached thread pool Executor will be used.
	 * @param executor the executor service
	 * @since 5.0.5
	 */
	public void setExecutor(Executor executor) {
		this.executor = executor;
		this.executorExplicitlySet = true;
	}

	@Override
	public void setRenewalTaskScheduler(TaskScheduler renewalTaskScheduler) {
		Assert.notNull(renewalTaskScheduler, "'renewalTaskScheduler' must not be null");
		this.renewalTaskScheduler = renewalTaskScheduler;
	}

	/**
	 * Set the capacity of cached locks.
	 * If the number of currently cached locks exceeds the new capacity,
	 * this method tries to evict unused locks.
	 * @param cacheCapacity The capacity of cached lock, (default 100_000).
	 * @since 5.5.6
	 * @see #expireUnusedOlderThan(long)
	 */
	public void setCacheCapacity(int cacheCapacity) {
		Assert.isTrue(cacheCapacity > 0, "'cacheCapacity' must be greater than 0");
		if (this.locks.size() > cacheCapacity) {
			expireUnusedOlderThan(0);
		}
		this.cacheCapacity = cacheCapacity;
	}

	/**
	 * Specify a {@link Duration} to sleep between obtainLock attempts.
	 * Defaults to 100 milliseconds.
	 * @param idleBetweenTries the {@link Duration} to sleep between obtainLock attempts.
	 * @since 6.4.0
	 */
	public void setIdleBetweenTries(Duration idleBetweenTries) {
		Assert.notNull(idleBetweenTries, "'idleBetweenTries' must not be null");
		this.idleBetweenTries = idleBetweenTries;
	}

	/**
	 * Set {@link RedisLockType} mode to work in.
	 * By default, the {@link RedisLockType#SPIN_LOCK} is used - works in all the environment.
	 * The {@link RedisLockType#PUB_SUB_LOCK} is a preferred mode when not in Master/Replica connections -
	 * less network chatter.
	 * Set the type of unlockType, Select the lock method.
	 * @param redisLockType the {@link RedisLockType} to work in.
	 * @since 5.5.13
	 */
	public void setRedisLockType(RedisLockType redisLockType) {
		Assert.notNull(redisLockType, "'redisLockType' cannot be null");
		this.redisLockType = redisLockType;
	}

	@Override
	public DistributedLock obtain(Object lockKey) {
		Assert.isInstanceOf(String.class, lockKey);
		String path = (String) lockKey;
		this.lock.lock();
		try {
			RedisLock redisLock = this.locks.computeIfAbsent(path, getRedisLockConstructor(this.redisLockType));
			if (!redisLock.isAcquiredInThisProcess() && this.locks.size() > this.cacheCapacity) {
				Iterator<Entry<String, RedisLock>> iterator = this.locks.entrySet().iterator();
				while (this.locks.size() > this.cacheCapacity && iterator.hasNext()) {
					RedisLock lock = iterator.next().getValue();
					if (lock != redisLock && !lock.isAcquiredInThisProcess()) {
						iterator.remove();
					}
				}

				if (this.locks.size() > this.cacheCapacity) {
					this.locks.remove(path);
					throw new CannotAcquireLockException("There are already " +
							this.cacheCapacity + " unique Redis locks acquired in the application " +
							"from " + this + ". Cannot obtain more at the moment.");
				}
			}
			return redisLock;
		}
		finally {
			this.lock.unlock();
		}
	}

	@Override
	public void expireUnusedOlderThan(long age) {
		long now = System.currentTimeMillis();
		this.lock.lock();
		try {
			this.locks.entrySet()
					.removeIf(entry -> {
						RedisLock lock = entry.getValue();
						return now - lock.getLockedAt() >= age && !lock.isAcquiredInThisProcess();
					});
		}
		finally {
			this.lock.unlock();
		}
	}

	@Override
	public void destroy() {
		if (!this.executorExplicitlySet) {
			((ExecutorService) this.executor).shutdown();
		}
		if (this.redisMessageListenerContainer != null) {
			try {
				this.redisMessageListenerContainer.destroy();
				this.redisMessageListenerContainer = null;
				this.isRunningRedisMessageListenerContainer = false;
			}
			catch (Exception ex) {
				throw new IllegalStateException(ex);
			}
		}
	}

	@Override
	public void renewLock(Object lockKey) {
		this.renewLock(lockKey, RedisLockRegistry.this.expireAfter);
	}

	@Override
	public void renewLock(Object lockKey, Duration ttl) {
		String path = (String) lockKey;
		RedisLock redisLock;
		this.lock.lock();
		try {
			redisLock = this.locks.computeIfAbsent(path, getRedisLockConstructor(this.redisLockType));
		}
		finally {
			this.lock.unlock();
		}
		if (redisLock == null) {
			throw new IllegalStateException("Could not renew mutex at " + path);
		}

		if (!redisLock.renew(ttl.toMillis())) {
			throw new IllegalStateException("Could not renew mutex at " + path);
		}
	}

	@Override
	public String toString() {
		return "RedisLockRegistry{" +
				"registryKey=" + this.registryKey +
				'}';
	}

	/**
	 * The mode in which this registry is going to work with locks.
	 */
	public enum RedisLockType {

		/**
		 * The lock is acquired by periodically(idleBetweenTries property) checking whether the lock can be acquired.
		 */
		SPIN_LOCK,

		/**
		 * The lock is acquired by redis pub-sub subscription.
		 */
		PUB_SUB_LOCK
	}

	private Function<String, RedisLock> getRedisLockConstructor(RedisLockType redisLockType) {
		return switch (redisLockType) {
			case SPIN_LOCK -> RedisSpinLock::new;
			case PUB_SUB_LOCK -> RedisPubSubLock::new;
		};
	}

	private static boolean isCasCadNotSupportedError(Exception ex) {
		Throwable cause = ex.getCause();
		return cause != null
				&& cause.getMessage() != null
				&& (cause.getMessage().contains("ERR syntax error") || cause.getMessage().contains("ERR unknown command"));
	}

	private abstract class RedisLock implements DistributedLock {

		private static final String OBTAIN_LOCK_SCRIPT = """
				local lockClientId = redis.call('GET', KEYS[1])
				if lockClientId == ARGV[1] then
					redis.call('PEXPIRE', KEYS[1], ARGV[2])
					return true
				elseif not lockClientId then
					redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
					return true
				end
				return false
				""";

		private static final String RENEW_SCRIPT = """
				if (redis.call('GET', KEYS[1]) == ARGV[1]) then
					redis.call('PEXPIRE', KEYS[1], ARGV[2])
					return true
				end
				return false
				""";

		protected static final RedisScript<Boolean> OBTAIN_LOCK_REDIS_SCRIPT =
				new DefaultRedisScript<>(OBTAIN_LOCK_SCRIPT, Boolean.class);

		public static final RedisScript<Boolean> RENEW_REDIS_SCRIPT =
				new DefaultRedisScript<>(RENEW_SCRIPT, Boolean.class);

		private final String key;

		protected final String lockKey;

		protected final BoundValueOperations<String, String> boundValueOps;

		private final ReentrantLock localLock = new ReentrantLock();

		private volatile long lockedAt = System.currentTimeMillis();

		private volatile @Nullable ScheduledFuture<?> renewFuture;

		private RedisLock(String path) {
			this.key = path;
			this.lockKey = constructLockKey(path);
			this.boundValueOps = RedisLockRegistry.this.redisTemplate.boundValueOps(this.lockKey);
		}

		private String constructLockKey(String path) {
			return RedisLockRegistry.this.registryKey + ':' + path;
		}

		public long getLockedAt() {
			return this.lockedAt;
		}

		/**
		 * Attempt to acquire a lock in redis.
		 * @param time the maximum time(milliseconds) to wait for the lock, -1 infinity
		 * @param expireAfter the time-to-live(milliseconds) for the lock status data
		 * @return true if the lock was acquired and false if the waiting time elapsed before the lock was acquired
		 * @throws InterruptedException –
		 * if the current thread is interrupted while acquiring the lock (and interruption of lock acquisition is supported)
		 */
		protected abstract boolean tryRedisLockInner(long time, long expireAfter)
				throws ExecutionException, InterruptedException;

		/**
		 * Unlock the lock. Uses delete method for Redis 8.4 and higher or unlink for earlier versions.
		 */
		protected abstract boolean removeLockKeyInnerUnlink();

		@Override
		public final void lock() {
			this.lock(RedisLockRegistry.this.expireAfter);
		}

		@Override
		public void lock(Duration ttl) {
			this.localLock.lock();
			boolean interrupted = false;
			try {
				while (true) {
					try {
						if (tryRedisLock(-1L, ttl.toMillis())) {
							return;
						}
					}
					catch (InterruptedException e) {
						/*
						 * This method must be uninterruptible so catch and ignore
						 * interrupts and only break out of the while loop when
						 * we get the lock.
						 */
						interrupted = true;
					}
					catch (Exception e) {
						this.localLock.unlock();
						rethrowAsLockException(e);
					}
				}
			}
			finally {
				if (interrupted) {
					Thread.currentThread().interrupt();
				}
			}
		}

		private void rethrowAsLockException(Exception e) {
			throw new CannotAcquireLockException("Failed to lock mutex at " + this.lockKey, e);
		}

		@Override
		public final void lockInterruptibly() throws InterruptedException {
			this.localLock.lockInterruptibly();
			while (true) {
				try {
					if (tryRedisLock(-1L, RedisLockRegistry.this.expireAfter.toMillis())) {
						return;
					}
				}
				catch (InterruptedException ie) {
					this.localLock.unlock();
					Thread.currentThread().interrupt();
					throw ie;
				}
				catch (Exception e) {
					this.localLock.unlock();
					rethrowAsLockException(e);
				}
			}
		}

		@Override
		public final boolean tryLock() {
			try {
				return tryLock(0, TimeUnit.MILLISECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}

		@Override
		public final boolean tryLock(long time, TimeUnit unit) throws InterruptedException {
			return this.tryLock(Duration.of(time, unit.toChronoUnit()), RedisLockRegistry.this.expireAfter);
		}

		@Override
		public boolean tryLock(Duration waitTime, Duration ttl) throws InterruptedException {
			long start = System.currentTimeMillis();
			if (!this.localLock.tryLock(waitTime.toMillis(), TimeUnit.MILLISECONDS)) {
				return false;
			}
			try {
				// The wait for the local lock counts toward the wait time, and a time of -1 would mean waiting forever
				long remainingTime = Math.max(0, waitTime.toMillis() - (System.currentTimeMillis() - start));
				boolean acquired = tryRedisLock(remainingTime, ttl.toMillis());
				if (!acquired) {
					this.localLock.unlock();
				}
				return acquired;
			}
			catch (InterruptedException e) {
				this.localLock.unlock();
				Thread.currentThread().interrupt();
				throw e;
			}
			catch (Exception e) {
				this.localLock.unlock();
				rethrowAsLockException(e);
			}
			return false;
		}

		private boolean tryRedisLock(long time, long expireAfter) throws ExecutionException, InterruptedException {
			RedisLockRegistry.this.lock.lock();
			try {
				if (RedisLockRegistry.this.locks.get(this.key) != this) {
					throw new IllegalStateException("The lock '" + this.key + "' was evicted from the exhausted cache. " +
							"Obtain a fresh one from " + RedisLockRegistry.this);
				}
			}
			finally {
				RedisLockRegistry.this.lock.unlock();
			}
			final boolean acquired = tryRedisLockInner(time, expireAfter);
			if (acquired) {
				if (LOGGER.isDebugEnabled()) {
					LOGGER.debug("Acquired lock; " + this);
				}
				this.lockedAt = System.currentTimeMillis();
				if (RedisLockRegistry.this.renewalTaskScheduler != null) {
					ScheduledFuture<?> outerRenewFuture = this.renewFuture;
					if (outerRenewFuture != null) {
						// A reentrant acquisition replaces the renewal task of the outer one.
						// Don't interrupt a renewal in progress: the task starts right away when scheduled.
						outerRenewFuture.cancel(false);
					}
					Duration delay = Duration.ofMillis(expireAfter / 3);
					this.renewFuture =
							RedisLockRegistry.this.renewalTaskScheduler.scheduleWithFixedDelay(() ->
									this.renew(expireAfter), delay);
				}
			}
			return acquired;
		}

		protected final Boolean obtainLock(long expireAfter) {
			return RedisLockRegistry.this.redisTemplate
					.execute(OBTAIN_LOCK_REDIS_SCRIPT, Collections.singletonList(this.lockKey),
							RedisLockRegistry.this.clientId,
							String.valueOf(expireAfter));
		}

		@Override
		public final void unlock() {
			if (!this.localLock.isHeldByCurrentThread()) {
				throw new IllegalStateException("You do not own lock at " + this.lockKey);
			}
			if (this.localLock.getHoldCount() > 1) {
				this.localLock.unlock();
				return;
			}
			try {
				CountDownLatch latch = new CountDownLatch(1);
				AtomicReference<RuntimeException> exceptionHolder = new AtomicReference<>();
				RedisLockRegistry.this.executor.execute(() -> {
					try {
						removeLockKey();
					}
					catch (RuntimeException ex) {
						exceptionHolder.set(ex);
					}
					finally {
						latch.countDown();
					}
				});

				boolean interrupted = false;
				try {
					while (true) {
						try {
							latch.await();
							break;
						}
						catch (InterruptedException e) {
							interrupted = true;
						}
					}
				}
				finally {
					if (interrupted) {
						Thread.currentThread().interrupt();
					}
				}

				if (exceptionHolder.get() != null) {
					throw exceptionHolder.get();
				}
			}
			catch (Exception e) {
				ReflectionUtils.rethrowRuntimeException(e);
			}
			finally {
				// Stop the renewal even if the key could not be removed: otherwise it is never going to expire.
				// Must be done before releasing the local lock to not cancel the renewal of the next owner.
				stopRenew();
				this.localLock.unlock();
			}
		}

		private void removeLockKey() {
			if (!removeLockKeyInnerUnlink()) {
				throw new ConcurrentModificationException("Lock was released in the store due to expiration. " +
						"The integrity of data protected by this lock may have been compromised.");
			}
		}

		protected final boolean renew(long expireAfter) {
			Boolean res;

			if (RedisLockRegistry.this.supportsCasCadOperations) {
				try {
					res = this.boundValueOps.set(
							RedisLockRegistry.this.clientId,
							spec -> spec.ifEquals()
									.value(RedisLockRegistry.this.clientId)
									.expire(Duration.ofMillis(expireAfter)));
				}
				catch (RedisSystemException | InvalidDataAccessApiUsageException ex) {
					if (isCasCadNotSupportedError(ex)) {
						LOGGER.info("CAS/CAD for value operations not supported, falling back to Lua script", ex);
						RedisLockRegistry.this.supportsCasCadOperations = false;
						res = executeRenewRedisScript(expireAfter);
					}
					else {
						throw ex;
					}
				}
			}
			else {
				res = executeRenewRedisScript(expireAfter);
			}

			boolean result = Boolean.TRUE.equals(res);

			if (!result) {
				stopRenew();
			}

			return result;
		}

		private Boolean executeRenewRedisScript(long expireAfter) {
			return RedisLockRegistry.this.redisTemplate.execute(
					RENEW_REDIS_SCRIPT, Collections.singletonList(this.lockKey),
					RedisLockRegistry.this.clientId, String.valueOf(expireAfter));
		}

		protected final void stopRenew() {
			ScheduledFuture<?> renewFutureToCancel = this.renewFuture;
			if (renewFutureToCancel != null) {
				renewFutureToCancel.cancel(true);
				this.renewFuture = null;
			}
		}

		@Override
		public final Condition newCondition() {
			throw new UnsupportedOperationException("Conditions are not supported");
		}

		public final boolean isAcquiredInThisProcess() {
			return this.localLock.isLocked();
		}

		@Override
		public String toString() {

			SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd@HH:mm:ss.SSS");
			return "RedisLock [lockKey=" + this.lockKey
					+ ",lockedAt=" + dateFormat.format(new Date(this.lockedAt))
					+ ", clientId=" + RedisLockRegistry.this
					+ "]";
		}

		@Override
		public int hashCode() {
			final int prime = 31;
			int result = 1;
			result = prime * result + getOuterType().hashCode();
			result = prime * result + this.lockKey.hashCode();
			result = prime * result + Long.hashCode(this.lockedAt);
			result = prime * result + RedisLockRegistry.this.clientId.hashCode();
			return result;
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) {
				return true;
			}
			if (getClass() != obj.getClass()) {
				return false;
			}
			RedisLock other = (RedisLock) obj;
			if (!getOuterType().equals(other.getOuterType())) {
				return false;
			}
			if (!this.lockKey.equals(other.lockKey)) {
				return false;
			}
			return this.lockedAt == other.lockedAt;
		}

		private RedisLockRegistry getOuterType() {
			return RedisLockRegistry.this;
		}

	}

	private final class RedisPubSubLock extends RedisLock {

		private static final String UNLINK_UNLOCK_SCRIPT = """
				local lockClientId = redis.call('GET', KEYS[1])
				if (lockClientId == ARGV[1] and redis.call('UNLINK', KEYS[1]) == 1) then
					redis.call('PUBLISH', ARGV[2], KEYS[1])
					return true
				end
				return false
				""";

		private static final RedisScript<Boolean>
				UNLINK_UNLOCK_REDIS_SCRIPT = new DefaultRedisScript<>(UNLINK_UNLOCK_SCRIPT, Boolean.class);

		private RedisPubSubLock(String path) {
			super(path);
		}

		@Override
		protected boolean tryRedisLockInner(long time, long expireAfter)
				throws ExecutionException, InterruptedException {
			return subscribeLock(time, expireAfter);
		}

		@Override
		protected boolean removeLockKeyInnerUnlink() {
			final String unLockChannelKey = RedisLockRegistry.this.unLockChannelKey + ":" + this.lockKey;
			return Boolean.TRUE.equals(RedisLockRegistry.this.redisTemplate.execute(
					UNLINK_UNLOCK_REDIS_SCRIPT, List.of(this.lockKey),
					RedisLockRegistry.this.clientId, unLockChannelKey));
		}

		private boolean subscribeLock(long time, long expireAfter) throws ExecutionException, InterruptedException {
			final long expiredTime = System.currentTimeMillis() + time;
			if (obtainLock(expireAfter)) {
				return true;
			}

			if (!(RedisLockRegistry.this.isRunningRedisMessageListenerContainer
					&& RedisLockRegistry.this.redisMessageListenerContainer != null
					&& RedisLockRegistry.this.redisMessageListenerContainer.isRunning())) {

				runRedisMessageListenerContainer();
			}
			while (time == -1 || expiredTime >= System.currentTimeMillis()) {
				try {
					Assert.state(RedisLockRegistry.this.unlockNotifyMessageListener != null,
							"'unlockNotifyMessageListener' must be initialized");
					Future<String> future = RedisLockRegistry.this.unlockNotifyMessageListener.subscribeLock(this.lockKey);
					//DCL
					if (obtainLock(expireAfter)) {
						return true;
					}
					try {
						//if short expireAfter key expire for ttl, no received unlock msg
						long waitTime = time >= 0
								? Math.max(0, expiredTime - System.currentTimeMillis())
								: RedisLockRegistry.this.expireAfter.toMillis();
						future.get(waitTime, TimeUnit.MILLISECONDS);
					}
					catch (TimeoutException ignore) {
					}
					if (obtainLock(expireAfter)) {
						return true;
					}
				}
				finally {
					if (RedisLockRegistry.this.unlockNotifyMessageListener != null) {
						RedisLockRegistry.this.unlockNotifyMessageListener.unSubscribeLock(this.lockKey);
					}
				}
			}
			return false;
		}

		private void runRedisMessageListenerContainer() {
			RedisLockRegistry.this.lock.lock();
			try {
				if (!(RedisLockRegistry.this.isRunningRedisMessageListenerContainer
						&& RedisLockRegistry.this.redisMessageListenerContainer != null
						&& RedisLockRegistry.this.redisMessageListenerContainer.isRunning())) {

					if (RedisLockRegistry.this.redisMessageListenerContainer == null) {
						RedisConnectionFactory connectionFactory = RedisLockRegistry.this.redisTemplate.getConnectionFactory();
						Assert.notNull(connectionFactory, "ConnectionFactory must not be null");
						setupUnlockMessageListener(connectionFactory);
						RedisMessageListenerContainer container = RedisLockRegistry.this.redisMessageListenerContainer;
						Assert.notNull(container, "RedisMessageListenerContainer must not be null after setup");
						container.afterPropertiesSet();
					}

					RedisMessageListenerContainer container = RedisLockRegistry.this.redisMessageListenerContainer;
					Assert.notNull(container, "RedisMessageListenerContainer must not be null");
					container.start();
					RedisLockRegistry.this.isRunningRedisMessageListenerContainer = true;
				}
			}
			finally {
				RedisLockRegistry.this.lock.unlock();
			}
		}

		private static final class RedisUnLockNotifyMessageListener implements MessageListener {

			private final Map<String, CompletableFuture<String>> notifyMap = new ConcurrentHashMap<>();

			@Override
			public void onMessage(Message message, byte @Nullable [] pattern) {
				final String lockKey = new String(message.getBody());
				unlockNotify(lockKey);
			}

			public Future<String> subscribeLock(String lockKey) {
				return this.notifyMap.computeIfAbsent(lockKey, key -> new CompletableFuture<>());
			}

			public void unSubscribeLock(String localLock) {
				this.notifyMap.remove(localLock);
			}

			private void unlockNotify(String lockKey) {
				this.notifyMap.computeIfPresent(lockKey, (key, lockFuture) -> {
					lockFuture.complete(key);
					return lockFuture;
				});
			}

		}

	}

	private final class RedisSpinLock extends RedisLock {

		private static final String UNLINK_UNLOCK_SCRIPT = """
				local lockClientId = redis.call('GET', KEYS[1])
				if lockClientId == ARGV[1] then
					redis.call('UNLINK', KEYS[1])
					return true
				end
				return false
				""";

		private static final RedisScript<Boolean>
				UNLINK_UNLOCK_REDIS_SCRIPT = new DefaultRedisScript<>(UNLINK_UNLOCK_SCRIPT, Boolean.class);

		private RedisSpinLock(String path) {
			super(path);
		}

		@Override
		protected boolean tryRedisLockInner(long time, long expireAfter) throws InterruptedException {
			long now = System.currentTimeMillis();
			if (time == -1L) {
				while (!obtainLock(expireAfter)) {
					Thread.sleep(RedisLockRegistry.this.idleBetweenTries.toMillis()); //NOSONAR
				}
				return true;
			}
			else {
				long expire = now + TimeUnit.MILLISECONDS.convert(time, TimeUnit.MILLISECONDS);
				boolean acquired;
				while (!(acquired = obtainLock(expireAfter)) && System.currentTimeMillis() < expire) { //NOSONAR
					Thread.sleep(RedisLockRegistry.this.idleBetweenTries.toMillis()); //NOSONAR
				}
				return acquired;
			}
		}

		@Override
		protected boolean removeLockKeyInnerUnlink() {
			if (RedisLockRegistry.this.supportsCasCadOperations) {
				try {
					return RedisLockRegistry.this.redisTemplate.delete(this.lockKey,
							it -> it.ifEquals().value(RedisLockRegistry.this.clientId));
				}
				catch (RedisSystemException | InvalidDataAccessApiUsageException ex) {
					if (isCasCadNotSupportedError(ex)) {
						LOGGER.info("CAS/CAD for value operations not supported, falling back to Lua script", ex);
						RedisLockRegistry.this.supportsCasCadOperations = false;
						return executeUnlinkUnlockRedisScript();
					}
					else {
						throw ex;
					}
				}
			}
			else {
				return executeUnlinkUnlockRedisScript();
			}
		}

		private Boolean executeUnlinkUnlockRedisScript() {
			return Boolean.TRUE.equals(RedisLockRegistry.this.redisTemplate.execute(
					UNLINK_UNLOCK_REDIS_SCRIPT, Collections.singletonList(this.lockKey),
					RedisLockRegistry.this.clientId));
		}

	}

}

/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.redis.store;

import java.util.Collection;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.factory.BeanClassLoaderAware;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.BoundValueOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.integration.redis.support.AllowListJdkSerializationRedisSerializer;
import org.springframework.integration.store.AbstractKeyValueMessageStore;
import org.springframework.integration.support.converter.AllowListDeserializingConverter;
import org.springframework.util.Assert;

/**
 * Redis implementation of the key/value style
 * {@link org.springframework.integration.store.MessageStore} and
 * {@link org.springframework.integration.store.MessageGroupStore}
 *
 * @author Oleg Zhurakousky
 * @author Gary Russell
 * @author Artem Bilan
 * @author Michal Domagala
 * @author Yordan Tsintsov
 * @author Ievgen Bondarenko
 *
 * @since 2.1
 */
public class RedisMessageStore extends AbstractKeyValueMessageStore implements BeanClassLoaderAware {

	private static final String ID_MUST_NOT_BE_NULL = "'id' must not be null";

	private final RedisTemplate<Object, Object> redisTemplate;

	private AllowListJdkSerializationRedisSerializer defaultValueSerializer =
			defaultValueSerializer(null, AllowListDeserializingConverter.DEFAULT_ALLOWED_PATTERNS);

	private boolean valueSerializerSet;

	private volatile boolean supportsGetDel = true;

	private volatile boolean useUnlink = false;

	/**
	 * Construct {@link RedisMessageStore} based on the provided
	 * {@link RedisConnectionFactory} and default empty prefix.
	 * @param connectionFactory the RedisConnectionFactory to use
	 */
	public RedisMessageStore(RedisConnectionFactory connectionFactory) {
		this(connectionFactory, "");
	}

	/**
	 * Construct {@link RedisMessageStore} based on the provided
	 * {@link RedisConnectionFactory} and prefix.
	 * @param connectionFactory the RedisConnectionFactory to use
	 * @param prefix the key prefix to use, allowing the same broker to be used for
	 * multiple stores.
	 * @since 4.3.12
	 * @see AbstractKeyValueMessageStore#AbstractKeyValueMessageStore(String)
	 */
	public RedisMessageStore(RedisConnectionFactory connectionFactory, String prefix) {
		super(prefix);
		this.redisTemplate = new RedisTemplate<>();
		this.redisTemplate.setConnectionFactory(connectionFactory);
		this.redisTemplate.setKeySerializer(new StringRedisSerializer());
		this.redisTemplate.setValueSerializer(this.defaultValueSerializer);
		this.redisTemplate.afterPropertiesSet();
	}

	@Override
	public void setBeanClassLoader(ClassLoader classLoader) {
		if (!this.valueSerializerSet) {
			this.defaultValueSerializer =
					defaultValueSerializer(classLoader, this.defaultValueSerializer.getAllowedPatterns());
			this.redisTemplate.setValueSerializer(this.defaultValueSerializer);
		}
	}

	public void setValueSerializer(RedisSerializer<?> valueSerializer) {
		Assert.notNull(valueSerializer, "'valueSerializer' must not be null");
		this.redisTemplate.setValueSerializer(valueSerializer);
		this.valueSerializerSet = true;
	}

	/**
	 * Set patterns for packages/classes that are allowed to be deserialized by the default
	 * {@link AllowListJdkSerializationRedisSerializer}, replacing all the existing ones, including the
	 * {@link AllowListDeserializingConverter#DEFAULT_ALLOWED_PATTERNS}.
	 * Use {@link #addAllowedPatterns(String...)} to keep the defaults.
	 * Ignored if a custom {@link #setValueSerializer(RedisSerializer)} is provided.
	 * @param patterns the patterns.
	 * @since 7.2.2
	 */
	public void setAllowedPatterns(String... patterns) {
		this.defaultValueSerializer.setAllowedPatterns(patterns);
	}

	/**
	 * Add patterns for packages/classes that are allowed to be deserialized by the default
	 * {@link AllowListJdkSerializationRedisSerializer}, in addition to the existing ones (by default the
	 * {@link AllowListDeserializingConverter#DEFAULT_ALLOWED_PATTERNS}).
	 * A class can be fully qualified, or a wildcard '*' is allowed at the beginning or end of the
	 * class name. Examples: {@code com.example.*}, {@code *.MyClass}.
	 * Ignored if a custom {@link #setValueSerializer(RedisSerializer)} is provided.
	 * @param patterns the patterns.
	 * @since 7.2.2
	 */
	public void addAllowedPatterns(String... patterns) {
		this.defaultValueSerializer.addAllowedPatterns(patterns);
	}

	/**
	 * Configure the deletion strategy used when removing messages from the store.
	 * <p>By default ({@code false}), the store uses the Redis {@code GETDEL} command (since Redis 6.2).
	 * <p>When set to {@code true}, the store uses {@code GET} + {@code UNLINK}.
	 * <p>Consider enabling this option when:
	 * <ul>
	 *     <li>Stored messages are large, and blocking deletes cause noticeable Redis latency</li>
	 *     <li>Atomicity between get and delete is not required for your use case</li>
	 * </ul>
	 * <p>Note: For small values, Redis may perform synchronous deletion even with
	 * {@code UNLINK}, so the benefit is primarily for larger payloads.
	 * @param useUnlink param to set deletion strategy.
	 * @since 7.1
	 * @see <a href="https://redis.io/commands/getdel/">GETDEL command</a>
	 * @see <a href="https://redis.io/commands/unlink/">UNLINK command</a>
	 */
	public void setUseUnlink(boolean useUnlink) {
		this.useUnlink = useUnlink;
	}

	@Override
	protected @Nullable Object doRetrieve(Object id) {
		Assert.notNull(id, ID_MUST_NOT_BE_NULL);
		BoundValueOperations<Object, Object> ops = this.redisTemplate.boundValueOps(id);
		return ops.get();
	}

	@Override
	protected void doStore(Object id, Object objectToStore) {
		Assert.notNull(id, ID_MUST_NOT_BE_NULL);
		Assert.notNull(objectToStore, "'objectToStore' must not be null");
		BoundValueOperations<Object, Object> ops = this.redisTemplate.boundValueOps(id);
		try {
			ops.set(objectToStore);
		}
		catch (SerializationException e) {
			rethrowAsIllegalArgumentException(e);

		}
	}

	@Override
	protected void doStoreIfAbsent(Object id, Object objectToStore) {
		Assert.notNull(id, ID_MUST_NOT_BE_NULL);
		Assert.notNull(objectToStore, "'objectToStore' must not be null");
		BoundValueOperations<Object, Object> ops = this.redisTemplate.boundValueOps(id);
		try {
			Boolean present = ops.setIfAbsent(objectToStore);
			if (present != null && logger.isDebugEnabled()) {
				logger.debug("The message: [" + present + "] is already present in the store. " +
						"The [" + objectToStore + "] is ignored.");
			}
		}
		catch (SerializationException e) {
			rethrowAsIllegalArgumentException(e);
		}
	}

	@Override
	protected @Nullable Object doRemove(Object id) {
		Assert.notNull(id, ID_MUST_NOT_BE_NULL);
		if (this.supportsGetDel && !this.useUnlink) {
			try {
				return this.redisTemplate.boundValueOps(id).getAndDelete();
			}
			catch (RedisSystemException | InvalidDataAccessApiUsageException ex) {
				if (isGetDelNotSupportedError(ex)) {
					logger.debug("GETDEL not supported, falling back to GET + UNLINK", ex);
					this.supportsGetDel = false;
				}
				else {
					throw ex;
				}
			}
		}
		return doRetrieveAndUnlink(id);
	}

	private @Nullable Object doRetrieveAndUnlink(Object id) {
		Object removedObject = doRetrieve(id);
		if (removedObject != null) {
			this.redisTemplate.unlink(id);
		}
		return removedObject;
	}

	@Override
	protected void doRemoveAll(Collection<Object> ids) {
		this.redisTemplate.unlink(ids);
	}

	@Override
	protected Collection<?> doListKeys(String keyPattern) {
		Assert.hasText(keyPattern, "'keyPattern' must not be empty");
		return this.redisTemplate.keys(keyPattern);
	}

	private void rethrowAsIllegalArgumentException(SerializationException e) {
		throw new IllegalArgumentException("If relying on the default RedisSerializer " +
				"(AllowListJdkSerializationRedisSerializer) the Object must be Serializable. " +
				"Either make it Serializable or provide your own implementation of " +
				"RedisSerializer via 'setValueSerializer(..)'", e);
	}

	private static AllowListJdkSerializationRedisSerializer defaultValueSerializer(@Nullable ClassLoader classLoader,
			Collection<String> allowedPatterns) {

		AllowListJdkSerializationRedisSerializer serializer = new AllowListJdkSerializationRedisSerializer(classLoader);
		serializer.setAllowedPatterns(allowedPatterns.toArray(new String[0]));
		return serializer;
	}

	private static boolean isGetDelNotSupportedError(Exception exception) {
		Throwable cause = exception.getCause();
		return cause != null
				&& cause.getMessage() != null
				&& cause.getMessage().contains("ERR unknown command `GETDEL`");
	}

}

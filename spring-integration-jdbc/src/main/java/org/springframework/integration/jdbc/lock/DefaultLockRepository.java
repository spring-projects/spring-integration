/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.jdbc.lock;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import javax.sql.DataSource;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.log.LogAccessor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.Assert;

/**
 * The default implementation of the {@link LockRepository} based on the
 * table from the script presented in the {@code org/springframework/integration/jdbc/schema-*.sql}.
 * <p>
 * This repository can't be shared between different {@link JdbcLockRegistry} instances.
 * Otherwise, it opens a possibility to break {@link java.util.concurrent.locks.Lock} contract,
 * where {@link JdbcLockRegistry} uses non-shared {@link java.util.concurrent.locks.ReentrantLock}s
 * for local synchronizations.
 * <p>
 * This class implements {@link SmartLifecycle} and calls
 * {@code SELECT COUNT(REGION) FROM %sLOCK} query
 * according to the provided prefix on {@link #start()} to check if required table is present in DB.
 * The application context will fail to start if the table is not present.
 * This check can be disabled via {@link #setCheckDatabaseOnStart(boolean)}.
 *
 * @author Dave Syer
 * @author Artem Bilan
 * @author Glenn Renfro
 * @author Gary Russell
 * @author Alexandre Strubel
 * @author Ruslan Stelmachenko
 * @author Eddie Cho
 * @author Gabriel Hall
 * @author Lachezar Balev
 *
 * @since 4.3
 */
public class DefaultLockRepository
		implements LockRepository, InitializingBean, ApplicationContextAware, SmartInitializingSingleton,
		SmartLifecycle {

	private static final LogAccessor LOGGER = new LogAccessor(DefaultLockRepository.class);

	/**
	 * Default value for the table prefix property.
	 */
	public static final String DEFAULT_TABLE_PREFIX = "INT_";

	private final String id;

	private final JdbcTemplate template;

	private final AtomicBoolean started = new AtomicBoolean();

	private final Lock insertQueryLock = new ReentrantLock();

	private String prefix = DEFAULT_TABLE_PREFIX;

	private String region = "DEFAULT";

	private String deleteQuery = """
			DELETE FROM %sLOCK
			WHERE REGION=? AND LOCK_KEY=? AND CLIENT_ID=?
			""";

	private String deleteExpiredQuery = """
			DELETE FROM %sLOCK
			WHERE REGION=? AND EXPIRED_AFTER<?
			""";

	private String deleteAllQuery = """
			DELETE FROM %sLOCK
			WHERE REGION=? AND CLIENT_ID=?
			""";

	private String updateQuery = """
			UPDATE %sLOCK
			SET CLIENT_ID=?, EXPIRED_AFTER=?
			WHERE REGION=? AND LOCK_KEY=? AND (CLIENT_ID=? OR EXPIRED_AFTER<?)
			""";

	private String insertQuery = """
			INSERT INTO %sLOCK (REGION, LOCK_KEY, CLIENT_ID, CREATED_DATE, EXPIRED_AFTER)
			VALUES (?, ?, ?, ?, ?)
			""";

	private String countQuery = """
			SELECT COUNT(REGION)
			FROM %sLOCK
			WHERE REGION=? AND LOCK_KEY=? AND CLIENT_ID=? AND EXPIRED_AFTER>=?
			""";

	private String renewQuery = """
			UPDATE %sLOCK
			SET EXPIRED_AFTER=?
			WHERE REGION=? AND LOCK_KEY=? AND CLIENT_ID=?
			""";

	private String countAllQuery = """
			SELECT COUNT(REGION) FROM %sLOCK
			""";

	@SuppressWarnings("NullAway.Init")
	private ApplicationContext applicationContext;

	@SuppressWarnings("NullAway.Init")
	private PlatformTransactionManager transactionManager;

	@SuppressWarnings("NullAway.Init")
	private TransactionTemplate defaultTransactionTemplate;

	@SuppressWarnings("NullAway.Init")
	private TransactionTemplate readOnlyTransactionTemplate;

	@SuppressWarnings("NullAway.Init")
	private TransactionTemplate readCommittedTransactionTemplate;

	private boolean checkDatabaseOnStart = true;

	private boolean customInsertQuery;

	private volatile boolean insertQueryResolved;

	/**
	 * Constructor that initializes the client id that will be associated for
	 * all the locks persisted by the store instance to a random {@link UUID}.
	 * @param dataSource the {@link DataSource} used to maintain the lock repository.
	 */
	public DefaultLockRepository(DataSource dataSource) {
		this(dataSource, UUID.randomUUID().toString());
	}

	/**
	 * Constructor that allows the user to specify a client id that will
	 * be associated with all the locks persisted by the store instance.
	 * @param dataSource the {@link DataSource} used to maintain the lock repository.
	 * @param id the client id to be associated with locks handled by the repository.
	 * @since 4.3.13
	 */
	public DefaultLockRepository(DataSource dataSource, String id) {
		Assert.hasText(id, "id must not be null nor empty");
		this.template = new JdbcTemplate(dataSource);
		this.id = id;
	}

	/**
	 * A unique grouping identifier for all locks persisted with this store. Using
	 * multiple regions allows the store to be partitioned (if necessary) for different
	 * purposes. Defaults to {@code DEFAULT}.
	 * @param region the region name to set
	 */
	public void setRegion(String region) {
		Assert.hasText(region, "Region must not be null or empty.");
		this.region = region;
	}

	/**
	 * Specify the prefix for the target database table used from queries.
	 * @param prefix the prefix to set (default {@code INT_}).
	 */
	public void setPrefix(String prefix) {
		this.prefix = prefix;
	}

	/**
	 * Set a {@link PlatformTransactionManager} for operations.
	 * Otherwise, a primary {@link PlatformTransactionManager} bean is obtained
	 * from the application context.
	 * @param transactionManager the {@link PlatformTransactionManager} to use.
	 * @since 6.0
	 */
	public void setTransactionManager(PlatformTransactionManager transactionManager) {
		this.transactionManager = transactionManager;
	}

	@Override
	public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
		this.applicationContext = applicationContext;
	}

	/**
	 * Set a custom {@code UPDATE} query for a lock record.
	 * The {@link #getUpdateQuery()} can be used as a template for customization.
	 * The default query is:
	 * <pre class="code">
	 * {@code
	 *  UPDATE %sLOCK
	 * 			SET CLIENT_ID=?, EXPIRED_AFTER=?
	 * 			WHERE REGION=? AND LOCK_KEY=? AND (CLIENT_ID=? OR EXPIRED_AFTER<?)
	 * }
	 * </pre>
	 * @param updateQuery the query to update a lock record.
	 * @since 6.1
	 * @see #getUpdateQuery()
	 * @see #setPrefix(String)
	 */
	public void setUpdateQuery(String updateQuery) {
		this.updateQuery = updateQuery;
	}

	/**
	 * Return the current update query.
	 * Can be used in a setter as a concatenation of the default query and some extra hint.
	 * @return the current update query.
	 * @since 6.1
	 * @see #setUpdateQuery(String)
	 */
	public String getUpdateQuery() {
		return this.updateQuery;
	}

	/**
	 * Set a custom {@code INSERT} query for a lock record.
	 * The {@link #getInsertQuery()} can be used as a template for customization.
	 * The default query is
	 * {@code INSERT INTO %sLOCK (REGION, LOCK_KEY, CLIENT_ID, CREATED_DATE, EXPIRED_AFTER) VALUES (?, ?, ?, ?, ?)}.
	 * On PostgreSQL, the default query gets an {@code ON CONFLICT DO NOTHING} hint;
	 * a custom query is used as is.
	 * If needed, the database vendor is detected lazily on the first {@link #acquire(String, Duration)},
	 * not during bean initialization.
	 * @param insertQuery the insert query for a lock record.
	 * @since 6.1
	 * @see #getInsertQuery()
	 * @see #setPrefix(String)
	 */
	public void setInsertQuery(String insertQuery) {
		this.insertQuery = insertQuery;
		this.customInsertQuery = true;
	}

	/**
	 * Return the current insert query.
	 * Can be used in a setter as a concatenation of the default query and some extra hint.
	 * @return the current insert query.
	 * @since 6.1
	 * @see #setInsertQuery(String)
	 */
	public String getInsertQuery() {
		return this.insertQuery;
	}

	/**
	 * Set a custom {@code INSERT} query for a lock record.
	 * The {@link #getRenewQuery()} can be used as a template for customization.
	 * The default query is:
	 * <pre class="code">
	 * {@code
	 *  UPDATE %sLOCK
	 * 			SET EXPIRED_AFTER=?
	 * 			WHERE REGION=? AND LOCK_KEY=? AND CLIENT_ID=?
	 * }
	 * </pre>
	 * @param renewQuery the update query to renew a lock record.
	 * @since 6.1
	 * @see #getRenewQuery()
	 * @see #setPrefix(String)
	 */
	public void setRenewQuery(String renewQuery) {
		this.renewQuery = renewQuery;
	}

	/**
	 * Return the current renewal query.
	 * Can be used in a setter as a concatenation of a default query and some extra hint.
	 * @return the current renewal query.
	 * @since 6.1
	 * @see #setRenewQuery(String)
	 */
	public String getRenewQuery() {
		return this.renewQuery;
	}

	/**
	 * The flag to perform a database check query on start or not.
	 * @param checkDatabaseOnStart false to not perform the database check.
	 * @since 6.2
	 */
	public void setCheckDatabaseOnStart(boolean checkDatabaseOnStart) {
		this.checkDatabaseOnStart = checkDatabaseOnStart;
		if (!checkDatabaseOnStart) {
			LOGGER.info("The 'DefaultLockRepository' won't be started automatically " +
					"and required table is not going be checked.");
		}
	}

	@Override
	public void afterPropertiesSet() {
		this.deleteQuery = String.format(this.deleteQuery, this.prefix);
		this.deleteExpiredQuery = String.format(this.deleteExpiredQuery, this.prefix);
		this.deleteAllQuery = String.format(this.deleteAllQuery, this.prefix);
		this.updateQuery = String.format(this.updateQuery, this.prefix);
		this.insertQuery = String.format(this.insertQuery, this.prefix);
		this.countQuery = String.format(this.countQuery, this.prefix);
		this.renewQuery = String.format(this.renewQuery, this.prefix);
		this.countAllQuery = String.format(this.countAllQuery, this.prefix);
	}

	@Override
	public void afterSingletonsInstantiated() {
		if (this.transactionManager == null) {
			try {
				this.transactionManager = this.applicationContext.getBean(PlatformTransactionManager.class);
			}
			catch (BeansException ex) {
				throw new BeanInitializationException(
						"A unique or primary 'PlatformTransactionManager' bean " +
								"must be present in the application context.", ex);
			}
		}

		DefaultTransactionDefinition transactionDefinition =
				new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

		this.defaultTransactionTemplate =
				new TransactionTemplate(this.transactionManager, transactionDefinition);

		// It is safe to reuse the transactionDefinition - the TransactionTemplate makes copy of its properties.
		transactionDefinition.setReadOnly(true);

		this.readOnlyTransactionTemplate = new TransactionTemplate(this.transactionManager, transactionDefinition);

		transactionDefinition.setReadOnly(false);
		transactionDefinition.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

		this.readCommittedTransactionTemplate = new TransactionTemplate(this.transactionManager, transactionDefinition);
	}

	@Override
	public boolean isAutoStartup() {
		return this.checkDatabaseOnStart;
	}

	@Override
	public void start() {
		if (this.started.compareAndSet(false, true) && this.checkDatabaseOnStart) {
			this.template.queryForObject(this.countAllQuery, Integer.class); // If no table in DB, an exception is thrown
		}
	}

	@Override
	public void stop() {
		this.started.set(false);
	}

	@Override
	public boolean isRunning() {
		return this.started.get();
	}

	@Override
	public void close() {
		this.defaultTransactionTemplate.executeWithoutResult(
				transactionStatus -> this.template.update(this.deleteAllQuery, this.region, this.id));
	}

	@Override
	public boolean delete(String lock) {
		return this.defaultTransactionTemplate.<Boolean>execute(
				transactionStatus ->
						this.template.update(this.deleteQuery, this.region, lock, this.id) == 1);
	}

	@Override
	public boolean acquire(String lock, Duration ttlDuration) {
		return this.readCommittedTransactionTemplate.<Boolean>execute(
				transactionStatus -> {
					LocalDateTime currentTime = currentTime();
					if (this.template.update(this.updateQuery, this.id, currentTime.plus(ttlDuration),
							this.region, lock, this.id, currentTime) > 0) {

						return true;
					}

					try {
						currentTime = currentTime();
						return this.template.update(resolveInsertQuery(), this.region, lock, this.id,
								currentTime, currentTime.plus(ttlDuration)) > 0;
					}
					catch (DataIntegrityViolationException ex) {
						return false;
					}
				});
	}

	@Override
	public boolean isAcquired(String lock) {
		return this.readOnlyTransactionTemplate.<Boolean>execute(
				transactionStatus ->
						Integer.valueOf(1).equals(
								this.template.queryForObject(this.countQuery,
										Integer.class, this.region, lock, this.id, currentTime())));
	}

	@Override
	public void deleteExpired() {
		this.defaultTransactionTemplate.executeWithoutResult(
				transactionStatus ->
						this.template.update(this.deleteExpiredQuery, this.region, currentTime()));
	}

	@Override
	public boolean renew(String lock, Duration ttlDuration) {
		return this.defaultTransactionTemplate.<Boolean>execute(
				transactionStatus ->
						this.template.update(this.renewQuery, ttlEpochMillis(ttlDuration), this.region, lock, this.id) == 1);
	}

	@Override
	public String toString() {
		return "DefaultLockRepository{" +
				"id='" + this.id + '\'' +
				", region='" + this.region + '\'' +
				'}';
	}

	private static LocalDateTime ttlEpochMillis(Duration ttl) {
		return currentTime().plus(ttl);
	}

	private static LocalDateTime currentTime() {
		return LocalDateTime.now(ZoneOffset.UTC);
	}

	/**
	 * Add a vendor-specific hint to the default insert query, if any.
	 * Performed lazily, and not in the {@link #afterPropertiesSet()},
	 * to avoid a database interaction during bean initialization, e.g. in an AOT training run.
	 * @return the insert query to use.
	 */
	private String resolveInsertQuery() {
		if (!this.insertQueryResolved) {
			this.insertQueryLock.lock();
			try {
				if (!this.insertQueryResolved) {
					if (!this.customInsertQuery) {
						String databaseVendor =
								this.template.execute((ConnectionCallback<String>) connection ->
										connection.getMetaData().getDatabaseProductName());
						if ("PostgreSQL".equals(databaseVendor)) {
							this.insertQuery += " ON CONFLICT DO NOTHING";
						}
					}
					this.insertQueryResolved = true;
				}
			}
			finally {
				this.insertQueryLock.unlock();
			}
		}
		return this.insertQuery;
	}

}

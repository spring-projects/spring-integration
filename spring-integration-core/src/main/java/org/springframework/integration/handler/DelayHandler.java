/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.handler;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonCreator;
import org.aopalliance.aop.Advice;
import org.jspecify.annotations.Nullable;

import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.Expression;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.IntegrationPatternType;
import org.springframework.integration.expression.ExpressionUtils;
import org.springframework.integration.store.MessageGroup;
import org.springframework.integration.store.MessageGroupStore;
import org.springframework.integration.store.SimpleMessageStore;
import org.springframework.integration.support.management.IntegrationManagedResource;
import org.springframework.jmx.export.annotation.ManagedResource;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.core.DestinationResolver;
import org.springframework.messaging.support.ErrorMessage;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.ObjectUtils;

/**
 * A {@link MessageHandler} that is capable of delaying the continuation of a Message flow
 * based on the result of evaluation {@code delayExpression} on an inbound {@link Message}
 * or a default delay value configured on this handler. Note that the continuation of the
 * flow is delegated to a {@link TaskScheduler}, and therefore, the calling thread does
 * not block. The advantage of this approach is that many delays can be managed
 * concurrently, even very long delays, without producing a buildup of blocked Threads.
 * <p>
 * One thing to keep in mind, however, is that any active transactional context will not
 * propagate from the original sender to the eventual recipient. This is a side effect of
 * passing the Message to the output channel after the delay with a different Thread in
 * control.
 * <p>
 * When this handler's {@code delayExpression} property is configured, that evaluation
 * result value will take precedence over the handler's {@code defaultDelay} value. The
 * actual evaluation result value may be a long, a String that can be parsed as a long, or
 * a Date. If it is a long, it will be interpreted as the length of time to delay in
 * milliseconds counting from the current time (e.g. a value of 5000 indicates that the
 * Message can be released as soon as five seconds from the current time). If the value is
 * a Date, it will be delayed at least until that Date occurs (i.e. the delay in that case
 * is equivalent to {@code headerDate.getTime() - new Date().getTime()}).
 * <p>
 * Delayed messages are stored in the {@link MessageGroupStore} as a dedicated group.
 * If an external persistent store is provided, those delayed messages will be rescheduled
 * after application startup.
 * The {@link #messageGroupId} is required option and must be unique for each delayer
 * configuration to avoid work-stealing from the store and unexpected releases.
 * Different instances of the same delayer can point to the same message group in the store.
 * The {@link #messageGroupId} cannot rely on a bean name which might be generated.
 * After application restart the bean may get a different generated name and its delayed
 * messages might be lost from reschedule since its group is not managed
 * by the application anymore.
 *
 * @author Mark Fisher
 * @author Artem Bilan
 * @author Gary Russell
 * @author Christian Tzolov
 * @author Youbin Wu
 * @author Tanishq Choudhary
 *
 * @since 1.0.3
 */
@ManagedResource
@IntegrationManagedResource
public class DelayHandler extends AbstractReplyProducingMessageHandler implements DelayHandlerManagement,
		ApplicationListener<ContextRefreshedEvent> {

	public static final int DEFAULT_MAX_ATTEMPTS = 5;

	public static final long DEFAULT_RETRY_DELAY = 1_000;

	private final Lock lock = new ReentrantLock();

	/**
	 * The key is an object identity, not the message {@code id}:
	 * two tasks for the same message must not share their state.
	 */
	private final ConcurrentMap<String, Delivery> deliveries = new ConcurrentHashMap<>();

	@SuppressWarnings("NullAway.Init")
	private String messageGroupId;

	private long defaultDelay;

	private @Nullable Expression delayExpression;

	private boolean ignoreExpressionFailures = true;

	@SuppressWarnings("NullAway.Init")
	private MessageGroupStore messageStore;

	private @Nullable List<Advice> delayedAdviceChain;

	private final AtomicBoolean initialized = new AtomicBoolean();

	private MessageHandler releaseHandler = new ReleaseMessageHandler();

	@SuppressWarnings("NullAway.Init")
	private EvaluationContext evaluationContext;

	private @Nullable MessageChannel delayedMessageErrorChannel;

	private @Nullable String delayedMessageErrorChannelName;

	private int maxAttempts = DEFAULT_MAX_ATTEMPTS;

	private long retryDelay = DEFAULT_RETRY_DELAY;

	/**
	 * Construct an instance with default options.
	 * The {@link #messageGroupId} must then be provided via the setter.
	 * @since 6.2
	 */
	public DelayHandler() {
	}

	/**
	 * Create a DelayHandler with the given 'messageGroupId' that is used as 'key' for
	 * {@link MessageGroup} to store delayed Messages in the {@link MessageGroupStore}.
	 * The sending of Messages after the delay will be handled by registered in the
	 * ApplicationContext default
	 * {@link org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler}.
	 * @param messageGroupId The message group identifier.
	 * @see #getTaskScheduler()
	 */
	public DelayHandler(String messageGroupId) {
		Assert.notNull(messageGroupId, "'messageGroupId' must not be null");
		this.messageGroupId = messageGroupId;
	}

	/**
	 * Create a DelayHandler with the given default delay. The sending of Messages after
	 * the delay will be handled by the provided {@link TaskScheduler}.
	 * @param messageGroupId The message group identifier.
	 * @param taskScheduler A task scheduler.
	 */
	@SuppressWarnings("this-escape")
	public DelayHandler(String messageGroupId, TaskScheduler taskScheduler) {
		this(messageGroupId);
		setTaskScheduler(taskScheduler);
	}

	/**
	 * Set a group id to manage delayed messages by this handler.
	 * Required.
	 * @param messageGroupId the group id for delayed messages.
	 * @since 6.2
	 */
	public void setMessageGroupId(String messageGroupId) {
		this.messageGroupId = messageGroupId;
	}

	/**
	 * Set the default delay in milliseconds. If no {@code delayExpression} property has
	 * been provided, the default delay will be applied to all Messages. If a delay should
	 * <em>only</em> be applied to Messages with evaluation result from
	 * {@code delayExpression}, then set this value to 0.
	 * @param defaultDelay The default delay in milliseconds.
	 */
	public void setDefaultDelay(long defaultDelay) {
		this.defaultDelay = defaultDelay;
	}

	/**
	 * Specify the {@link Expression} that should be checked for a delay period (in
	 * milliseconds) or a Date to delay until. If this property is set, the result of the
	 * expression evaluation (if not null) will take precedence over this handler's
	 * default delay.
	 * @param delayExpression The delay expression.
	 */
	public void setDelayExpression(Expression delayExpression) {
		this.delayExpression = delayExpression;
	}

	/**
	 * Specify the {@code Expression} that should be checked for a delay period (in
	 * milliseconds) or a Date to delay until. If this property is set, the result of the
	 * expression evaluation (if not null) will take precedence over this handler's
	 * default delay.
	 * @param delayExpression The delay expression.
	 * @since 5.0
	 */
	public void setDelayExpressionString(String delayExpression) {
		this.delayExpression = EXPRESSION_PARSER.parseExpression(delayExpression);
	}

	/**
	 * Specify whether {@code Exceptions} thrown by {@link #delayExpression} evaluation
	 * should be ignored (only logged). In this case the delayer will fall back to
	 * the {@link #defaultDelay}. If this property is specified as {@code false},
	 * any {@link #delayExpression} evaluation {@code Exception} will be thrown to the
	 * caller without falling back to the {@link #defaultDelay}. Default is
	 * {@code true}.
	 * @param ignoreExpressionFailures true if expression evaluation failures should be
	 * ignored.
	 * @see #determineDelayForMessage
	 */
	public void setIgnoreExpressionFailures(boolean ignoreExpressionFailures) {
		this.ignoreExpressionFailures = ignoreExpressionFailures;
	}

	/**
	 * Specify the {@link MessageGroupStore} that should be used to store Messages while
	 * awaiting the delay.
	 * @param messageStore The message store.
	 */
	public void setMessageStore(MessageGroupStore messageStore) {
		this.messageStore = messageStore;
	}

	/**
	 * Specify the {@code List<Advice>} to advise
	 * {@link DelayHandler.ReleaseMessageHandler} proxy. Usually used to add transactions
	 * to delayed messages retrieved from a transactional message store.
	 * @param delayedAdviceChain The advice chain.
	 * @see #createReleaseMessageTask
	 */
	public void setDelayedAdviceChain(List<Advice> delayedAdviceChain) {
		this.delayedAdviceChain = delayedAdviceChain;
	}

	/**
	 * Set a message channel to which an {@link ErrorMessage} will be sent if sending the
	 * released message fails. If the error flow returns normally, the release is
	 * complete. If the error flow throws an exception, the release will be re-attempted.
	 * If there is a transaction advice on the release task, the error flow is called
	 * within the transaction.
	 * @param delayedMessageErrorChannel the channel.
	 * @since 5.0.8
	 * @see #setMaxAttempts(int)
	 * @see #setRetryDelay(long)
	 */
	public void setDelayedMessageErrorChannel(MessageChannel delayedMessageErrorChannel) {
		this.delayedMessageErrorChannel = delayedMessageErrorChannel;
	}

	/**
	 * Set a message channel name to which an {@link ErrorMessage} will be sent if sending
	 * the released message fails. If the error flow returns normally, the release is
	 * complete. If the error flow throws an exception, the release will be re-attempted.
	 * If there is a transaction advice on the release task, the error flow is called
	 * within the transaction.
	 * @param delayedMessageErrorChannelName the channel name.
	 * @since 5.0.8
	 * @see #setMaxAttempts(int)
	 * @see #setRetryDelay(long)
	 */
	public void setDelayedMessageErrorChannelName(String delayedMessageErrorChannelName) {
		this.delayedMessageErrorChannelName = delayedMessageErrorChannelName;
	}

	/**
	 * Set the maximum number of release attempts for when the message release fails. Default
	 * {@value #DEFAULT_MAX_ATTEMPTS}.
	 * @param maxAttempts the max attempts.
	 * @since 5.0.8
	 * @see #setRetryDelay(long)
	 */
	public void setMaxAttempts(int maxAttempts) {
		this.maxAttempts = maxAttempts;
	}

	/**
	 * Set an additional delay to apply when retrying after a release failure. Default
	 * {@value #DEFAULT_RETRY_DELAY}.
	 * @param retryDelay the retry delay.
	 * @since 5.0.8
	 * @see #setMaxAttempts(int)
	 */
	public void setRetryDelay(long retryDelay) {
		this.retryDelay = retryDelay;
	}

	private @Nullable MessageChannel getErrorChannel() {
		if (this.delayedMessageErrorChannel != null) {
			return this.delayedMessageErrorChannel;
		}
		DestinationResolver<MessageChannel> channelResolver = getChannelResolver();
		if (this.delayedMessageErrorChannelName != null) {
			this.delayedMessageErrorChannel = channelResolver.resolveDestination(this.delayedMessageErrorChannelName);
		}
		return this.delayedMessageErrorChannel;
	}

	@Override
	public String getComponentType() {
		return "delayer";
	}

	@Override
	public IntegrationPatternType getIntegrationPatternType() {
		return IntegrationPatternType.delayer;
	}

	@Override
	protected void doInit() {
		Assert.notNull(this.messageGroupId, "A 'messageGroupId' must be provided");

		if (this.messageStore == null) {
			this.messageStore = new SimpleMessageStore();
		}

		this.evaluationContext = ExpressionUtils.createStandardEvaluationContext(getBeanFactory());
		this.releaseHandler = createReleaseMessageTask();
	}

	private MessageHandler createReleaseMessageTask() {
		ReleaseMessageHandler handler = new ReleaseMessageHandler();

		if (!CollectionUtils.isEmpty(this.delayedAdviceChain)) {
			ProxyFactory proxyFactory = new ProxyFactory(handler);
			for (Advice advice : this.delayedAdviceChain) {
				proxyFactory.addAdvice(advice);
			}
			return (MessageHandler) proxyFactory.getProxy(getApplicationContext().getClassLoader());
		}
		return handler;
	}

	@Override
	protected boolean shouldCopyRequestHeaders() {
		return false;
	}

	/**
	 * Check if 'requestMessage' wasn't delayed before ({@link #releaseMessageAfterDelay}
	 * and {@link DelayHandler.DelayedMessageWrapper}). Then determine 'delay' for
	 * 'requestMessage' ({@link #determineDelayForMessage}) and if {@code delay > 0}
	 * schedules 'releaseMessage' task after 'delay'.
	 * @param requestMessage - the Message which may be delayed.
	 * @return - {@code null} if 'requestMessage' is delayed, otherwise - 'payload' from
	 * 'requestMessage'.
	 * @see #releaseMessage
	 */
	@Override
	protected @Nullable Object handleRequestMessage(Message<?> requestMessage) {
		boolean delayed = requestMessage.getPayload() instanceof DelayedMessageWrapper;

		if (!delayed) {
			long delay = determineDelayForMessage(requestMessage);
			if (delay > 0) {
				releaseMessageAfterDelay(requestMessage, delay);
				return null;
			}
		}

		// no delay
		return delayed
				? ((DelayedMessageWrapper) requestMessage.getPayload()).getOriginal()
				: requestMessage;
	}

	private long determineDelayForMessage(Message<?> message) {
		if (this.delayExpression != null) {
			return determineDelayFromExpression(message);
		}
		else {
			return this.defaultDelay;
		}
	}

	@SuppressWarnings("NullAway") // dataflow analysis limitation
	private long determineDelayFromExpression(Message<?> message) {
		long delay = this.defaultDelay;
		DelayedMessageWrapper delayedMessageWrapper = null;
		if (message.getPayload() instanceof DelayedMessageWrapper payload) {
			delayedMessageWrapper = payload;
		}
		Exception delayValueException = null;
		Object delayValue = null;
		try {
			delayValue = this.delayExpression.getValue(this.evaluationContext,
					delayedMessageWrapper != null
							? delayedMessageWrapper.getOriginal()
							: message);
		}
		catch (EvaluationException e) {
			delayValueException = e;
		}
		if (delayValue instanceof Date dealyValueDate) {
			long current =
					delayedMessageWrapper != null
							? delayedMessageWrapper.getRequestDate()
							: System.currentTimeMillis();
			delay = dealyValueDate.getTime() - current;
		}
		else if (delayValue != null) {
			try {
				delay = Long.parseLong(delayValue.toString());
			}
			catch (NumberFormatException e) {
				delayValueException = e;
			}
		}
		if (delayValueException != null) {
			handleDelayValueException(delayValueException);
		}
		return delay;
	}

	private void handleDelayValueException(Exception delayValueException) {
		if (this.ignoreExpressionFailures) {
			logger.debug(() -> "Failed to get delay value from 'delayExpression': " +
					delayValueException.getMessage() +
					". Will fall back to default delay: " + this.defaultDelay);
		}
		else {
			throw new IllegalStateException("Error occurred during 'delay' value determination", delayValueException);
		}
	}

	private void releaseMessageAfterDelay(Message<?> message, long delay) {
		Message<?> delayedMessage = message;

		DelayedMessageWrapper messageWrapper;
		if (message.getPayload() instanceof DelayedMessageWrapper delayedMessageWrapper) {
			messageWrapper = delayedMessageWrapper;
		}
		else {
			messageWrapper = new DelayedMessageWrapper(message, Instant.now().toEpochMilli());
			delayedMessage = getMessageBuilderFactory()
					.withPayload(messageWrapper)
					.copyHeaders(message.getHeaders())
					.build();

			this.lock.lock();
			try {
				this.messageStore.addMessageToGroup(this.messageGroupId, delayedMessage);
			}
			finally {
				this.lock.unlock();
			}
		}

		Runnable releaseTask = releaseTaskForMessage(delayedMessage);
		Instant startTime = Instant.ofEpochMilli(messageWrapper.getRequestDate()).plusMillis(delay);

		if (TransactionSynchronizationManager.isSynchronizationActive() &&
				TransactionSynchronizationManager.isActualTransactionActive()) {

			TransactionSynchronizationManager.registerSynchronization(
					new TransactionSynchronization() {

						@Override
						public void afterCommit() {
							getTaskScheduler().schedule(releaseTask, startTime);
						}

					});
		}
		else {
			getTaskScheduler().schedule(releaseTask, startTime);
		}
	}

	private Runnable releaseTaskForMessage(Message<?> delayedMessage) {
		if (this.messageStore instanceof SimpleMessageStore) {
			return () -> releaseMessage(delayedMessage);
		}
		else {
			UUID messageId = delayedMessage.getHeaders().getId();
			Assert.state(messageId != null, "'messageId' must not be null");
			return releaseTaskForMessageId(messageId, Delivery.INITIAL);
		}
	}

	private Runnable releaseTaskForMessageId(UUID messageId, Delivery delivery) {
		return () -> {
			Message<?> messageToRelease = getMessageById(messageId);
			if (messageToRelease != null) {
				this.deliveries.put(ObjectUtils.getIdentityHexString(messageToRelease), delivery);
				releaseMessage(messageToRelease);
			}
		};
	}

	private @Nullable Message<?> getMessageById(UUID messageId) {
		this.lock.lock();
		try {
			Message<?> theMessage = this.messageStore.getMessageFromGroup(this.messageGroupId, messageId);

			if (theMessage == null) {
				logger.debug(() -> "No message in the Message Store for id: " + messageId +
						". Likely another instance has already released it.");
				return null;
			}
			else {
				return theMessage;
			}
		}
		finally {
			this.lock.unlock();
		}
	}

	private void releaseMessage(Message<?> message) {
		String identity = ObjectUtils.getIdentityHexString(message);
		this.deliveries.putIfAbsent(identity, Delivery.INITIAL);
		try {
			this.releaseHandler.handleMessage(message);
			this.deliveries.remove(identity);
		}
		catch (Exception ex) {
			if (getErrorChannel() != null) {
				ErrorMessage errorMessage = new ErrorMessage(ex,
						Collections.singletonMap(IntegrationMessageHeaderAccessor.DELIVERY_ATTEMPT,
								new AtomicInteger(
										this.deliveries.getOrDefault(identity, Delivery.INITIAL).attempts() + 1)),
						message);
				try {
					if (!(getErrorChannel().send(errorMessage))) {
						this.logger.debug(() -> "Failed to send error message: " + errorMessage);
						rescheduleForRetry(message, identity);
					}
					else {
						this.deliveries.remove(identity);
					}
				}
				catch (Exception e1) {
					logger.debug(e1, () -> "Error flow threw an exception for message: " + message);
					rescheduleForRetry(message, identity);
				}
			}
			else {
				logger.debug(ex, () -> "Release flow threw an exception for message: " + message);
				if (!rescheduleForRetry(message, identity)) {
					throw ex; // there might be an error handler on the scheduler
				}
			}
		}
	}

	private boolean rescheduleForRetry(Message<?> message, String identity) {
		// Another task for the same message instance may have already removed the entry.
		Delivery delivery =
				this.deliveries.compute(identity,
						(key, value) -> (value != null ? value : Delivery.INITIAL).nextAttempt());
		if (delivery.attempts() >= this.maxAttempts) {
			this.logger.error(() -> "Discarding; maximum release attempts reached for: " + message);
			this.deliveries.remove(identity);
			return false;
		}
		if (this.retryDelay <= 0) {
			rescheduleNow(message);
		}
		else {
			rescheduleAt(message, new Date(System.currentTimeMillis() + this.retryDelay));
		}
		return true;
	}

	private void rescheduleNow(final Message<?> message) {
		rescheduleAt(message, new Date());
	}

	protected void rescheduleAt(Message<?> message, Date startTime) {
		getTaskScheduler().schedule(retryTaskForMessage(message), startTime.toInstant());
	}

	private Runnable retryTaskForMessage(Message<?> message) {
		String identity = ObjectUtils.getIdentityHexString(message);
		Delivery delivery = this.deliveries.get(identity);
		UUID messageId = message.getHeaders().getId();
		if (messageId != null && delivery != null && delivery.transactional()) {
			// The rollback has returned the message to the store: no need to keep a reference to it.
			this.deliveries.remove(identity);
			return releaseTaskForMessageId(messageId, delivery);
		}
		// The message is already removed from the store: this instance is the only copy.
		return () -> releaseMessage(message);
	}

	@SuppressWarnings("NullAway") // critical path
	private void doReleaseMessage(Message<?> message) {
		boolean removed;
		this.lock.lock();
		try {
			removed = this.messageStore.removeMessageFromGroupById(this.messageGroupId, message.getHeaders().getId());
		}
		finally {
			this.lock.unlock();
		}

		boolean transactional = isRemovalRolledBackOnFailure();
		Delivery delivery =
				this.deliveries.computeIfPresent(ObjectUtils.getIdentityHexString(message),
						(key, value) -> new Delivery(value.attempts(), transactional));

		if (removed || (delivery != null && delivery.attempts() > 0 && !transactional)) {
			handleMessageInternal(message);
		}
		else {
			logger.debug(() -> "No message in the Message Store to release: " + message +
					". Likely another instance has already released it.");
		}
	}

	/**
	 * With a transactional release, a failed attempt returns the message to the store.
	 * If the message is not there on retry, another instance has already released it.
	 * This only checks for an active transaction: the message store must participate in it.
	 * Otherwise, the removal is not rolled back, and the message is lost after a failed attempt.
	 */
	private boolean isRemovalRolledBackOnFailure() {
		return !(this.messageStore instanceof SimpleMessageStore)
				&& TransactionSynchronizationManager.isActualTransactionActive();
	}

	@Override
	public int getDelayedMessageCount() {
		this.lock.lock();
		try {
			return this.messageStore.messageGroupSize(this.messageGroupId);
		}
		finally {
			this.lock.unlock();
		}
	}

	/**
	 * Used for reading persisted Messages in the 'messageStore' to reschedule them e.g.
	 * upon application restart. The logic is based on iteration over
	 * {@code messageGroup.getMessages()} and schedules a task for 'delay' logic. This
	 * behavior is dictated by the avoidance of invocation thread overload.
	 */
	@Override
	public void reschedulePersistedMessages() {
		this.lock.lock();
		try {
			MessageGroup messageGroup = this.messageStore.getMessageGroup(this.messageGroupId);
			try (Stream<Message<?>> messageStream = messageGroup.streamMessages()) {
				TaskScheduler taskScheduler = getTaskScheduler();
				messageStream.forEach((message) -> // NOSONAR
						taskScheduler.schedule(() -> {
							// This is fine to keep the reference to the message
							// because the scheduled task is performed immediately.
							long delay = determineDelayForMessage(message);
							if (delay > 0) {
								releaseMessageAfterDelay(message, delay);
							}
							else {
								releaseMessage(message);
							}
						}, Instant.now()));
			}
		}
		finally {
			this.lock.unlock();
		}
	}

	/**
	 * Handle {@link ContextRefreshedEvent} to invoke
	 * {@link #reschedulePersistedMessages} as late as possible after application context
	 * startup. Also, it checks {@link #initialized} to ignore other
	 * {@link ContextRefreshedEvent}s which may be published in the 'parent-child'
	 * contexts, e.g. in the Spring-MVC applications.
	 * @param event - {@link ContextRefreshedEvent} which occurs after Application context
	 * is completely initialized.
	 * @see #reschedulePersistedMessages
	 */
	@Override
	public void onApplicationEvent(ContextRefreshedEvent event) {
		if (event.getApplicationContext().equals(getApplicationContext()) && !this.initialized.getAndSet(true)) {
			reschedulePersistedMessages();
		}
	}

	/**
	 * Delegate {@link MessageHandler} implementation for 'release Message task'. Used as
	 * 'pointcut' to wrap 'release Message task' with <code>adviceChain</code>.
	 *
	 * @see #createReleaseMessageTask
	 * @see #releaseMessage
	 */
	private class ReleaseMessageHandler implements MessageHandler {

		ReleaseMessageHandler() {
		}

		@Override
		public void handleMessage(Message<?> message) throws MessagingException {
			DelayHandler.this.doReleaseMessage(message);
		}

	}

	private record Delivery(int attempts, boolean transactional) {

		static final Delivery INITIAL = new Delivery(0, false);

		Delivery nextAttempt() {
			return new Delivery(this.attempts + 1, this.transactional);
		}

	}

	public static final class DelayedMessageWrapper implements Serializable {

		@Serial
		private static final long serialVersionUID = -4739802369074947045L;

		private final long requestDate;

		@SuppressWarnings("serial")
		private final Message<?> original;

		@JsonCreator
		DelayedMessageWrapper(Message<?> original, long requestDate) {
			this.original = original;
			this.requestDate = requestDate;
		}

		public long getRequestDate() {
			return this.requestDate;
		}

		public Message<?> getOriginal() {
			return this.original;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) {
				return true;
			}
			if (o == null || getClass() != o.getClass()) {
				return false;
			}

			DelayedMessageWrapper that = (DelayedMessageWrapper) o;

			return this.original.equals(that.original);
		}

		@Override
		public int hashCode() {
			return this.original.hashCode();
		}

	}

}

/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.converter;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.integration.support.AbstractIntegrationMessageBuilder;
import org.springframework.integration.support.DefaultMessageBuilderFactory;
import org.springframework.integration.support.MessageBuilderFactory;
import org.springframework.integration.support.utils.IntegrationUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.util.Assert;
import org.springframework.util.ObjectUtils;

/**
 * Converts to/from a Map with 2 keys ('headers' and 'payload').
 * <p>
 * By default, {@link #toMessage(Object, MessageHeaders)} only maps the entries of the
 * {@code headers} map whose names are listed in {@link #setHeaderNames(String...)}.
 * The map typically comes from a remote peer (for example, via a
 * {@code MapJsonSerializer} on a TCP connection), so its headers must not be trusted
 * blindly: framework headers such as {@code replyChannel}, {@code errorChannel} or
 * {@code json__TypeId__} could otherwise be injected into the message.
 * Set {@link #setFilterHeadersInToMessage(boolean)} to {@code false} to map all headers,
 * but only when the peer is trusted.
 * <p>
 * The {@link MessageHeaders} supplied to {@link #toMessage(Object, MessageHeaders)}
 * (for example, the connection headers populated by a TCP message mapper) always take
 * precedence over the headers from the map.
 *
 * @author Gary Russell
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 3.0
 *
 */
public class MapMessageConverter implements MessageConverter, BeanFactoryAware {

	private String[] headerNames = {};

	private boolean filterHeadersInToMessage = true;

	private @Nullable BeanFactory beanFactory;

	private MessageBuilderFactory messageBuilderFactory = new DefaultMessageBuilderFactory();

	private boolean messageBuilderFactorySet;

	@Override
	public final void setBeanFactory(BeanFactory beanFactory) {
		this.beanFactory = beanFactory;
	}

	protected MessageBuilderFactory getMessageBuilderFactory() {
		if (!this.messageBuilderFactorySet) {
			if (this.beanFactory != null) {
				this.messageBuilderFactory = IntegrationUtils.getMessageBuilderFactory(this.beanFactory);
			}
			this.messageBuilderFactorySet = true;
		}
		return this.messageBuilderFactory;
	}

	/**
	 * Headers to be converted in {@link #fromMessage(Message, Class)}.
	 * {@link #toMessage(Object, MessageHeaders)} will only populate these headers from
	 * the map, unless {@link #setFilterHeadersInToMessage(boolean)} is set to {@code false}.
	 *
	 * @param headerNames The header names.
	 */
	public void setHeaderNames(String... headerNames) {
		if (ObjectUtils.isEmpty(headerNames)) {
			this.headerNames = new String[] {};
		}
		else {
			this.headerNames = Arrays.copyOf(headerNames, headerNames.length);
		}
	}

	/**
	 * By default, only the headers listed in {@link #setHeaderNames(String...)} are mapped
	 * from the Map passed to {@link #toMessage(Object, MessageHeaders)}.
	 * Set this property to {@code false} to map all the headers found in the Map.
	 * Only do so when the source of the Map (e.g. a remote peer) is trusted,
	 * since framework headers such as {@code replyChannel} or {@code errorChannel}
	 * could otherwise be injected.
	 * @param filterHeadersInToMessage {@code false} to map all headers from the Map; defaults to {@code true}.
	 */
	public void setFilterHeadersInToMessage(boolean filterHeadersInToMessage) {
		this.filterHeadersInToMessage = filterHeadersInToMessage;
	}

	@Override
	public Message<?> toMessage(Object object, @Nullable MessageHeaders messageHeaders) {
		Assert.isInstanceOf(Map.class, object, "This converter expects a Map");
		@SuppressWarnings("unchecked")
		Map<String, ?> map = (Map<String, ?>) object;
		Object payload = map.get("payload");
		Assert.notNull(payload, "'payload' entry cannot be null");
		AbstractIntegrationMessageBuilder<?> messageBuilder = getMessageBuilderFactory().withPayload(payload);
		@SuppressWarnings("unchecked")
		Map<String, ?> headers = (Map<String, ?>) map.get("headers");
		if (headers != null) {
			if (this.filterHeadersInToMessage) {
				Map<String, Object> allowedHeaders = new HashMap<>(this.headerNames.length);
				for (String headerName : this.headerNames) {
					Object headerValue = headers.get(headerName);
					if (headerValue != null) {
						allowedHeaders.put(headerName, headerValue);
					}
				}
				// Use copyHeaders(), not setHeader(), which throws for read-only headers such as 'id' and 'timestamp'
				messageBuilder.copyHeaders(allowedHeaders);
			}
			else {
				messageBuilder.copyHeaders(headers);
			}
		}
		return messageBuilder
				.copyHeaders(messageHeaders)
				.build();
	}

	@Override
	public Object fromMessage(Message<?> message, Class<?> clazz) {
		Map<String, Object> map = new HashMap<>();
		map.put("payload", message.getPayload());
		Map<String, Object> headers = new HashMap<>();
		for (String headerName : this.headerNames) {
			Object header = message.getHeaders().get(headerName);
			if (header != null) {
				headers.put(headerName, header);
			}
		}
		map.put("headers", headers);
		return map;
	}

}

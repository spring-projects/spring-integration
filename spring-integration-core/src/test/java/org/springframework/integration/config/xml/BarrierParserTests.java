/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.config.xml;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.integration.aggregator.BarrierMessageHandler;
import org.springframework.integration.aggregator.CorrelationStrategy;
import org.springframework.integration.aggregator.HeaderAttributeCorrelationStrategy;
import org.springframework.integration.aggregator.MessageGroupProcessor;
import org.springframework.integration.endpoint.EventDrivenConsumer;
import org.springframework.integration.endpoint.PollingConsumer;
import org.springframework.integration.store.MessageGroup;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.PollableChannel;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author Gary Russell
 * @author Artem Bilan
 * @author Glenn Renfro
 * @author Joshua Herbert Japheth
 *
 * @since 4.2
 *
 */
@SpringJUnitConfig
@DirtiesContext
public class BarrierParserTests {

	@Autowired
	private MessageChannel in;

	@Autowired
	private MessageChannel release;

	@Autowired
	private PollableChannel out;

	@Autowired
	private PollableChannel discards;

	@Autowired
	private PollingConsumer barrier1;

	@Autowired
	private PollingConsumer barrier2;

	@Autowired
	private EventDrivenConsumer barrier3;

	@Test
	public void parserTestsWithMessage() {
		this.in.send(new GenericMessage<>("foo"));
		this.release.send(new GenericMessage<>("bar"));
		Message<?> received = out.receive(10000);
		assertThat(received).isNotNull();
		this.barrier1.stop();
	}

	@Test
	public void parserFieldPopulationTests() {
		BarrierMessageHandler handler = TestUtils.getPropertyValue(this.barrier1, "handler");
		assertThat(TestUtils.<Long>getPropertyValue(handler, "requestTimeout")).isEqualTo(10000L);
		assertThat(TestUtils.<Long>getPropertyValue(handler, "triggerTimeout")).isEqualTo(5000L);
		assertThat(TestUtils.<Boolean>getPropertyValue(handler, "requiresReply")).isTrue();
		assertThat(TestUtils.<Long>getPropertyValue(handler, "messagingTemplate.sendTimeout")).isEqualTo(1234L);
		assertThat(TestUtils.<Object>getPropertyValue(this.barrier2, "handler.correlationStrategy"))
				.isInstanceOf(HeaderAttributeCorrelationStrategy.class);
		assertThat(TestUtils.<Object>getPropertyValue(this.barrier3, "handler.messageGroupProcessor"))
				.isInstanceOf(TestMGP.class);
		assertThat(TestUtils.<Object>getPropertyValue(this.barrier3, "handler.correlationStrategy"))
				.isInstanceOf(TestCS.class);
		assertThat(this.discards).isSameAs(handler.getDiscardChannel());
	}

	public static class TestMGP implements MessageGroupProcessor {

		@Override
		public Object processMessageGroup(MessageGroup group) {
			return null;
		}

	}

	public static class TestCS implements CorrelationStrategy {

		@Override
		public Object getCorrelationKey(Message<?> message) {
			return null;
		}

	}

}

/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.rsocket.config;

import java.util.Collections;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.expression.Expression;
import org.springframework.integration.rsocket.ClientRSocketConnector;
import org.springframework.integration.rsocket.outbound.RSocketOutboundGateway;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.MessageChannel;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.util.MimeType;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author Artem Bilan
 * @author Glenn Renfro
 * @author Joshua Herbert Japheth
 *
 * @since 5.2
 */
@SpringJUnitConfig
@DirtiesContext
class RSocketOutboundGatewayParserTests {

	@Autowired
	private ClientRSocketConnector clientRSocketConnector;

	@Autowired
	private RSocketOutboundGateway outboundGateway;

	@Autowired
	private MessageChannel replyChannel;

	@Test
	void testOutboundGatewayParser() {
		assertThat(TestUtils.<Object>getPropertyValue(this.outboundGateway, "clientRSocketConnector"))
				.isSameAs(this.clientRSocketConnector);
		assertThat(TestUtils.<String>getPropertyValue(this.outboundGateway, "interactionModelExpression.literalValue"))
				.isEqualTo("fireAndForget");
		assertThat(TestUtils.<String>getPropertyValue(this.outboundGateway, "routeExpression.expression"))
				.isEqualTo("'testRoute'");
		assertThat(TestUtils.<String>getPropertyValue(this.outboundGateway, "publisherElementTypeExpression.literalValue"))
				.isEqualTo("byte[]");
		assertThat(TestUtils.<String>getPropertyValue(this.outboundGateway, "expectedResponseTypeExpression.literalValue"))
				.isEqualTo("java.util.Date");
		Expression metadataExpression =
				TestUtils.<Expression>getPropertyValue(this.outboundGateway, "metadataExpression");
		assertThat(metadataExpression.getValue())
				.isEqualTo(Collections.singletonMap("metadata", new MimeType("*")));
		assertThat(TestUtils.<Object>getPropertyValue(this.outboundGateway, "outputChannel"))
				.isSameAs(this.replyChannel);
		assertThat(TestUtils.<Long>getPropertyValue(this.outboundGateway, "messagingTemplate.sendTimeout"))
				.isEqualTo(1234L);
	}

}

/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.rsocket;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.messaging.rsocket.RSocketRequester;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.util.MimeTypeUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * @author Seonwoo Jung
 *
 * @since 7.2.1
 */
@SpringJUnitConfig
@DirtiesContext
public class ServerRSocketConnectorTests {

	@Autowired
	ServerRSocketConnector serverRSocketConnector;

	@Test
	void clientRSocketRequesterIsRemovedWhenConnectionIsClosed() {
		RSocketRequester clientRequester = connectClient("closingClient");

		await().untilAsserted(() ->
				assertThat(this.serverRSocketConnector.getClientRSocketRequester("closingClient")).isNotNull());

		clientRequester.dispose();

		await().untilAsserted(() -> {
			assertThat(this.serverRSocketConnector.getClientRSocketRequester("closingClient")).isNull();
			assertThat(this.serverRSocketConnector.getClientRSocketRequesters()).doesNotContainKey("closingClient");
		});
	}

	@Test
	void replacedClientRSocketRequesterIsNotRemovedByEarlierConnectionClose() {
		RSocketRequester firstClientRequester = connectClient("reconnectingClient");

		await().untilAsserted(() ->
				assertThat(this.serverRSocketConnector.getClientRSocketRequester("reconnectingClient")).isNotNull());

		RSocketRequester firstServerSideRequester =
				this.serverRSocketConnector.getClientRSocketRequester("reconnectingClient");

		RSocketRequester secondClientRequester = connectClient("reconnectingClient");

		await().untilAsserted(() ->
				assertThat(this.serverRSocketConnector.getClientRSocketRequester("reconnectingClient"))
						.isNotNull()
						.isNotSameAs(firstServerSideRequester));

		RSocketRequester secondServerSideRequester =
				this.serverRSocketConnector.getClientRSocketRequester("reconnectingClient");

		firstClientRequester.dispose();

		firstServerSideRequester.rsocket().onClose().onErrorComplete().block(Duration.ofSeconds(10));

		await().during(Duration.ofMillis(500)).untilAsserted(() ->
				assertThat(this.serverRSocketConnector.getClientRSocketRequester("reconnectingClient"))
						.isSameAs(secondServerSideRequester));

		secondClientRequester.dispose();

		await().untilAsserted(() ->
				assertThat(this.serverRSocketConnector.getClientRSocketRequester("reconnectingClient")).isNull());
	}

	private RSocketRequester connectClient(String setupData) {
		RSocketRequester requester =
				RSocketRequester.builder()
						.setupRoute("clientConnect")
						.setupData(setupData)
						.dataMimeType(MimeTypeUtils.TEXT_PLAIN)
						.rsocketStrategies(this.serverRSocketConnector.getRSocketStrategies())
						.tcp("localhost", this.serverRSocketConnector.getBoundPort().block(Duration.ofSeconds(10)));
		requester.rsocketClient().source().block(Duration.ofSeconds(10));
		return requester;
	}

	@Configuration
	@EnableIntegration
	public static class TestConfiguration {

		@Bean
		public ServerRSocketConnector serverRSocketConnector() {
			return new ServerRSocketConnector("localhost", 0);
		}

	}

}

/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.rsocket;

import java.time.Duration;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.springframework.messaging.rsocket.RSocketRequester;
import org.springframework.util.MimeTypeUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * @author Seonwoo Jung
 *
 * @since 7.0.9
 */
class ServerRSocketConnectorTests {

	static ServerRSocketConnector serverRSocketConnector;

	@BeforeAll
	static void startServer() {
		serverRSocketConnector = new ServerRSocketConnector("localhost", 0);
		serverRSocketConnector.afterPropertiesSet();
		serverRSocketConnector.afterSingletonsInstantiated();
		serverRSocketConnector.start();
	}

	@AfterAll
	static void stopServer() {
		serverRSocketConnector.destroy();
	}

	@Test
	void clientRSocketRequesterIsRemovedWhenConnectionIsClosed() {
		RSocketRequester clientRequester = connectClient("closingClient");

		await().untilAsserted(() ->
				assertThat(serverRSocketConnector.getClientRSocketRequester("closingClient")).isNotNull());

		clientRequester.dispose();

		await().untilAsserted(() -> {
			assertThat(serverRSocketConnector.getClientRSocketRequester("closingClient")).isNull();
			assertThat(serverRSocketConnector.getClientRSocketRequesters()).doesNotContainKey("closingClient");
		});
	}

	@Test
	void replacedClientRSocketRequesterIsNotRemovedByEarlierConnectionClose() {
		RSocketRequester firstClientRequester = connectClient("reconnectingClient");

		await().untilAsserted(() ->
				assertThat(serverRSocketConnector.getClientRSocketRequester("reconnectingClient")).isNotNull());

		RSocketRequester firstServerSideRequester =
				serverRSocketConnector.getClientRSocketRequester("reconnectingClient");

		RSocketRequester secondClientRequester = connectClient("reconnectingClient");

		await().untilAsserted(() ->
				assertThat(serverRSocketConnector.getClientRSocketRequester("reconnectingClient"))
						.isNotNull()
						.isNotSameAs(firstServerSideRequester));

		RSocketRequester secondServerSideRequester =
				serverRSocketConnector.getClientRSocketRequester("reconnectingClient");

		firstClientRequester.dispose();

		firstServerSideRequester.rsocket().onClose().onErrorComplete().block(Duration.ofSeconds(10));

		await().during(Duration.ofMillis(500)).untilAsserted(() ->
				assertThat(serverRSocketConnector.getClientRSocketRequester("reconnectingClient"))
						.isSameAs(secondServerSideRequester));

		secondClientRequester.dispose();

		await().untilAsserted(() ->
				assertThat(serverRSocketConnector.getClientRSocketRequester("reconnectingClient")).isNull());
	}

	private RSocketRequester connectClient(String setupData) {
		RSocketRequester requester =
				RSocketRequester.builder()
						.setupRoute("clientConnect")
						.setupData(setupData)
						.dataMimeType(MimeTypeUtils.TEXT_PLAIN)
						.rsocketStrategies(serverRSocketConnector.getRSocketStrategies())
						.tcp("localhost", serverRSocketConnector.getBoundPort().block(Duration.ofSeconds(10)));
		requester.rsocketClient().source().block(Duration.ofSeconds(10));
		return requester;
	}

}

/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.file.inbound;

import java.io.File;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.integration.endpoint.SourcePollingChannelAdapter;
import org.springframework.messaging.Message;
import org.springframework.messaging.PollableChannel;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * @author Iwein Fuld
 * @author Artem Bilan
 */
@SpringJUnitConfig
@DirtiesContext(classMode = ClassMode.AFTER_EACH_TEST_METHOD)
public class FileToChannelIntegrationTests {

	@TempDir
	public static File tempDir;

	@Autowired
	File inputDirectory;

	@Autowired
	SourcePollingChannelAdapter fileInboundChannelAdapter;

	@Autowired
	PollableChannel fileMessages;

	@Autowired
	PollableChannel resultChannel;

	@Test
	public void fileMessageToChannel() throws Exception {
		File file = File.createTempFile("test", null, inputDirectory);
		file.setLastModified(System.currentTimeMillis() - 1000);
		// On Windows, the file cannot be deleted by the poller while it is still being prepared here
		this.fileInboundChannelAdapter.start();

		Message<?> received = this.fileMessages.receive(10000);
		assertThat(received).isNotNull();
		Message<?> result = this.resultChannel.receive(10000);
		assertThat(result).isNotNull();
		await().atMost(Duration.ofSeconds(30)).until(() -> !file.exists());
	}

	@Test
	public void directoryExhaustion() throws Exception {
		File.createTempFile("test", null, inputDirectory).setLastModified(System.currentTimeMillis() - 1000);
		this.fileInboundChannelAdapter.start();
		Message<?> received = this.fileMessages.receive(10000);
		assertThat(received).isNotNull();
		assertThat(fileMessages.receive(10)).isNull();
	}

}

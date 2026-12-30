/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.grpc.inbound;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import com.google.common.util.concurrent.ListenableFuture;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerMethodDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.test.scheduler.VirtualTimeScheduler;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.context.IntegrationContextUtils;
import org.springframework.integration.dsl.IntegrationFlow;
import org.springframework.integration.grpc.GrpcHeaders;
import org.springframework.integration.grpc.TestInProcessConfiguration;
import org.springframework.integration.grpc.proto.HelloReply;
import org.springframework.integration.grpc.proto.HelloRequest;
import org.springframework.integration.grpc.proto.TestHelloWorldGrpc;
import org.springframework.messaging.Message;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.util.StringUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * @author Artem Bilan
 * @author Glenn Renfro
 * @author WooSeung Kim
 *
 * @since 7.1
 */
@SpringJUnitConfig
@DirtiesContext
class GrpcInboundGatewayTests {

	@Autowired
	TestHelloWorldGrpc.TestHelloWorldBlockingStub testHelloWorldBlockingStub;

	@Autowired
	TestHelloWorldGrpc.TestHelloWorldFutureStub testHelloWorldFutureStub;

	@Autowired
	TestHelloWorldGrpc.TestHelloWorldStub testHelloWorldStub;

	@Autowired
	GrpcInboundGateway helloWorldService;

	@Autowired ApplicationContext applicationContext;

	@Test
	void unary() {
		HelloReply reply = this.testHelloWorldBlockingStub.sayHello(newHelloRequest("World"));
		assertThat(reply).extracting(HelloReply::getMessage).isEqualTo("Hello World");
	}

	@Test
	void unaryFuture() throws ExecutionException, InterruptedException {
		ListenableFuture<HelloReply> reply = this.testHelloWorldFutureStub.sayHello(newHelloRequest("Future World"));
		assertThat(reply.get()).extracting(HelloReply::getMessage).isEqualTo("Hello Future World");
	}

	@Test
	void unaryAsync() throws InterruptedException {
		AtomicReference<HelloReply> reply = new AtomicReference<>();
		CountDownLatch replyLatch = new CountDownLatch(1);
		this.testHelloWorldStub.sayHello(newHelloRequest("Observed World"), newReplyObserver(reply::set, replyLatch));

		assertThat(replyLatch.await(10, TimeUnit.SECONDS)).isTrue();

		assertThat(reply.get()).extracting(HelloReply::getMessage).isEqualTo("Hello Observed World");
	}

	@Test
	void serverStreaming() throws InterruptedException {
		List<HelloReply> replies = new ArrayList<>();
		CountDownLatch replyLatch = new CountDownLatch(1);
		this.testHelloWorldStub.streamSayHello(newHelloRequest("Stream World"),
				newReplyObserver(replies::add, replyLatch));

		assertThat(replyLatch.await(10, TimeUnit.SECONDS)).isTrue();

		assertThat(replies.get(0)).extracting(HelloReply::getMessage).isEqualTo("Hello Stream World");
		assertThat(replies.get(1)).extracting(HelloReply::getMessage).isEqualTo("Hello again!");
	}

	@Test
	void clientStreaming() throws InterruptedException {
		AtomicReference<HelloReply> reply = new AtomicReference<>();
		CountDownLatch replyLatch = new CountDownLatch(1);

		StreamObserver<HelloRequest> requestStreamObserver =
				this.testHelloWorldStub.helloToEveryOne(newReplyObserver(reply::set, replyLatch));

		String[] names = {"Anna", "Bill", "Tom"};

		for (String name : names) {
			requestStreamObserver.onNext(newHelloRequest(name));
		}
		requestStreamObserver.onCompleted();

		assertThat(replyLatch.await(10, TimeUnit.SECONDS)).isTrue();

		assertThat(reply.get()).extracting(HelloReply::getMessage).isEqualTo("Hello " + String.join(", ", names));
	}

	@Test
	void bidiStreaming() throws InterruptedException {
		List<HelloReply> replies = new ArrayList<>();
		CountDownLatch replyLatch = new CountDownLatch(1);

		StreamObserver<HelloRequest> requestStreamObserver =
				this.testHelloWorldStub.bidiStreamHello(newReplyObserver(replies::add, replyLatch));

		String[] names = {"Sofia", "Mark", "Paul", "Martha"};

		for (String name : names) {
			requestStreamObserver.onNext(newHelloRequest(name));
		}
		requestStreamObserver.onCompleted();

		assertThat(replyLatch.await(10, TimeUnit.SECONDS)).isTrue();

		assertThat(replies)
				.extracting(HelloReply::getMessage)
				.containsAll(Arrays.stream(names).map("Hello "::concat).toList());
	}

	@ParameterizedTest
	@ValueSource(longs = {-1, Long.MAX_VALUE})
	void bidiStreamingRepliesAfterHalfClose(long replyTimeout) throws InterruptedException {
		List<HelloReply> replies = new ArrayList<>();
		CountDownLatch replyLatch = new CountDownLatch(1);

		this.helloWorldService.setReplyTimeout(replyTimeout);
		try {
			StreamObserver<HelloRequest> requestStreamObserver =
					this.testHelloWorldStub.bidiStreamHello(newReplyObserver(replies::add, replyLatch));

			requestStreamObserver.onNext(newHelloRequest("Late Anna"));
			requestStreamObserver.onNext(newHelloRequest("Late Bill"));
			requestStreamObserver.onCompleted();

			assertThat(replyLatch.await(10, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			this.helloWorldService.setReplyTimeout(IntegrationContextUtils.DEFAULT_TIMEOUT);
		}

		assertThat(replies)
				.extracting(HelloReply::getMessage)
				.containsExactlyInAnyOrder("Hello Late Anna", "Hello Late Bill");
	}

	@Test
	void bidiStreamingErrorAfterHalfClose() throws InterruptedException {
		AtomicReference<Throwable> error = new AtomicReference<>();
		CountDownLatch errorLatch = new CountDownLatch(1);

		StreamObserver<HelloRequest> requestStreamObserver =
				this.testHelloWorldStub.bidiStreamHello(newReplyObserver(reply -> { },
						t -> {
							error.set(t);
							errorLatch.countDown();
						}, errorLatch));

		requestStreamObserver.onNext(newHelloRequest("Late Error"));
		requestStreamObserver.onCompleted();

		assertThat(errorLatch.await(10, TimeUnit.SECONDS)).isTrue();

		assertThat(error.get()).isInstanceOf(StatusRuntimeException.class);
		assertThat(Status.fromThrowable(error.get()).getCode()).isEqualTo(Status.Code.UNAVAILABLE);
	}

	@Test
	void bidiStreamingReplyTimeoutForEachRequest() {
		TestConfig.heldReplies.clear();
		ServerCall<HelloRequest, HelloReply> serverCall = mock();
		ServerCall.Listener<HelloRequest> listener = startBidiCall(serverCall);
		VirtualTimeScheduler scheduler = VirtualTimeScheduler.getOrSet();
		try {
			listener.onMessage(newHelloRequest("Held 1"));
			listener.onMessage(newHelloRequest("Held 2"));
			scheduler.advanceTimeBy(Duration.ofMillis(IntegrationContextUtils.DEFAULT_TIMEOUT - 1));
			listener.onMessage(newHelloRequest("Held 3"));
			scheduler.advanceTimeBy(Duration.ofMillis(1));

			// Only the last request has not timed out yet
			TestConfig.heldReply("Held 1").tryEmitValue(TestConfig.newHelloReply("First"));
			TestConfig.heldReply("Held 2").tryEmitError(Status.UNAVAILABLE.asRuntimeException());
			TestConfig.heldReply("Held 3").tryEmitValue(TestConfig.newHelloReply("Third"));

			verify(serverCall).sendMessage(any());
			verify(serverCall).sendMessage(TestConfig.newHelloReply("Third"));

			listener.onMessage(newHelloRequest("Discarded"));
			listener.onHalfClose();
			verify(serverCall, never()).close(any(), any());

			scheduler.advanceTimeBy(Duration.ofMillis(IntegrationContextUtils.DEFAULT_TIMEOUT));
			verify(serverCall).close(eq(Status.OK), any());
		}
		finally {
			VirtualTimeScheduler.reset();
		}
	}

	@Test
	void bidiStreamingSynchronousReplyWithZeroReplyTimeout() throws InterruptedException {
		List<HelloReply> replies = new ArrayList<>();
		AtomicReference<Throwable> error = new AtomicReference<>();
		CountDownLatch completionLatch = new CountDownLatch(1);

		this.helloWorldService.setReplyTimeout(0);
		try {
			StreamObserver<HelloRequest> requestStreamObserver =
					this.testHelloWorldStub.bidiStreamHello(
							newReplyObserver(replies::add, error::set, completionLatch));

			requestStreamObserver.onNext(newHelloRequest("Discarded"));
			requestStreamObserver.onNext(newHelloRequest("Blocking Anna"));
			requestStreamObserver.onCompleted();

			assertThat(completionLatch.await(10, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			this.helloWorldService.setReplyTimeout(IntegrationContextUtils.DEFAULT_TIMEOUT);
		}

		assertThat(error.get()).isNull();
		assertThat(replies).extracting(HelloReply::getMessage).containsExactly("Hello Blocking Anna");
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void bidiStreamingPendingRequestsReleasedWhenCallEnds(boolean cancel) {
		TestConfig.heldReplies.clear();
		ServerCall<HelloRequest, HelloReply> serverCall = mock();
		ServerCall.Listener<HelloRequest> listener = startBidiCall(serverCall);
		Disposable replyTimer = mock();
		Scheduler scheduler = mock();
		given(scheduler.schedule(any(), anyLong(), any())).willReturn(replyTimer);
		Schedulers.Snapshot schedulers = Schedulers.setFactoryWithSnapshot(new Schedulers.Factory() {

			@Override
			public Scheduler newParallel(int parallelism, ThreadFactory threadFactory) {
				return scheduler;
			}

		});
		try {
			listener.onMessage(newHelloRequest("Discarded"));
			listener.onMessage(newHelloRequest("Held"));
			verify(replyTimer, never()).dispose();

			if (cancel) {
				listener.onHalfClose();
				listener.onCancel();
			}
			else {
				listener.onMessage(newHelloRequest("Error"));
			}
			verify(replyTimer, times(2)).dispose();
		}
		finally {
			Schedulers.resetFrom(schedulers);
		}

		TestConfig.heldReply("Held").tryEmitValue(TestConfig.newHelloReply("Hello Held"));
		verify(serverCall, never()).sendMessage(any());
		verify(serverCall, times(cancel ? 0 : 1)).close(any(), any());
	}

	@Test
	void bidiStreamingQueuedRepliesKeepArrivalOrderBeforeError() {
		TestConfig.heldReplies.clear();
		ServerCall<HelloRequest, HelloReply> serverCall = mock();
		// The held requests are answered while the reply for "Anna" is being sent
		willAnswer(invocation -> {
			TestConfig.heldReply("Held 2").tryEmitValue(TestConfig.newHelloReply("Second"));
			TestConfig.heldReply("Held 1").tryEmitValue(TestConfig.newHelloReply("First"));
			TestConfig.heldReply("Held 3").tryEmitError(Status.UNAVAILABLE.asRuntimeException());
			TestConfig.heldReply("Held 4").tryEmitError(Status.ABORTED.asRuntimeException());
			return null;
		}).given(serverCall).sendMessage(TestConfig.newHelloReply("Hello Anna"));
		ServerCall.Listener<HelloRequest> listener = startBidiCall(serverCall);

		for (String name : new String[] {"Held 1", "Held 2", "Held 3", "Held 4", "Anna"}) {
			listener.onMessage(newHelloRequest(name));
		}

		InOrder inOrder = inOrder(serverCall);
		inOrder.verify(serverCall).sendMessage(TestConfig.newHelloReply("Hello Anna"));
		inOrder.verify(serverCall).sendMessage(TestConfig.newHelloReply("Second"));
		inOrder.verify(serverCall).sendMessage(TestConfig.newHelloReply("First"));
		inOrder.verify(serverCall).close(argThat(status -> status.getCode() == Status.Code.UNAVAILABLE), any());
	}

	@Test
	void bidiStreamingRequestsHandledOnCallerThread() {
		TestConfig.requestThreads.clear();
		ServerCall.Listener<HelloRequest> listener = startBidiCall(mock());

		// Enough requests for the first asynchronous replies to arrive in between
		for (int i = 0; i < 5000; i++) {
			listener.onMessage(newHelloRequest("Async " + i));
		}

		assertThat(TestConfig.requestThreads).containsExactly(Thread.currentThread());
	}

	@SuppressWarnings("unchecked")
	private ServerCall.Listener<HelloRequest> startBidiCall(ServerCall<HelloRequest, HelloReply> serverCall) {
		ServerMethodDefinition<HelloRequest, HelloReply> bidiMethod =
				(ServerMethodDefinition<HelloRequest, HelloReply>) this.helloWorldService.bindService()
						.getMethod(TestHelloWorldGrpc.getBidiStreamHelloMethod().getFullMethodName());
		return bidiMethod.getServerCallHandler().startCall(serverCall, new Metadata());
	}

	@Test
	void bidiStreamingConcurrentReplies() throws InterruptedException {
		List<String> names = IntStream.range(0, 16).mapToObj(i -> "Async " + i).toList();

		// The race shows up when the first replies send the response headers, so repeat the call
		for (int i = 0; i < 50; i++) {
			List<HelloReply> replies = new ArrayList<>();
			CountDownLatch repliesLatch = new CountDownLatch(names.size());
			CountDownLatch completionLatch = new CountDownLatch(1);

			StreamObserver<HelloRequest> requestStreamObserver =
					this.testHelloWorldStub.bidiStreamHello(newReplyObserver(reply -> {
						replies.add(reply);
						repliesLatch.countDown();
					}, completionLatch));

			for (String name : names) {
				requestStreamObserver.onNext(newHelloRequest(name));
			}

			assertThat(repliesLatch.await(10, TimeUnit.SECONDS)).isTrue();
			requestStreamObserver.onCompleted();
			assertThat(completionLatch.await(10, TimeUnit.SECONDS)).isTrue();

			assertThat(replies)
					.extracting(HelloReply::getMessage)
					.containsExactlyInAnyOrderElementsOf(names.stream().map("Hello "::concat).toList());
		}
	}

	@Test
	void bidiStreamingReplyError() throws InterruptedException {
		AtomicReference<Throwable> error = new AtomicReference<>();
		CountDownLatch errorLatch = new CountDownLatch(1);

		StreamObserver<HelloRequest> requestStreamObserver =
				this.testHelloWorldStub.bidiStreamHello(newReplyObserver(reply -> { },
						t -> {
							error.set(t);
							errorLatch.countDown();
						}, errorLatch));

		requestStreamObserver.onNext(newHelloRequest("Error"));

		assertThat(errorLatch.await(10, TimeUnit.SECONDS)).isTrue();

		assertThat(error.get()).isInstanceOf(StatusRuntimeException.class);
		assertThat(Status.fromThrowable(error.get()).getCode()).isEqualTo(Status.Code.UNAVAILABLE);
	}

	@Test
	void errorFromServer() {
		assertThatExceptionOfType(StatusRuntimeException.class)
				.isThrownBy(() -> this.testHelloWorldBlockingStub.errorOnHello(newHelloRequest("Error")))
				.satisfies(e -> {
					assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE);
					assertThat(e.getStatus().getDescription())
							.contains("Failed to transform Message in bean " +
									"'grpcIntegrationFlow.subFlow#4.method-invoking-transformer#1'");
				});
	}

	@Test
	void unknownErrorFromServer() {
		assertThatExceptionOfType(StatusRuntimeException.class)
				.isThrownBy(() -> this.testHelloWorldBlockingStub.errorOnHello(newHelloRequest("unknown")))
				.satisfies(e -> {
					assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNKNOWN);
					assertThat(e.getStatus().getDescription())
							.isEqualTo("Internal Server Error");
				});
	}

	private static HelloRequest newHelloRequest(String message) {
		return HelloRequest.newBuilder().setName(message).build();
	}

	private static <R> StreamObserver<R> newReplyObserver(Consumer<R> replyConsumer,
			CountDownLatch completionLatch) {

		return newReplyObserver(replyConsumer, t -> { }, completionLatch);
	}

	private static <R> StreamObserver<R> newReplyObserver(Consumer<R> replyConsumer,
			Consumer<Throwable> errorConsumer, CountDownLatch completionLatch) {

		return new StreamObserver<>() {

			@Override
			public void onNext(R value) {
				replyConsumer.accept(value);
			}

			@Override
			public void onError(Throwable t) {
				errorConsumer.accept(t);
			}

			@Override
			public void onCompleted() {
				completionLatch.countDown();
			}

		};
	}

	@Configuration(proxyBeanMethods = false)
	@Import(TestInProcessConfiguration.class)
	@EnableIntegration
	static class TestConfig {

		static final Map<String, Sinks.One<HelloReply>> heldReplies = new ConcurrentHashMap<>();

		static final Set<Thread> requestThreads = ConcurrentHashMap.newKeySet();

		static Sinks.One<HelloReply> heldReply(String name) {
			return heldReplies.computeIfAbsent(name, key -> Sinks.one());
		}

		@Bean
		TestHelloWorldGrpc.TestHelloWorldBlockingStub testHelloWorldBlockingStub(ManagedChannel grpcChannel) {
			return TestHelloWorldGrpc.newBlockingStub(grpcChannel);
		}

		@Bean
		TestHelloWorldGrpc.TestHelloWorldFutureStub testHelloWorldFutureStub(ManagedChannel grpcChannel) {
			return TestHelloWorldGrpc.newFutureStub(grpcChannel);
		}

		@Bean
		TestHelloWorldGrpc.TestHelloWorldStub testHelloWorldStub(ManagedChannel grpcChannel) {
			return TestHelloWorldGrpc.newStub(grpcChannel);
		}

		@Bean
		GrpcInboundGateway helloWorldService() {
			return new GrpcInboundGateway(TestHelloWorldGrpc.TestHelloWorldImplBase.class);
		}

		@Bean
		IntegrationFlow grpcIntegrationFlow(GrpcInboundGateway helloWorldService) {
			return IntegrationFlow.from(helloWorldService)
					.route(Message.class, message ->
									message.getHeaders().get(GrpcHeaders.SERVICE_METHOD, String.class),
							router -> router

									.subFlowMapping("SayHello", flow -> flow
											.transform(this::requestReply))

									.subFlowMapping("StreamSayHello", flow -> flow
											.transform(this::streamReply))

									.subFlowMapping("HelloToEveryOne", flow -> flow
											.transformWith(transformSpec -> transformSpec
													.transformer(this::streamRequest)
													.async(true)))

									.subFlowMapping("BidiStreamHello", flow -> flow
											.<HelloRequest>filter(request -> !request.getName().equals("Discarded"))
											.transformWith(transformSpec -> transformSpec
													.transformer(this::bidiReply)
													.async(true)))

									.subFlowMapping("ErrorOnHello", flow -> flow
											.transform(this::errorReply))
					)
					.get();
		}

		private HelloReply requestReply(HelloRequest helloRequest) {
			return newHelloReply("Hello " + helloRequest.getName());
		}

		private Object bidiReply(HelloRequest helloRequest) {
			if (helloRequest.getName().equals("Error")) {
				throw Status.UNAVAILABLE.withDescription("intentional").asRuntimeException();
			}
			HelloReply reply = requestReply(helloRequest);
			if (helloRequest.getName().equals("Late Error")) {
				return Mono.delay(Duration.ofMillis(100))
						.then(Mono.error(Status.UNAVAILABLE.withDescription("late").asRuntimeException()));
			}
			if (helloRequest.getName().startsWith("Late ")) {
				return Mono.just(reply).delayElement(Duration.ofMillis(100));
			}
			if (helloRequest.getName().startsWith("Held")) {
				return heldReply(helloRequest.getName()).asMono();
			}
			if (helloRequest.getName().startsWith("Blocking ")) {
				return Mono.just(reply).delayElement(Duration.ofMillis(100)).block();
			}
			if (helloRequest.getName().startsWith("Async ")) {
				requestThreads.add(Thread.currentThread());
				return Mono.just(reply).delayElement(Duration.ofMillis(10));
			}
			return reply;
		}

		private HelloReply errorReply(HelloRequest helloRequest) {
			if (helloRequest.getName().equals("Error")) {
				throw Status.UNAVAILABLE.withDescription("intentional")
						.asRuntimeException();
			}
			throw new RuntimeException("should not show");
		}

		private Flux<HelloReply> streamReply(HelloRequest helloRequest) {
			return Flux.just(
					newHelloReply("Hello " + helloRequest.getName()),
					newHelloReply("Hello again!"));
		}

		private Mono<HelloReply> streamRequest(Flux<HelloRequest> request) {
			return request
					.map(HelloRequest::getName)
					.collectList()
					.map(names -> StringUtils.collectionToDelimitedString(names, ", "))
					.map("Hello "::concat)
					.map(TestConfig::newHelloReply);
		}

		private static HelloReply newHelloReply(String message) {
			return HelloReply.newBuilder().setMessage(message).build();
		}

	}

}

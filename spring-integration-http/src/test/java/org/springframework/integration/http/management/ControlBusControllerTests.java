/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.http.management;

import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.servlet.ServletException;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.http.config.EnableControlBusController;
import org.springframework.integration.support.management.ControlBusCommandRegistry;
import org.springframework.jmx.export.annotation.ManagedOperation;
import org.springframework.jmx.export.annotation.ManagedResource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @author Artem Bilan
 *
 * @since 6.4
 */
@SpringJUnitWebConfig
@DirtiesContext
public class ControlBusControllerTests {

	@Autowired
	WebApplicationContext wac;

	MockMvc mockMvc;

	@Autowired
	TestManagementComponent testManagementComponent;

	@Autowired
	ControlBusCommandRegistry controlBusCommandRegistry;

	@BeforeEach
	void setup() {
		this.mockMvc = MockMvcBuilders.webAppContextSetup(this.wac).build();
	}

	@Test
	void allCommandsAreRegistered() throws Exception {
		this.mockMvc.perform(get("/control-bus")
						.accept(MediaType.APPLICATION_JSON))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_JSON_VALUE))
				.andExpect(handler().handlerType(ControlBusController.class))
				.andExpect(handler().methodName("getCommands"))
				.andExpect(content().string(Matchers.containsString("testManagementComponent.operation")))
				.andExpect(content().string(Matchers.containsString("testManagementComponent.operation2")))
				.andExpect(content().string(Matchers.containsString("taskScheduler.setPoolSize")))
				.andExpect(content().string(Matchers.containsString("integrationHeaderChannelRegistry.runReaper")))
				.andExpect(content().string(Matchers.containsString("_org.springframework.integration.errorLogger.isRunning")))
				.andExpect(content().string(Matchers.containsString("The overloaded operation with int argument")))
				.andExpect(content().string(Matchers.containsString("The overloaded operation with two arguments")));
	}

	@Test
	void controlBusCommandIsPerformedOverRestCall() throws Exception {
		this.mockMvc.perform(post("/control-bus/testManagementComponent.operation")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "1",
										"parameterType": "int"
									}
								]
								"""))
				.andExpect(status().isOk())
				.andExpect(handler().handlerType(ControlBusController.class))
				.andExpect(handler().methodName("invokeCommand"));

		verify(this.testManagementComponent).operation(eq(1));

		this.mockMvc.perform(post("/control-bus/testManagementComponent.operation2"))
				.andExpect(status().isOk())
				.andExpect(handler().handlerType(ControlBusController.class))
				.andExpect(handler().methodName("invokeCommand"))
				.andExpect(content().string("123"));

		verify(this.testManagementComponent).operation2();
	}

	@Test
	void controlBusCommandIsRejectedForNotDeclaredParameterType() throws Exception {
		assertThatExceptionOfType(ServletException.class)
				.isThrownBy(() -> this.mockMvc.perform(post("/control-bus/testManagementComponent.objectOperation")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "https://localhost/context.xml",
										"parameterType": "java.lang.StringBuilder"
									}
								]
								""")))
				.withRootCauseInstanceOf(IllegalArgumentException.class)
				.withStackTraceContaining("do not match the declared parameter types");

		verify(this.testManagementComponent, never()).objectOperation(any());

		this.mockMvc.perform(post("/control-bus/testManagementComponent.objectOperation")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "some value",
										"parameterType": "java.lang.Object"
									}
								]
								"""))
				.andExpect(status().isOk());

		verify(this.testManagementComponent).objectOperation(any());
	}

	@Test
	void parameterTypeIsNotInitializedForControlBusCommand() {
		assertThatExceptionOfType(ServletException.class)
				.isThrownBy(() -> this.mockMvc.perform(post("/control-bus/testManagementComponent.objectOperation")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "some value",
										"parameterType": "%s"
									}
								]
								""".formatted(NotToInitialize.class.getName()))))
				.withRootCauseInstanceOf(IllegalArgumentException.class);

		assertThat(NOT_TO_INITIALIZE_FLAG.get()).isFalse();
	}

	@Test
	void wrapperParameterTypeIsAcceptedForPrimitiveParameter() throws Exception {
		this.mockMvc.perform(post("/control-bus/testManagementComponent.operation")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "2",
										"parameterType": "java.lang.Integer"
									}
								]
								"""))
				.andExpect(status().isOk());

		verify(this.testManagementComponent).operation(eq(2));
	}

	@Test
	void onDemandCommandIsRejectedForNotDeclaredParameterType() {
		assertThatExceptionOfType(ServletException.class)
				.isThrownBy(() -> this.mockMvc.perform(post("/control-bus/plainManagementComponent.objectOperation")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "some value",
										"parameterType": "java.lang.StringBuilder"
									}
								]
								""")))
				.withRootCauseInstanceOf(IllegalArgumentException.class)
				.withStackTraceContaining("do not match the declared parameter types");

		assertThat(this.controlBusCommandRegistry.getCommands().get("plainManagementComponent"))
				.allSatisfy((commandMethod, expression) ->
						assertThat(commandMethod.getParameterTypes()).doesNotContain(StringBuilder.class));
	}

	@Test
	void restCommandIsRejectedForTypeResolvedViaMessagePath() {
		// The message-based Control Bus resolves arguments by assignability
		this.controlBusCommandRegistry.getExpressionForCommand("plainManagementComponent.messagePathOperation",
				String.class);

		assertThatExceptionOfType(ServletException.class)
				.isThrownBy(() -> this.mockMvc.perform(post("/control-bus/plainManagementComponent.messagePathOperation")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "some value",
										"parameterType": "java.lang.String"
									}
								]
								""")))
				.withRootCauseInstanceOf(IllegalArgumentException.class)
				.withStackTraceContaining("do not match the declared parameter types");
	}

	@Test
	void overloadedOnDemandCommandIsResolvedByExactParameterType() throws Exception {
		this.mockMvc.perform(post("/control-bus/plainManagementComponent.overloaded")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "some value",
										"parameterType": "java.lang.String"
									}
								]
								"""))
				.andExpect(status().isOk())
				.andExpect(content().string("string"));

		this.mockMvc.perform(post("/control-bus/plainManagementComponent.overloaded")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "some value",
										"parameterType": "java.lang.Object"
									}
								]
								"""))
				.andExpect(status().isOk())
				// SpEL selects the overloaded method by the runtime argument type
				.andExpect(content().string("string"));

		assertThat(this.controlBusCommandRegistry.getCommands().get("plainManagementComponent").keySet())
				.filteredOn((commandMethod) -> "overloaded".equals(commandMethod.getMethodName()))
				.extracting((commandMethod) -> commandMethod.getParameterTypes()[0])
				.containsExactlyInAnyOrder(String.class, Object.class);
	}

	@Test
	void arrayParameterTypeIsAccepted() throws Exception {
		this.mockMvc.perform(post("/control-bus/plainManagementComponent.arrayLength")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								[
									{
										"value": "first,second",
										"parameterType": "java.lang.String[]"
									}
								]
								"""))
				.andExpect(status().isOk())
				.andExpect(content().string("2"));
	}

	static final AtomicBoolean NOT_TO_INITIALIZE_FLAG = new AtomicBoolean();

	static final class NotToInitialize {

		static {
			NOT_TO_INITIALIZE_FLAG.set(true);
		}

		NotToInitialize(String value) {
		}

	}

	@Configuration
	@EnableWebMvc
	@EnableIntegration
	@EnableControlBusController
	static class ContextConfiguration {

		@Bean
		TestManagementComponent testManagementComponent() {
			return spy(new TestManagementComponent());
		}

		@Bean
		PlainManagementComponent plainManagementComponent() {
			return new PlainManagementComponent();
		}

	}

	@ManagedResource
	private static class TestManagementComponent {

		@ManagedOperation
		public void operation() {

		}

		@ManagedOperation(description = "The overloaded operation with int argument")
		public void operation(int input) {

		}

		@ManagedOperation(description = "The overloaded operation with two arguments")
		public void operation(int input1, String input2) {

		}

		@ManagedOperation
		public int operation2() {
			return 123;
		}

		@ManagedOperation
		public void objectOperation(Object input) {

		}

	}

	/**
	 * Not eligible for eager registration, so the commands are resolved on demand.
	 */
	public static class PlainManagementComponent {

		@ManagedOperation
		public void objectOperation(Object input) {

		}

		@ManagedOperation
		public void messagePathOperation(Object input) {

		}

		@ManagedOperation
		public String overloaded(Object input) {
			return "object";
		}

		@ManagedOperation
		public String overloaded(String input) {
			return "string";
		}

		@ManagedOperation
		public int arrayLength(String[] input) {
			return input.length;
		}

	}

}

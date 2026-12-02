package com.platform.langchain4j.assembly;

import java.util.Map;

/**
 * The interface a Spring bean must implement to be invoked as a {@code JAVA_BEAN}-kind {@code Tool}.
 * {@code Tool.implementationBinding()} names the bean (field {@code beanName}); {@link JavaBeanToolExecutor}
 * resolves it from the {@code ApplicationContext} and calls {@link #execute(Map)} with the LLM's
 * tool-call arguments parsed from JSON into a plain map.
 */
public interface PlatformTool {

    String execute(Map<String, Object> arguments);
}

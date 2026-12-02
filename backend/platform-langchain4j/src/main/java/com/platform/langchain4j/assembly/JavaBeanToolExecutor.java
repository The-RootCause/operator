package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.service.tool.ToolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;

import java.util.Map;

/**
 * Dispatches a {@code JAVA_BEAN}-kind {@link Tool} call by resolving a Spring bean implementing
 * {@link PlatformTool} from the {@code ApplicationContext} and invoking it directly.
 *
 * <p><b>Binding convention</b>: {@code implementationBinding} carries {@code beanName} (required),
 * the Spring bean name to resolve.
 */
class JavaBeanToolExecutor implements ToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(JavaBeanToolExecutor.class);

    private final Tool tool;
    private final ApplicationContext applicationContext;
    private final ObjectMapper objectMapper;

    JavaBeanToolExecutor(Tool tool, ApplicationContext applicationContext, ObjectMapper objectMapper) {
        this.tool = tool;
        this.applicationContext = applicationContext;
        this.objectMapper = objectMapper;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        JsonNode binding = tool.implementationBinding();
        if (binding == null || !binding.hasNonNull("beanName")) {
            return "Error: Java bean tool '" + tool.slug() + "' has no 'beanName' in implementationBinding";
        }
        String beanName = binding.get("beanName").asText();
        try {
            PlatformTool bean = applicationContext.getBean(beanName, PlatformTool.class);
            String argumentsJson = request.arguments() == null || request.arguments().isBlank()
                    ? "{}"
                    : request.arguments();
            Map<String, Object> arguments = objectMapper.readValue(argumentsJson, new TypeReference<>() {
            });
            return bean.execute(arguments);
        } catch (Exception e) {
            // Don't relay e.getMessage() verbatim: the bean is arbitrary application code and its
            // exception messages can easily carry internal detail — see ToolExecutionErrors.
            return ToolExecutionErrors.sanitize(log, "Java bean", tool.slug(), e);
        }
    }
}

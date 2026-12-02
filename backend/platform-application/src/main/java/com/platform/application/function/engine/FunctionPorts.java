package com.platform.application.function.engine;

/** Everything with side effects or I/O the engine may touch. */
public record FunctionPorts(FunctionLlmPort llm, FunctionToolPort tools, FunctionWebhookPort webhooks,
                            FunctionStatePort state, FunctionSecretPort secrets) {}

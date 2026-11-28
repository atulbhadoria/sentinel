/**
 * LLM provider abstraction, model routing and cost tracking.
 *
 * <p>Provider abstraction: agents depend only on Spring AI's vendor-neutral {@code ChatModel} and
 * {@code ToolCallingChatOptions}. The vendor is chosen by which Spring AI starter is on the
 * classpath (OpenAI by default) plus {@code spring.ai.*} configuration, so swapping providers is a
 * dependency and configuration change with no code change. No vendor type is referenced outside
 * configuration. Slice 1 adds no wrapper of its own here on purpose: one would add nothing until
 * routing and cost tracking need a seam.
 *
 * <p>Slice 3 adds the cheap/strong model router and per-incident token and cost tracking.
 */
package com.sentinel.llm;

/**
 * Eval harness: the golden dataset, a deterministic scorer, an LLM judge for root causes, and a
 * report with per-case pass rate and variance, overall metrics, a Markdown table and regression
 * gates. The runner lives in the tests ({@code EvalRunTest}) so it can drive the agents with
 * dataset-backed tools, live or from recordings.
 */
package com.sentinel.eval;

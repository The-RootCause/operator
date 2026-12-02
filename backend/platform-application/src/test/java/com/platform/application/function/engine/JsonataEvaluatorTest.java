package com.platform.application.function.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class JsonataEvaluatorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final JsonataEvaluator jsonata = new JsonataEvaluator(Duration.ofSeconds(2), 200);

    private JsonNode json(String s) throws Exception {
        return mapper.readTree(s);
    }

    @Test
    void evaluatesPathsAndFunctions() throws Exception {
        JsonNode ctx = json("{\"transcript\":{\"messages\":[{\"role\":\"user\"},{\"role\":\"assistant\"},{\"role\":\"user\"}]},"
                + "\"params\":{\"n\":2,\"name\":\"Ada\"}}");
        assertThat(jsonata.evaluate("$count(transcript.messages)", ctx).isInt()).isTrue();
        assertThat(jsonata.evaluate("$count(transcript.messages)", ctx).intValue()).isEqualTo(3);
        assertThat(jsonata.evaluate("params.n * 1.5", ctx).doubleValue()).isEqualTo(3.0);
        assertThat(jsonata.evaluate("params.n / 4", ctx).doubleValue()).isEqualTo(0.5);
        assertThat(jsonata.evaluate("$uppercase(params.name)", ctx).textValue()).isEqualTo("ADA");
        assertThat(jsonata.evaluate("{'a': params.n, 'b': [1, 2]}", ctx))
                .isEqualTo(json("{\"a\":2,\"b\":[1,2]}"));
        assertThat(jsonata.evaluate("params.missing", ctx).isNull()).isTrue();
        assertThat(jsonata.evaluate("null", ctx).isNull()).isTrue();
    }

    @Test
    void booleanTruthiness() throws Exception {
        JsonNode ctx = json("{\"s\":\"x\",\"e\":\"\",\"z\":0,\"arr\":[],\"obj\":{},\"t\":true,\"state\":{\"tier\":\"gold\"}}");
        assertThat(jsonata.evaluateBoolean("s", ctx)).isTrue();
        assertThat(jsonata.evaluateBoolean("e", ctx)).isFalse();
        assertThat(jsonata.evaluateBoolean("z", ctx)).isFalse();
        assertThat(jsonata.evaluateBoolean("arr", ctx)).isFalse();
        assertThat(jsonata.evaluateBoolean("missing", ctx)).isFalse();
        assertThat(jsonata.evaluateBoolean("t", ctx)).isTrue();
        assertThat(jsonata.evaluateBoolean("state.tier = 'gold'", ctx)).isTrue();
        assertThat(jsonata.evaluateBoolean("state.tier = 'silver'", ctx)).isFalse();
    }

    @Test
    void compileErrors() {
        assertThatThrownBy(() -> jsonata.compile("$count(")).isInstanceOf(FunctionExpressionException.class);
        assertThatThrownBy(() -> jsonata.compile("  ")).isInstanceOf(FunctionExpressionException.class);
        assertThatThrownBy(() -> jsonata.compile("$eval('1+1')"))
                .isInstanceOf(FunctionExpressionException.class).hasMessageContaining("$eval");
        jsonata.compile("a.b.c");
    }

    @Test
    void infiniteRecursionFailsFast() throws Exception {
        long start = System.nanoTime();
        assertThatThrownBy(() -> jsonata.evaluate("($f := function($x){$f($x)}; $f(1))", json("{}")))
                .isInstanceOf(FunctionExpressionException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void nonTailRecursionHitsDepthBound() throws Exception {
        assertThatThrownBy(() -> jsonata.evaluate("($f := function($x){ 1 + $f($x) }; $f(1))", json("{}")))
                .isInstanceOf(FunctionExpressionException.class).hasMessageContaining("depth");
    }

    @Test
    void rangesAndHigherOrderFunctionsWork() throws Exception {
        assertThat(jsonata.evaluate("$sum([1..100])", json("{}")).intValue()).isEqualTo(5050);
        assertThat(jsonata.evaluate("$map([1,2,3], function($v){ $v * 2 })", json("{}"))).isEqualTo(json("[2,4,6]"));
        assertThat(jsonata.evaluate("($s := function($n){ $n <= 1 ? 1 : $n * $s($n - 1) }; $s(10))", json("{}")).intValue())
                .isEqualTo(3628800);
        assertThat(jsonata.evaluate("$count(transcript.messages[role = 'user'])",
                json("{\"transcript\":{\"messages\":[{\"role\":\"user\"},{\"role\":\"bot\"}]}}")).intValue()).isEqualTo(1);
    }

    @Test
    void concurrentEvaluationIsIsolated() throws Exception {
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 200; i++) {
                int n = i;
                futures.add(pool.submit(() -> jsonata.evaluate("x * 2", json("{\"x\":" + n + "}")).intValue()));
            }
            for (int i = 0; i < 200; i++) {
                assertThat(futures.get(i).get()).isEqualTo(i * 2);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void timeoutBoundsTailRecursiveLoop() throws Exception {
        JsonataEvaluator fast = new JsonataEvaluator(Duration.ofMillis(100), 100_000);
        long start = System.nanoTime();
        assertThatThrownBy(() -> fast.evaluate("($f := function($x){ $x > -1 ? $f($x + 1) : 0 }; $f(1))", json("{}")))
                .isInstanceOf(FunctionExpressionException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void runtimeErrorIsWrapped() throws Exception {
        assertThatThrownBy(() -> jsonata.evaluate("'a' + 1", json("{}")))
                .isInstanceOf(FunctionExpressionException.class);
    }
}

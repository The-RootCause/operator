package com.platform.application.function.engine;

import com.dashjoin.jsonata.JException;
import com.dashjoin.jsonata.Jsonata;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * JSONata (dashjoin jsonata-java) with bounded evaluation and a compiled-expression LRU cache.
 *
 * <p>Sandbox notes: jsonata-java only exposes the built-in JSONata function library (bound to
 * static methods of its own {@code Functions} class) - there is no I/O, no reflection and nothing
 * Java-callable from expressions; we register no extra functions. {@code $eval} (evaluates a string
 * as JSONata, i.e. would let transcript/user data become code) is rejected at compile time.
 *
 * <p>Bounds: every compiled expression carries jsonata-java's guardrail {@code Options}
 * (timeout + evaluation depth + max sequence size), checked on every evaluation step against a per-evaluation base
 * frame, so the bounds are per call and thread-safe. Note that JSONata tail calls are
 * trampolined, so tail-recursive infinite loops are stopped by the timeout, not the depth bound. A single long-running built-in (e.g. a
 * catastrophic regex) is not interruptible mid-call; that is a known limitation of the library.
 *
 * <p>Thread-safety: compiled {@link Jsonata} instances are shared; every evaluation passes a fresh
 * bindings frame, which makes jsonata-java create a private execution frame (it binds {@code $}
 * there instead of on the shared environment).
 */
public final class JsonataEvaluator {

    private static final int CACHE_SIZE = 500;
    /**
     * Max sequence/range size. Also required: with any Options set, jsonata-java 0.9.11's range
     * operator dereferences {@code options.sequence} unconditionally (NPE when left null).
     */
    private static final int MAX_SEQUENCE = 1_000_000;
    private static final Pattern EVAL_CALL = Pattern.compile("\\$eval\\b");
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final double MAX_EXACT_LONG = 9.007199254740992E15; // 2^53

    private final long timeoutMs;
    private final int maxDepth;
    private final Map<String, Jsonata> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Jsonata> eldest) {
            return size() > CACHE_SIZE;
        }
    };

    public JsonataEvaluator(Duration timeout, int maxDepth) {
        this.timeoutMs = Math.max(1, timeout.toMillis());
        this.maxDepth = maxDepth;
    }

    /** Throws {@link FunctionExpressionException} on a syntax error. */
    public void compile(String expression) {
        compiled(expression);
    }

    /** Evaluates; JSONata undefined and null both come back as {@link NullNode}. */
    public JsonNode evaluate(String expression, JsonNode context) {
        return toNode(evaluateRaw(expression, toJava(context)));
    }

    /** JSONata truthiness ({@code $boolean} semantics; undefined is false). */
    public boolean evaluateBoolean(String expression, JsonNode context) {
        return Jsonata.boolize(evaluateRaw(expression, toJava(context)));
    }

    // ---------------------------------------------------------------- package-private plumbing

    /** Evaluates against an already-converted input (see {@link #toJava}); returns the raw jsonata value. */
    Object evaluateRaw(String expression, Object input) {
        Jsonata jsonata = compiled(expression);
        try {
            return jsonata.evaluate(input, jsonata.createFrame());
        } catch (JException e) {
            throw translate(e);
        } catch (StackOverflowError e) {
            throw new FunctionExpressionException("expression exceeded the maximum evaluation depth");
        } catch (RuntimeException e) {
            throw new FunctionExpressionException("expression evaluation failed: " + safeMessage(e));
        }
    }

    private Jsonata compiled(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new FunctionExpressionException("expression is empty");
        }
        synchronized (cache) {
            Jsonata hit = cache.get(expression);
            if (hit != null) {
                return hit;
            }
        }
        if (EVAL_CALL.matcher(expression).find()) {
            throw new FunctionExpressionException("$eval is not allowed");
        }
        Jsonata jsonata;
        try {
            jsonata = Jsonata.jsonata(expression,
                    Jsonata.Options.builder().timeout(timeoutMs).stack(maxDepth).sequence(MAX_SEQUENCE).build());
        } catch (JException e) {
            throw new FunctionExpressionException("invalid expression: " + safeMessage(e));
        } catch (StackOverflowError e) {
            throw new FunctionExpressionException("invalid expression: nested too deeply");
        } catch (RuntimeException e) {
            throw new FunctionExpressionException("invalid expression: " + safeMessage(e));
        }
        if (jsonata.getErrors() != null && !jsonata.getErrors().isEmpty()) {
            throw new FunctionExpressionException("invalid expression: " + safeMessage(jsonata.getErrors().get(0)));
        }
        synchronized (cache) {
            cache.put(expression, jsonata);
        }
        return jsonata;
    }

    private FunctionExpressionException translate(JException e) {
        String code = e.getError();
        if ("D1012".equals(code)) {
            return new FunctionExpressionException("expression evaluation timed out after " + timeoutMs + " ms");
        }
        if ("D1011".equals(code)) {
            return new FunctionExpressionException("expression exceeded the maximum evaluation depth (" + maxDepth + ")");
        }
        if ("D2015".equals(code)) {
            return new FunctionExpressionException("expression produced a sequence larger than " + MAX_SEQUENCE);
        }
        if ("D3121".equals(code) || "D3120".equals(code)) {
            return new FunctionExpressionException("expression evaluation failed");
        }
        return new FunctionExpressionException("expression evaluation failed: " + safeMessage(e));
    }

    private static String safeMessage(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return m.length() > 300 ? m.substring(0, 300) + "..." : m;
    }

    // ---------------------------------------------------------------- conversions

    /** JsonNode -> the plain Java structures jsonata-java expects (Map/List/Number/Boolean/String/NULL_VALUE). */
    static Object toJava(JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return null;
        }
        if (node.isNull()) {
            return Jsonata.NULL_VALUE;
        }
        if (node.isObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                if (!e.getValue().isMissingNode()) {
                    map.put(e.getKey(), toJava(e.getValue()));
                }
            }
            return map;
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>(node.size());
            for (JsonNode child : node) {
                list.add(toJava(child));
            }
            return list;
        }
        if (node.isTextual()) {
            return node.textValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isNumber()) {
            if (node.isInt() || node.isShort()) {
                return node.intValue();
            }
            if (node.isLong()) {
                return node.longValue();
            }
            if (node.isBigInteger()) {
                BigInteger b = node.bigIntegerValue();
                return b.bitLength() < 64 ? (Object) b.longValue() : (Object) b.doubleValue();
            }
            return node.doubleValue();
        }
        if (node.isBinary() || node.isPojo()) {
            return node.asText();
        }
        return null;
    }

    /** Raw jsonata value -> JsonNode. Integral doubles become int/long nodes where exact; functions become null. */
    static JsonNode toNode(Object value) {
        if (value == null || value == Jsonata.NULL_VALUE) {
            return NullNode.getInstance();
        }
        if (value instanceof String s) {
            return NODES.textNode(s);
        }
        if (value instanceof Boolean b) {
            return NODES.booleanNode(b);
        }
        if (value instanceof Number n) {
            return numberNode(n);
        }
        if (value instanceof Map<?, ?> map) {
            ObjectNode obj = NODES.objectNode();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                obj.set(String.valueOf(e.getKey()), toNode(e.getValue()));
            }
            return obj;
        }
        if (value instanceof List<?> list) {
            ArrayNode arr = NODES.arrayNode();
            for (Object item : list) {
                arr.add(toNode(item));
            }
            return arr;
        }
        // lambdas / function references / regexes are not JSON values
        return NullNode.getInstance();
    }

    static JsonNode numberNode(Number n) {
        if (n instanceof Integer || n instanceof Short || n instanceof Byte) {
            return NODES.numberNode(n.intValue());
        }
        if (n instanceof Long l) {
            return integral(l);
        }
        if (n instanceof BigInteger b) {
            return b.bitLength() < 64 ? integral(b.longValue()) : NODES.numberNode(b);
        }
        double d = n instanceof BigDecimal bd ? bd.doubleValue() : n.doubleValue();
        if (Double.isFinite(d) && d == Math.rint(d) && Math.abs(d) <= MAX_EXACT_LONG) {
            return integral((long) d);
        }
        return NODES.numberNode(d);
    }

    private static JsonNode integral(long l) {
        return l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE ? NODES.numberNode((int) l) : NODES.numberNode(l);
    }
}

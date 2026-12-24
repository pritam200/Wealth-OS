package com.marketai.architecture;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature packages ({@code com.marketai.<feature>}) must not gain new dependency cycles.
 *
 * <p>A dependency edge "a -> b" is cyclic when b also reaches a (both are in the same strongly
 * connected component). Today's cyclic edges are listed in {@code architecture/cyclic-edges.txt};
 * a new one fails the build. A listed edge that is no longer cyclic also fails, so the list is
 * kept exact and only ever shrinks: delete the line when a refactor breaks a cycle.
 */
class PackageCycleGuardTest {

    private static final String ROOT = "com.marketai.";
    private static final String BASELINE = "/architecture/cyclic-edges.txt";

    @Test
    void featurePackagesGainNoNewCyclicDependencies() throws IOException {
        Set<String> current = cyclicEdges(featureGraph());
        Set<String> allowed = baseline();

        Set<String> added = new TreeSet<>(current);
        added.removeAll(allowed);
        Set<String> resolved = new TreeSet<>(allowed);
        resolved.removeAll(current);

        assertThat(added)
            .as("New dependency cycle(s) between feature packages. Depend on the other direction's "
                + "abstraction, move the shared type to a lower package, or publish an event instead:")
            .isEmpty();
        assertThat(resolved)
            .as("These edges are no longer part of a cycle; delete them from src/test/resources" + BASELINE)
            .isEmpty();
    }

    @Test
    void onlyEdgesInsideACycleAreReported() {
        Map<String, Set<String>> g = Map.of(
            "a", Set.of("b"), "b", Set.of("c", "d"), "c", Set.of("a"), "d", Set.of("e"), "e", Set.of());

        assertThat(cyclicEdges(g)).containsExactly("a -> b", "b -> c", "c -> a");
    }

    static Map<String, Set<String>> featureGraph() {
        JavaClasses classes = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.marketai");
        Map<String, Set<String>> graph = new HashMap<>();
        for (JavaClass c : classes) {
            String from = feature(c.getPackageName());
            if (from == null) continue;
            graph.computeIfAbsent(from, k -> new HashSet<>());
            for (Dependency d : c.getDirectDependenciesFromSelf()) {
                String to = feature(d.getTargetClass().getPackageName());
                if (to != null && !to.equals(from)) graph.get(from).add(to);
            }
        }
        return graph;
    }

    private static String feature(String pkg) {
        if (!pkg.startsWith(ROOT)) return null;
        String rest = pkg.substring(ROOT.length());
        int dot = rest.indexOf('.');
        return dot < 0 ? rest : rest.substring(0, dot);
    }

    /** Edges whose ends share a strongly connected component (Tarjan). */
    static Set<String> cyclicEdges(Map<String, Set<String>> graph) {
        Map<String, Integer> index = new HashMap<>(), low = new HashMap<>(), component = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>();
        Set<String> onStack = new HashSet<>();
        int[] counter = {0, 0};
        for (String v : new TreeSet<>(graph.keySet())) {
            if (!index.containsKey(v)) strongConnect(v, graph, index, low, component, stack, onStack, counter);
        }
        Set<String> out = new TreeSet<>();
        graph.forEach((from, targets) -> {
            for (String to : targets) {
                if (component.containsKey(to) && component.get(from).equals(component.get(to))) out.add(from + " -> " + to);
            }
        });
        return out;
    }

    private static void strongConnect(String v, Map<String, Set<String>> graph, Map<String, Integer> index,
                                      Map<String, Integer> low, Map<String, Integer> component,
                                      Deque<String> stack, Set<String> onStack, int[] counter) {
        index.put(v, counter[0]);
        low.put(v, counter[0]);
        counter[0]++;
        stack.push(v);
        onStack.add(v);
        for (String w : graph.getOrDefault(v, Set.of())) {
            if (!graph.containsKey(w)) continue;
            if (!index.containsKey(w)) {
                strongConnect(w, graph, index, low, component, stack, onStack, counter);
                low.put(v, Math.min(low.get(v), low.get(w)));
            } else if (onStack.contains(w)) {
                low.put(v, Math.min(low.get(v), index.get(w)));
            }
        }
        if (low.get(v).equals(index.get(v))) {
            String w;
            do {
                w = stack.pop();
                onStack.remove(w);
                component.put(w, counter[1]);
            } while (!w.equals(v));
            counter[1]++;
        }
    }

    private static Set<String> baseline() throws IOException {
        Set<String> out = new TreeSet<>();
        try (InputStream in = PackageCycleGuardTest.class.getResourceAsStream(BASELINE)) {
            if (in == null) return out;
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String s = line.strip();
                if (!s.isEmpty() && !s.startsWith("#")) out.add(s);
            }
        }
        return out;
    }
}
